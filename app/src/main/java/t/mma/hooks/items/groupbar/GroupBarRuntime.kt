// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from WeKit 1970, e09e52aabbfbf8370c1b149371821c76258c6c5d.
package t.mma.hooks.items.groupbar

import android.app.Activity
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import java.lang.ref.WeakReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import t.mma.hooks.api.conversation.WeChatConversationChangeApi
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.runtime.WeChatDatabaseListenerApi
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.items.conversationgroup.ConversationGroupRuntime
import t.mma.hooks.items.monetengine.MonetSurfaces
import t.mma.ui.miuix.EmbeddedComposeOwner
import t.mma.ui.miuix.GroupBarDialog
import t.mma.ui.miuix.GroupBarDialogs
import t.mma.ui.miuix.HchatMiuixTheme
import t.mma.utils.HLog
import t.mma.utils.KavaReflector

/** MainUI owns the binding; a page preview belongs only to its source, never to the whole app. */
internal class GroupBarRuntime(private val context: FeatureContext) {
    private val app = context.hostContext()
    private val prefs = GroupBarStore.prefs(app)
    private val main = Handler(Looper.getMainLooper())
    private val hooks = GroupBarHooks()
    private lateinit var host: GroupBarHostProfile
    private lateinit var filter: GroupBarFilter
    private val sessions = mutableMapOf<ViewGroup, Home>()
    private val tabs = ConversationGroupTabs()
    private var groups by mutableStateOf(emptyList<ChatGroup>())
    private var selected by mutableStateOf(ALL_TAB_ID)
    private var pinned = true
    private var swipe = true
    private var remember = false
    private var changes: WeChatConversationChangeApi.Subscription? = null
    private var contactChanges: WeChatDatabaseListenerApi.Subscription? = null
    private var handoff = 0L
    private var attempts = 0
    private var bootstrapFailureLogged = false
    private val recoverMissedResume by lazy {
        runCatching {
            val info = app.packageManager.getPackageInfo(app.packageName, 0)
            @Suppress("DEPRECATION")
            val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            info.versionName == "8.0.80" && code == 3220L
        }.getOrDefault(false)
    }
    private val launcherInstance by lazy {
        runCatching {
            requireNotNull(KavaReflector.findMethod(host.launcher, "getInstance")).also {
                check(KavaReflector.isStatic(it) && Activity::class.java.isAssignableFrom(it.returnType)) {
                    "${host.launcher.name}.getInstance must return a static Activity"
                }
            }
        }.onFailure(::reportBootstrapFailure).getOrNull()
    }
    @Volatile private var destroyed = false
    @Volatile private var enabled = false
    @Volatile private var ready = false
    private val running get() = enabled && ready && !destroyed
    private val showing get() = enabled && !destroyed
    val floating get() = showing && tabs.usesFloatingTabs
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        refreshPreferences()
    }
    private fun refreshPreferences() {
        if (!destroyed) {
            main.removeCallbacks(refresh)
            if (Looper.myLooper() == Looper.getMainLooper()) refresh.run() else main.post(refresh)
        }
    }
    private val refresh = Runnable { guarded { if (!destroyed) applyPreferences() } }
    private fun guarded(action: () -> Unit) {
        try { action() } catch (error: Throwable) { HLog.e("[Hchat:GroupBar] 首页分组更新失败", error) }
    }

    fun snapshot(adapter: Any, raw: Int) = if (running) filter.adapterPositionSnapshot(adapter, raw) else null
    fun ownsPreviousEdge(root: ViewGroup, event: MotionEvent): Boolean =
        running && sessions.values.any { it.session?.ownsPreviousEdge(root, event) == true }

    fun install(): Boolean {
        @Suppress("DEPRECATION")
        val version = runCatching {
            app.packageManager.getPackageInfo(app.packageName, 0).let { "${it.versionName}/${it.versionCode}" }
        }.getOrDefault("unknown")
        return try {
            host = GroupBarHostProfile(app, context.hostClassLoader())
            HLog.i("[Hchat:GroupBar] profile ready 微信=$version list=${host.listAdapter.name} recycler=${host.recyclerAdapter.name} source=${host.recyclerSource.name}")
            filter = GroupBarFilter(host, hooks, { running }, { groups }) {
                sessions.values.toList().forEach { home ->
                    guarded { host.refreshContainer(home.source, resetListViewPosition = false) }
                }
            }
            filter.install()
            hooks.after(host.resume) {
                if (!showing) return@after
                val source = host.view(thisObject) ?: return@after
                val owner = thisObject
                guarded { attach(source, owner) }
                if (sessions.values.none { it.source === source }) startBootstrap()
            }
            hooks.before(host.destroy) {
                val owner = thisObject
                sessions.values.toList().filter { it.owner?.get() === owner }.forEach { it.close() }
            }
            hooks.after(host.launcherResume) {
                if (showing && sessions.isEmpty()) startBootstrap()
            }
            installPagerHooks()
            prefs.registerOnSharedPreferenceChangeListener(listener)
            ConversationGrouping.bind(this)
            refreshPreferences()
            true
        } catch (error: Throwable) {
            HLog.e("[Hchat:GroupBar] 安装失败 微信=$version", error)
            destroy()
            false
        }
    }

    private fun installPagerHooks() {
        hooks.before(host.intercept) {
            val session = sessions[thisObject as? ViewGroup]?.session ?: return@before
            if (session.shouldDeferInterception(args[0] as MotionEvent)) result = false
        }
        hooks.before(host.dispatch) {
            val session = sessions[thisObject as? ViewGroup]?.session ?: return@before
            if (session.beforeDispatch(args[0] as MotionEvent)) result = true
        }
        hooks.after(host.dispatch) {
            val session = sessions[thisObject as? ViewGroup]?.session ?: return@after
            val event = args[0] as MotionEvent
            val consumed = session.afterDispatch(event) {
                val cancel = MotionEvent.obtain(event)
                try {
                    cancel.action = MotionEvent.ACTION_CANCEL
                    // The session's cancellingHost guard passes this event to the child on both ABIs.
                    (thisObject as ViewGroup).dispatchTouchEvent(cancel)
                } finally {
                    cancel.recycle()
                }
            }
            if (consumed) result = true
        }
        hooks.after(host.pageScrolled) {
            sessions[thisObject as? ViewGroup]?.session?.onPagerViewportChanged()
        }
    }

    private fun applyPreferences() {
        val wasEnabled = enabled
        val options = GroupBarOptions.read(prefs)
        enabled = options.enabled
        if (!enabled) {
            if (wasEnabled) stop()
            return
        }
        val oldGroups = groups
        val oldSwipe = swipe
        val oldRemember = remember
        val layoutChanged = pinned != options.pinned || tabs.usesFloatingTabs != options.floating
        groups = GroupBarStore.load(app)
        pinned = options.pinned
        swipe = options.swipe
        remember = options.remember
        tabs.usesFloatingTabs = options.floating
        tabs.showUnreadState.value = options.unread
        tabs.countOfficialUnread = options.official
        if (!wasEnabled) {
            // Layout is independent of parentRef restoration. Gate filtering and paging only.
            startBootstrap()
            prepareHandoff()
            return
        }
        sessions.values.toList().forEach { home ->
            if (layoutChanged || oldGroups != groups || oldSwipe != swipe || oldRemember != remember) home.session?.cancelImmediately()
            if (layoutChanged) home.tabHost.setPinned(pinned)
            if (!remember) home.session?.forgetScrollPositions()
        }
        if (running && oldGroups.firstOrNull { it.id == selected } != groups.firstOrNull { it.id == selected }) {
            filter.selectTab(selected)
            selected = filter.selectedId
        }
    }

    private fun prepareHandoff() {
        ready = false
        val token = ++handoff
        // Finish notifying the mutual-exclusion listener before queuing database work.
        main.post { if (showing && token == handoff) restore(token, 0) }
    }

    private fun restore(token: Long, attempt: Int) {
        ConversationGroupRuntime.afterDisabledRestore(app) { success ->
            main.post {
                if (destroyed || !enabled || token != handoff) return@post
                if (!success) {
                    // During cold start the database/account can arrive after MainUI.
                    if (attempt < 4) {
                        main.postDelayed({ if (showing && token == handoff) restore(token, attempt + 1) }, 250L shl attempt)
                        return@post
                    }
                    prefs.edit().putBoolean(GroupBarStore.ENABLE, false).apply()
                    HLog.e("[Hchat:GroupBar] 未完成聊天分组恢复，已关闭对话分组", IllegalStateException("restore failed"))
                    return@post
                }
                ready = true
                filter.setBindingEnabled(true)
                sessions.values.toList().forEach { home -> guarded { filter.attach(home.source) } }
                if (sessions.isEmpty()) startBootstrap()
                refreshUnread()
                guarded {
                    changes = WeChatApis.conversationChanges()?.subscribe { refreshUnread() }
                    contactChanges = WeChatApis.databaseChanges()?.run {
                        install()
                        subscribe { change ->
                            if (change.table == "rcontact" && change.values?.let {
                                it.containsKey("type") || it.containsKey("lvbuff")
                            } == true) refreshUnread()
                        }
                    }
                }
            }
        }
    }

    private fun refreshUnread() {
        if (running) tabs.unreadRefreshVersion.update { it + 1L }
    }

    // The scheduler may finish after both MainUI.onResume and the initial adapter installation.
    // Scan only the Launcher's own decor, never every dispatch/layout in the application.
    private fun startBootstrap() {
        attempts = 0
        main.removeCallbacks(bootstrapHomepage)
        if (recoverMissedResume) bootstrapHomepage = homepageProbe()
        bootstrapHomepage.run()
    }
    private fun reportBootstrapFailure(error: Throwable) {
        if (bootstrapFailureLogged) return
        bootstrapFailureLogged = true
        HLog.e("[Hchat:GroupBar] 3220 startup LauncherUI.getInstance failed", error)
    }
    private fun bootstrapActivity(): Activity? {
        val tracked = WeChatApis.currentActivity()?.currentActivity() as? Activity
        if (tracked != null || !recoverMissedResume) return tracked
        // CurrentActivityApi cannot replay a resume that preceded its installation.
        // This verified 3220 accessor adds no hook and never adopts a background window.
        return launcherInstance?.let { accessor ->
            runCatching { KavaReflector.invokeOrThrow(accessor, null) as? Activity }
                .onFailure(::reportBootstrapFailure).getOrNull()?.takeIf { activity ->
                    activity.javaClass == host.launcher && !activity.isDestroyed && !activity.isFinishing &&
                        activity.window?.decorView?.let { root -> root.isAttachedToWindow && root.hasWindowFocus() } == true
                }
        }
    }
    private var bootstrapHomepage: Runnable = homepageProbe()
    private fun homepageProbe() = object : Runnable {
        override fun run() {
            if (!showing) return
            if (recoverMissedResume) {
                if (bootstrapHomepage !== this || sessions.isNotEmpty()) return
            }
            guarded {
                val activity = bootstrapActivity() ?: return@guarded
                if (host.launcher.isInstance(activity) && !activity.isDestroyed && !activity.isFinishing) {
                    visit(activity.window.decorView)
                }
            }
            if (sessions.isEmpty() && ++attempts < 28 && showing) {
                main.postDelayed(this, if (attempts <= 4) 16L else 250L)
            }
        }
        private fun visit(view: View) {
            if (view !is ViewGroup) return
            if (host.listView.isInstance(view) || host.recycler.isInstance(view)) {
                attach(view, null)
                return
            }
            for (i in 0 until view.childCount) visit(view.getChildAt(i) ?: continue)
        }
    }
    private fun attach(source: ViewGroup, owner: Any?) {
        if (!showing || !source.isAttachedToWindow || source.parent !is ViewGroup) return
        if (!host.listView.isInstance(source) && !host.recycler.isInstance(source)) return
        val pager = generateSequence(source.parent as? ViewGroup) { it.parent as? ViewGroup }
            .firstOrNull { host.pager.isInstance(it) } ?: return
        val adapter = host.adapter(source) ?: return
        val previous = sessions[pager]
        if (previous?.source === source) {
            if (owner != null) previous.owner = WeakReference(owner)
            if (running) filter.attach(source)
            refreshUnread()
            return
        }
        previous?.close()
        val home = Home(source, pager, owner)
        sessions[pager] = home
        try {
            home.install()
            if (recoverMissedResume) main.removeCallbacks(bootstrapHomepage)
            HLog.i("[Hchat:GroupBar] 首页横栏已挂载 source=${source.javaClass.name} adapter=${adapter.javaClass.name}")
        } catch (error: Throwable) {
            home.close()
            throw error
        }
    }

    private inner class Home(val source: ViewGroup, val pager: ViewGroup, mainUi: Any?) : View.OnAttachStateChangeListener {
        var owner = mainUi?.let { WeakReference(it) }
        private val lifecycle = EmbeddedComposeOwner()
        private val compose = ComposeView(source.context)
        private var backdrop by mutableStateOf<View>(source)
        private var progress by mutableStateOf<ConversationGroupPagingProgress?>(null)
        private var overlap by mutableStateOf(false)
        private var sorting = false
        private var dialog by mutableStateOf<GroupBarDialog?>(null)
        private var closed = false
        var session: ConversationGroupSwipeSession? = null
        val tabHost = ConversationGroupTabsHost(host, source, compose, pinned) { overlap = it }

        fun install() {
            if (running) filter.attach(source)
            source.addOnAttachStateChangeListener(this)
            lifecycle.install(compose)
            lifecycle.installComposition(compose)
            lifecycle.attach()
            compose.setContent { Content() }
            tabHost.install()
            session = ConversationGroupSwipeSession(
                sourceView = source,
                pager = pager,
                tabHost = tabHost,
                lifecycleOwner = lifecycle,
                groupIds = { groups.map { it.id } },
                selectedGroupId = { selected },
                enabled = { running && !closed },
                swipeEnabled = { swipe },
                rememberScrollState = { remember },
                canStart = { !sorting && dialog == null && source.hasWindowFocus() && !tabHost.recentPageVisible() },
                dispatchRecyclerScrolled = host::dispatchRecyclerScrolled,
                prepareGroup = { id, completed -> filter.preparePagingGroup(source, id, completed) },
                cancelPreparation = { filter.cancelPreparation(source) },
                commitGroup = { selected = filter.commitPagingGroup(source, it) },
                onVisualState = { view, state ->
                    backdrop = view ?: source
                    progress = state
                    if (view == null) filter.releasePagingFilter(source)
                },
                onFailure = { Toast.makeText(source.context, "暂时无法切换分组，请重试", Toast.LENGTH_SHORT).show() },
            )
        }

        @Composable private fun Content() {
            val dark = isSystemInDarkTheme()
            val monet = MonetSurfaces.current(dark)
            val palette = if (dark) darkColorScheme() else lightColorScheme()
            val colors = palette.copy(primary = monet?.primary?.let(::Color) ?: palette.primary,
                background = if (monet == null) palette.background else Color(monet.page),
                surface = if (monet == null) palette.surface else Color(monet.surface))
            HchatMiuixTheme(source.context) {
                MaterialTheme(colorScheme = colors) {
                    tabs.ConversationTabs(
                        sourceView = backdrop,
                        hasContentBehind = overlap,
                        pagingProgress = progress,
                        onSortModeChanged = { sorting = it },
                        groups = groups,
                        selectedGroupId = selected,
                        containerColor = colors.background,
                        monetSurface = monet?.surface?.let(::Color),
                        onTabSelected = select@{ id ->
                            if (!running) return@select
                            val handled = (swipe || remember) && session?.selectGroup(id, animate = swipe) == true
                            if (!handled) {
                                filter.selectTab(id)
                                selected = filter.selectedId
                            }
                        },
                        onCreateGroup = { dialog = GroupBarDialog.Edit(null) },
                        onEditGroup = { dialog = GroupBarDialog.Edit(it) },
                        onDeleteGroup = { dialog = GroupBarDialog.Delete(it) },
                        onBlockGroup = { dialog = GroupBarDialog.Block(it) },
                        onReorder = { ids -> withContext(Dispatchers.IO) { GroupBarStore.reorder(app, ids) } },
                    )
                    GroupBarDialogs(source.context, dialog) { dialog = it }
                }
            }
        }

        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) {
            main.post { if (!source.isAttachedToWindow) close() }
        }
        fun close() {
            if (closed) return
            closed = true
            if (sessions[pager] === this) sessions.remove(pager)
            source.removeOnAttachStateChangeListener(this)
            guarded { session?.dispose() }
            session = null
            guarded { filter.detach(source) }
            guarded { tabHost.dispose() }
            guarded { compose.disposeComposition() }
            guarded { lifecycle.clear(compose) }
            guarded { lifecycle.destroy() }
        }
    }

    private fun stop() {
        handoff++
        ready = false
        main.removeCallbacks(bootstrapHomepage)
        if (recoverMissedResume) bootstrapHomepage = homepageProbe()
        guarded { changes?.unsubscribe() }
        changes = null
        guarded { contactChanges?.unsubscribe() }
        contactChanges = null
        if (::filter.isInitialized) guarded { filter.setBindingEnabled(false) }
        sessions.values.toList().forEach { home -> guarded { home.session?.cancelImmediately() } }
        if (::filter.isInitialized) guarded { filter.reset() }
        selected = ALL_TAB_ID
        sessions.values.toList().forEach { it.close() }
    }
    fun destroy() {
        if (destroyed) return
        destroyed = true
        ConversationGrouping.unbind(this)
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
        main.removeCallbacks(refresh)
        if (::filter.isInitialized) guarded { filter.close() }
        hooks.close()
        if (Looper.myLooper() == Looper.getMainLooper()) stop() else main.post { stop() }
    }
}
