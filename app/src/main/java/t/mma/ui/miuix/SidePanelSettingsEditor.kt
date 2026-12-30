package t.mma.ui.miuix

import android.app.Activity
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import t.mma.hooks.items.homesidepanel.HomeSidePanelSettings
import t.mma.hooks.items.homesidepanel.HomeSidePanelPageLauncher
import t.mma.hooks.items.homesidepanel.HomeSidePanelContentSession
import t.mma.hooks.items.homesidepanel.original.OriginalHomeSidePanelSession
import t.mma.hooks.items.homesidepanel.panel.*
import t.mma.hooks.items.homesidepanel.panel.data.HomeSidePanelDataAdapter
import t.mma.utils.HLog

/** One owner per opening. Serialize layout reads, commits and retirement across rapid reopen. */
internal object SidePanelSettingsEditor {
    private val io = ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS, LinkedBlockingQueue(),
        java.util.concurrent.ThreadFactory { Thread(it, "Hchat-PanelStorage").apply { isDaemon = true } }
    ).apply { allowCoreThreadTimeOut(true) }
    // A cloud provider can ignore interrupts; never queue layout IO behind it.
    private val imports = ThreadPoolExecutor(0, 2, 15, TimeUnit.SECONDS, SynchronousQueue(),
        java.util.concurrent.ThreadFactory { Thread(it, "Hchat-PanelImport").apply { isDaemon = true } })
    private val nextPicker = AtomicInteger()

    fun mount(
        activity: Activity,
        parent: ViewGroup,
        closePanel: () -> Unit,
        closePanelAndThen: ((afterClosed: (() -> Unit)?) -> Unit)? = null,
    ): HomeSidePanelContentSession {
        if (OriginalHomeSidePanelSession.supports(activity)) {
            return OriginalHomeSidePanelSession.mount(activity, parent, closePanelAndThen ?: { afterClosed ->
                closePanel()
                if (afterClosed != null) activity.window.decorView.postOnAnimation {
                    if (!activity.isFinishing && !activity.isDestroyed) afterClosed()
                }
            })
        }
        val session = Session(activity, closePanel)
        return try {
            session.attach(parent)
            session
        } catch (error: Throwable) {
            session.dispose()
            throw error
        }
    }

    class Session(val activity: Activity, private val closePanel: () -> Unit) : HomeSidePanelContentSession {
        private val owner = EmbeddedComposeOwner()
        private val view = ComposeView(activity)
        private val main = Handler(Looper.getMainLooper())
        private val prefs = HomeSidePanelSettings.preferences(activity)
        private val picker = PanelPicker()
        private var disposed = false
        private var version: String? = null
        private var draftGeneration = 0L
        private var importJob: Future<*>? = null
        val images = PanelImages(activity.applicationContext)
        val data = HomeSidePanelDataAdapter(activity)
        private var activeState by mutableStateOf(true)
        val active get() = activeState
        var revision by mutableIntStateOf(0)
            private set
        var importing by mutableStateOf(false)
            private set
        var editor by mutableStateOf<PanelEditor?>(null)
            private set

        fun attach(parent: ViewGroup) {
            owner.install(view)
            owner.attach()
            owner.installComposition(view)
            view.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            view.setContent {
                CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                    HchatMiuixTheme(activity) { PanelContent(this@Session) }
                }
            }
            parent.addView(view, ViewGroup.LayoutParams(-1, -1))
            io.execute {
                val raw = rawLayout()
                val initial = PanelLayout.load(prefs)
                main.post { if (!disposed) { version = raw; editor = PanelEditor(initial) } }
            }
        }

        private fun rawLayout() = runCatching { prefs.getString(PanelLayout.KEY, null) }.getOrNull()
        override fun refresh() { if (!disposed) revision++ }
        override fun setActive(active: Boolean) {
            if (disposed || this.active == active) return
            activeState = active
            if (active) refresh() else data.cancelAll()
        }

        fun update(change: PanelEditor.() -> PanelEditor) {
            val state = editor ?: return
            if (!disposed && !state.saving) editor = state.change()
        }

        override fun canSwipeClose(): Boolean = editor?.let { it.page == PanelPage.HOME && !it.saving } ?: true

        override fun handleBack(): Boolean {
            val state = editor ?: return false
            if (disposed) return false
            val next = state.back() ?: return false
            if (state.draft != null && next.draft == null) discard() else editor = next
            return true
        }

        private fun retire(ids: Set<String>) {
            if (ids.isEmpty()) return
            io.execute {
                // A failed SharedPreferences commit may already have updated the in-memory map.
                val raw = rawLayout()
                val live = if (raw == null) emptySet() else runCatching {
                    PanelLayout.decode(raw).mapNotNull { it.imageAssetId }.toSet()
                }.getOrNull() ?: return@execute
                for (id in ids - live) runCatching { images.delete(id) }
                    .onFailure { HLog.e("[Hchat:HomeSidePanel] 清理图片失败", it) }
            }
        }

        private fun cancelImport() {
            draftGeneration++
            picker.clear()
            importJob?.cancel(true)
            importJob = null
            importing = false
        }

        fun discard() {
            val state = editor ?: return
            if (state.saving) return
            cancelImport()
            retire(state.draft?.imports.orEmpty())
            editor = PanelEditor(state.saved)
        }

        fun save() {
            val state = editor ?: return
            val draft = state.draft ?: return
            if (disposed || state.saving || importing || state.page != PanelPage.EDIT) return
            draft.cards.firstNotNullOfOrNull { it.settings.validationMessage() }?.let { toast(it); return }
            val expected = version
            editor = state.copy(saving = true)
            io.execute {
                val conflict = rawLayout() != expected
                val ok = !conflict && PanelLayout.save(prefs, draft.cards)
                if (!ok && !conflict && rawLayout() != expected) {
                    runCatching { prefs.edit().putString(PanelLayout.KEY, expected).commit() }
                }
                val stored = rawLayout()
                if (ok) retire(draft.obsolete)
                main.post {
                    if (disposed) {
                        if (!ok) retire(draft.imports)
                    } else {
                        if (ok) version = stored
                        editor = state.finishSave(ok)
                        if (!ok) toast(if (conflict) "布局已在别处更新，请重新打开负一屏" else "保存失败，已保留草稿")
                    }
                }
            }
        }

        @Suppress("DEPRECATION")
        fun pick(card: PanelCard) {
            if (!active || disposed || importing || editor?.current?.id != card.id) return
            val code = 0x6a00 + (nextPicker.getAndIncrement() and 0xff)
            if (!picker.begin(code, card.id)) return
            try {
                activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    type = "image/*"
                }, code)
            } catch (_: Exception) {
                picker.clear()
                toast("无法打开系统图片选择器")
            }
        }

        override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
            val id = picker.take(requestCode) ?: return false
            val uri = data?.data
            val card = editor?.draft?.cards?.find { it.id == id }
            if (disposed || resultCode != Activity.RESULT_OK || uri == null || card == null) return true
            importing = true
            val generation = draftGeneration
            try {
                importJob = imports.submit {
                    val image = runCatching { images.importImage(uri, card) }.getOrNull()
                    main.post {
                        if (disposed || generation != draftGeneration) {
                            retire(setOfNotNull(image?.imageAssetId))
                            return@post
                        }
                        importJob = null
                        importing = false
                        if (image == null) {
                            toast("导入失败，请选择 50 MiB、5000 万像素以内的可读图片")
                            return@post
                        }
                        val state = editor
                        val draft = state?.draft?.attachImage(image)
                        if (state == null || draft == null) retire(setOfNotNull(image.imageAssetId))
                        else editor = state.copy(draft = draft)
                    }
                }
            } catch (_: RejectedExecutionException) {
                importing = false
                toast("图片读取繁忙，请稍后重试")
            }
            return true
        }

        private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()
        fun runAction(kind: PanelActionKind) {
            if (active && !disposed && editor?.page == PanelPage.HOME) PanelActions.run(activity, kind, closePanel)
        }
        fun pay() {
            if (!active || disposed || editor?.page != PanelPage.HOME) return
            if (data.openPaymentCode(activity)) closePanel() else toast("收付款入口暂不可用")
        }
        fun profile(status: Boolean) {
            if (!active || disposed || editor?.page != PanelPage.HOME) return
            val opened = if (status) HomeSidePanelPageLauncher.openStatus(activity)
                else HomeSidePanelPageLauncher.openPersonalProfile(activity)
            if (opened) closePanel() else toast("当前微信版本暂时无法打开此页面")
        }

        override fun dispose() {
            if (disposed) return
            disposed = true
            activeState = false
            cancelImport()
            editor?.takeUnless { it.saving }?.draft?.let { retire(it.imports) }
            editor = null
            data.close()
            runCatching { view.disposeComposition() }
            runCatching { (view.parent as? ViewGroup)?.removeView(view) }
            runCatching { owner.clear(view) }
            runCatching { owner.destroy() }
        }
    }
}
