package t.mma.hooks.items.voicepreview

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import t.mma.event.Events
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.media.VoiceMessageDurationResolver
import t.mma.hooks.api.model.WeChatMessage
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.preferences.HchatStorage
import t.mma.ui.miuix.VoiceForwardMiuixDialog
import t.mma.ui.miuix.VoicePreviewPanelDialog
import t.mma.ui.miuix.VoicePanelAudio
import t.mma.utils.KavaReflector
import t.mma.utils.HLog
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.UUID
import java.util.WeakHashMap

class VoicePreviewFeature : BaseFeature() {
    // Keep the menu entry discoverable before the first explicit opt-in.
    override fun isEnabled(context: FeatureContext) = true
    override fun featureId(): String = ID
    override fun name(): String = "语音面板接管"
    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(VoicePreviewSettingsProvider())
    }
    override fun onFeatureInstall(context: FeatureContext) {
        // Entry discovery remains available while takeover is OFF, including first use.
        // Only the one persisted takeover switch controls playback interception.
        val runtime = VoicePreviewRuntime(context, ::logFeatureError)
        trackResource { runtime.destroy() }
        runtime.scheduleInstall()
        subscribe(Events.DexReady::class.java) { runtime.scheduleInstall() }
    }
    private fun logFeatureError(message: String, throwable: Throwable?) { logError(message, throwable) }
    companion object { const val ID = "voice_preview" }
}

private class VoicePreviewRuntime(
    private val context: FeatureContext,
    private val logger: (String, Throwable?) -> Unit
) {
    private data class MenuMessageBinding(val msgId: Long, val nativeMessage: Any, val activity: WeakReference<Activity>)
    private data class Source(val native: Any, val message: WeChatMessage, val fileName: String, val resolveFiles: () -> List<File>)
    private val prefs = HchatStorage.preferences(context.hostContext(), VoicePreviewSettings.PREFS_NAME)
    private val main = Handler(Looper.getMainLooper())
    private val messagesByMenuItem = Collections.synchronizedMap(WeakHashMap<MenuItem, MenuMessageBinding>())
    private val messagesByMenuGroup = HashMap<Int, MenuMessageBinding>()
    private val installation = DexInstallScheduler.installation(VoicePreviewFeature.ID, "语音面板")
    private val clickHooks = VoicePanelMessageClicks(context, { enabled() && takeoverEnabled() }, ::interceptNativeVoice, logger)
    private val forwarder = VoicePanelForwarder(logger)
    private val menuHooks = VoicePanelMenus(context, ::addPreviewMenu, ::handlePreviewClick, logger)
    private val floating = if (VoiceFloatingRuntime.supports(context.hostContext()))
        VoiceFloatingRuntime(context.hostContext(), ::setTakeover, forwarder::cancelPending) else null
    @Volatile private var closed = false
    private var previewDialog: VoiceForwardMiuixDialog.DialogHandle? = null
    private var preparation: VoicePanelPreparation? = null
    private val menuReports = HashSet<String>()
    private fun reportMenu(state: String) {
        if (menuReports.add(state)) HLog.i("[Hchat:VoicePanel] 语音菜单状态: $state")
    }

    fun scheduleInstall() {
        if (closed) return
        // Verified descriptors need no DexKit; install playback before any menu query/queue.
        clickHooks.install()
        menuHooks.install()
        installation.schedule {
            // Retry delayed host classes, without making menus wait on DexKit discovery.
            val playback = clickHooks.install()
            val menus = menuHooks.install()
            playback && menus
        }
    }

    fun destroy() {
        synchronized(this) {
            if (closed) return
            closed = true
            installation.close()
        }
        clickHooks.close()
        menuHooks.close()
        forwarder.close()
        main.removeCallbacksAndMessages(null)
        val cleanup = Runnable {
            clearMenuMessageBinding()
            previewDialog?.close(); previewDialog = null
            preparation?.close(); preparation = null
            floating?.close()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) cleanup.run() else main.post(cleanup)
    }

    private fun addPreviewMenu(menu: Any, view: View, message: Any, activity: Activity) {
        clearMenuMessageBinding()
        if (!enabled()) return
        if (takeoverEnabled()) {
            KavaReflector.invokeMethod(menu, "removeItem", MENU_ITEM_ID)
            reportMenu("takeover-on/hidden")
            return
        }
        if (!VoicePanelNativeMessages.isVoice(message)) return
        val id = VoicePanelNativeMessages.id(message)
        if (id <= 0L) return
        val item = addMenuItem(menu, view) ?: run { reportMenu("takeover-off/add-returned-null"); return }
        reportMenu("takeover-off/语音接管已加入")
        val binding = MenuMessageBinding(id, message, WeakReference(activity))
        messagesByMenuItem[item] = binding
        messagesByMenuGroup[item.groupId] = binding
    }

    private fun handlePreviewClick(item: MenuItem) {
        if (!enabled()) return
        if (item.itemId != MENU_ITEM_ID) return
        val binding = messagesByMenuItem.remove(item) ?: messagesByMenuGroup.remove(item.groupId)
        clearMenuMessageBinding()
        if (binding == null || VoicePanelNativeMessages.id(binding.nativeMessage) != binding.msgId) return
        val activity = binding.activity.get()?.takeIf(::alive) ?: return
        // A menu action opts in persistently; subsequent bubble clicks observe this value immediately.
        setTakeover(true)
        // Leave the original menu callback running so WeChat clears native selection/menu state.
        activity.window.decorView.postOnAnimation {
            if (enabled() && takeoverEnabled() && alive(activity)) {
                if (!showPreview(activity, binding.nativeMessage) && floating != null)
                    toast(activity, "语音面板暂未就绪，请稍后重试")
            }
        }
    }

    private fun interceptNativeVoice(activity: Activity, message: Any): Boolean {
        if (!enabled() || !takeoverEnabled()) return false
        if (!alive(activity)) return false
        // Only the verified 8.0.80 shared runtime falls back when it rejects an open.
        val shown = runCatching { showPreview(activity, message) }.onSuccess { shown ->
            if (!shown && floating != null) toast(activity, "语音面板暂未就绪，请稍后重试")
        }.onFailure {
            logger("打开接管语音面板失败", it)
            toast(activity, "语音面板打开失败，请重试")
        }.getOrDefault(false)
        return if (floating != null) shown else true
    }

    private fun showPreview(activity: Activity, native: Any, resolved: Source? = null): Boolean {
        if (!enabled() || !alive(activity)) return false
        val source = resolved ?: resolveSource(native) ?: run {
            toast(activity, "语音消息信息读取失败")
            return false
        }
        previewDialog?.close()
        preparation?.close()
        val work = File(File(context.hostContext().cacheDir, "hchat_voice_preview"), "panel_${UUID.randomUUID()}")
        val session = VoicePanelPreparation(source.resolveFiles, work, logger)
        preparation = session
        val message = source.message
        val declared = VoiceMessageDurationResolver.resolve(native, source.fileName, message.msgId,
            listOf(message.bodyContent(), message.content), 0)
        val senderId = VoicePanelSenderNames.senderId(message,
            WeChatApis.account()?.selfWxId().orEmpty())
        val contacts = WeChatApis.contacts()
        val senderLabel = VoicePanelSenderNames.nickname(senderId, message.isOutgoing(),
            contactName = { contacts?.getContact(it)?.nickname.orEmpty() },
            roomName = { if (message.isGroupChat()) contacts?.getGroupMemberRoomDisplayName(message.talker, it).orEmpty() else "" },
            selfName = { WeChatApis.account()?.selfName().orEmpty() })
        val sentAt = message.createTime.let { if (it in 1L..99_999_999_999L) it * 1000L else it }
        if (floating != null) {
            preparation = null // The shared session, not an Activity-bound panel, now owns preparation.
            return floating.show(activity, message.msgId, declared, senderLabel, sentAt,
                session::prepare, session::close) { owner, audio, accountIsCurrent ->
                if (alive(owner) && accountIsCurrent()) forwarder.forward(owner, audio, accountIsCurrent)
            }
        }
        return runCatching {
            var handle: VoiceForwardMiuixDialog.DialogHandle? = null
            handle = VoicePreviewPanelDialog.show(
                activity = activity,
                declaredDurationMillis = declared,
                sender = senderLabel,
                sentAtMillis = sentAt,
                takeoverEnabled = takeoverEnabled(),
                onTakeoverChanged = { if (!closed) setTakeover(it) },

                prepareAudio = { session.prepare() },
                onDismiss = {
                    session.close()
                    if (preparation === session) preparation = null
                    if (previewDialog === handle) previewDialog = null
                },
                onForward = { audio ->
                    if (alive(activity)) forwarder.forward(activity, audio)
                }
            )
            if (handle.isShowing()) {
                previewDialog = handle
                true
            } else {
                session.close()
                if (preparation === session) preparation = null
                false
            }
        }.getOrElse {
            session.close()
            if (preparation === session) preparation = null
            logger("打开语音面板失败", it)
            false
        }
    }

    private fun resolveSource(native: Any): Source? {
        if (!VoicePanelNativeMessages.isVoice(native)) return null
        val id = VoicePanelNativeMessages.id(native)
        if (id <= 0) return null
        val stored = runCatching { WeChatApis.messageStore()?.getMessageById(id) }
            .onFailure { logger("语音消息记录读取失败", it) }.getOrNull()?.takeIf { it.msgId == id }
        fun value(getter: String, field: String, fallback: String) = VoicePanelNativeMessages.value(native, getter, field, fallback)
        val message = stored ?: WeChatMessage(
            id, 0L, 34, 0, (value("getIsSend", "field_isSend", "isSend") as? Number)?.toInt() ?: 0,
            (value("getCreateTime", "field_createTime", "createTime") as? Number)?.toLong() ?: 0L,
            value("getTalker", "field_talker", "talker")?.toString().orEmpty(),
            value("getContent", "field_content", "content")?.toString().orEmpty(),
            value("getImgPath", "field_imgPath", "imgPath")?.toString().orEmpty(), "", "", 0,
            "", WeChatApis.account()?.selfWxId().orEmpty()
        )
        fun candidates(record: WeChatMessage) = VoicePanelSourceNames.candidates(record,
            value("getImgPath", "field_imgPath", "imgPath")?.toString().orEmpty(),
            value("getContent", "field_content", "content")?.toString().orEmpty())
        val fileName = candidates(message).firstOrNull().orEmpty()
        // The same message may acquire a native storage path after the click. Re-resolve only
        // this identity in the preparation worker; never scan another message's cache.
        val resolveFiles = {
            if (VoicePanelNativeMessages.id(native) != id) throw CancellationException("语音消息已变更")
            val current = runCatching { WeChatApis.messageStore()?.getMessageById(id) }.getOrNull()
                ?.takeIf { it.msgId == id && it.talker == message.talker } ?: message
            val api = WeChatApis.media()?.voices()
            val paths = LinkedHashSet<String>()
            for (name in candidates(current) + "") {
                if (name.isNotBlank() && File(name).isAbsolute) paths.add(name)
                try {
                    val path = api?.resolvePath(native, name).orEmpty()
                    if (path.isNotBlank()) paths.add(path)
                } catch (error: Throwable) {
                    if (error is CancellationException || error is java.io.InterruptedIOException || error is InterruptedException) throw error
                    if (paths.isEmpty() && name.isBlank()) throw IOException("语音文件路径读取失败，请稍后重试", error)
                }
            }
            paths.map(::File)
        }
        return Source(native, message, fileName, resolveFiles)
    }

    private fun clearMenuMessageBinding() { messagesByMenuItem.clear(); messagesByMenuGroup.clear() }
    private fun addMenuItem(menu: Any, view: View): MenuItem? {
        (KavaReflector.invokeMethod(menu, "findItem", MENU_ITEM_ID) as? MenuItem)?.let { return it }
        val groupId = readMenuGroupId(menu)
        val iconRes = menuIconResId(view)
        val method = KavaReflector.findMethod(menu.javaClass, "c", Integer.TYPE, Integer.TYPE,
            Integer.TYPE, CharSequence::class.java, Integer.TYPE)
        // Verified i4.c returns the newly added MenuItem; do not throw its result away.
        return KavaReflector.invokeOrThrow(method, menu, groupId, MENU_ITEM_ID, 0, MENU_TITLE, iconRes) as? MenuItem
    }
    private fun readMenuGroupId(menu: Any): Int {
        val size = (KavaReflector.invokeMethod(menu, "size") as? Number)?.toInt() ?: 0
        for (index in 0 until size) {
            val item = KavaReflector.invokeMethod(menu, "getItem", index) as? MenuItem ?: continue
            return item.groupId
        }
        return 0
    }
    private fun menuIconResId(view: View): Int {
        for (name in arrayOf("icons_filled_play", "icons_filled_volume_up")) {
            for (type in arrayOf("raw", "drawable")) {
                val id = view.resources.getIdentifier(name, type, view.context.packageName)
                if (id != 0) return id
            }
        }
        return android.R.drawable.ic_media_play
    }
    private fun enabled() = !closed
    private fun takeoverEnabled() = prefs.getBoolean(VoicePreviewSettings.KEY_TAKEOVER_ENABLE, VoicePreviewSettings.DEFAULT_TAKEOVER_ENABLE)
    private fun setTakeover(enabled: Boolean) {
        prefs.edit().putBoolean(VoicePreviewSettings.KEY_ENABLE, enabled)
            .putBoolean(VoicePreviewSettings.KEY_TAKEOVER_ENABLE, enabled).apply()
    }
    private fun alive(activity: Activity) = !closed && !activity.isFinishing && !activity.isDestroyed
    private fun toast(activity: Activity, message: String) { if (alive(activity)) Toast.makeText(activity, message, Toast.LENGTH_SHORT).show() }
    private companion object { const val MENU_ITEM_ID = 0x48435650; const val MENU_TITLE = "语音接管" }
}

/** Message-local filename hints; a trailing ':' is not a fourth semantic field. */
internal object VoicePanelSourceNames {
    fun candidates(message: WeChatMessage, nativePath: String, nativeContent: String): List<String> {
        val names = LinkedHashSet<String>()
        fun add(raw: String) {
            val name = raw.trim()
            if (name.isNotBlank() && name.length <= 4096 && '\u0000' !in name &&
                '<' !in name && '\n' !in name && '\r' !in name) names.add(name)
        }
        add(message.imagePath)
        add(nativePath)
        for (raw in listOf(message.bodyContent(), nativeContent)) {
            var body = raw.trim()
            if (message.isGroupChat() && body.contains(":\n")) body = body.substringAfter(":\n").trim()
            if ('<' in body) {
                add(WeChatMessage.xmlAttr(body, "filename").ifBlank { WeChatMessage.xmlTag(body, "filename") })
                continue
            }
            val parts = body.trimEnd(':').split(':')
            val name = when {
                parts.size == 3 && parts[1].toLongOrNull() != null && parts[2].toLongOrNull() != null -> parts[0]
                message.isGroupChat() && parts.size == 4 && parts[2].toLongOrNull() != null &&
                    parts[3].toLongOrNull() != null -> parts[1]
                else -> ""
            }
            // Group voice bodies can be sender:duration:flag rather than a filename.
            if (name.toLongOrNull() == null && !(message.isGroupChat() &&
                    (name.startsWith("wxid_") || name.endsWith("@openim") || name == message.talker))) add(name)
        }
        return names.take(8)
    }
}

/** Voice content can contain sender:duration:flag, never pass that raw string to contacts. */
internal object VoicePanelSenderNames {
    fun senderId(message: WeChatMessage, self: String): String {
        if (message.isOutgoing()) return message.selfWxId.ifBlank { self }.trim()
        if (!message.isGroupChat()) return message.talker.trim()
        return message.content.substringBefore(':').trim()
            .takeIf { it.isNotBlank() && '<' !in it && '\n' !in it && it != message.talker }
            ?: message.sendTalker().substringBefore(':').trim().takeUnless { it == message.talker }.orEmpty()
    }

    fun nickname(id: String, outgoing: Boolean, contactName: (String) -> String,
                 roomName: (String) -> String, selfName: () -> String): String {
        fun display(raw: String): String? = raw.trim().takeIf { name ->
            name.isNotEmpty() && name != id && !name.startsWith("wxid_") &&
                !name.endsWith("@chatroom") && !name.endsWith("@im.chatroom") &&
                !Regex(".*:[0-9]+:[0-9]+.*").matches(name)
        }
        // Room aliases belong to (talker, sender), including our own outgoing group messages.
        if (id.isNotBlank()) runCatching { display(roomName(id)) }.getOrNull()?.let { return it }
        // Both account.selfName and contact.nickname are WeChat nicknames; never use remarks.
        if (outgoing) runCatching { display(selfName()) }.getOrNull()?.let { return it }
        if (id.isNotBlank()) runCatching { display(contactName(id)) }.getOrNull()?.let { return it }
        return if (outgoing) "我" else "未知昵称"
    }
}

/** Closing during native decode defers deletion until the writer exits; no late file recreation. */
internal class VoicePanelPreparation(
    private val resolveFiles: () -> List<File>,
    private val directory: File,
    private val logger: (String, Throwable?) -> Unit,
    private val waitMillis: Long = 3_000L,
    private val inspect: (File, File, () -> Boolean) -> VoicePanelAudio? = { input, work, cancelled ->
        VoicePanelAudioInspector().prepare(input, work, cancelled)
    }
) : AutoCloseable {
    constructor(source: File, directory: File, logger: (String, Throwable?) -> Unit,
        inspect: (File, File, () -> Boolean) -> VoicePanelAudio? = { input, work, cancelled ->
            VoicePanelAudioInspector().prepare(input, work, cancelled)
        }) : this({ listOf(source) }, directory, logger, 3_000L, inspect)

    private val lock = Any()
    @Volatile private var closed = false
    private var running = false
    private var references = 0
    fun prepare(): VoicePanelAudio? {
        synchronized(lock) {
            if (closed || running) return null
            running = true
        }
        return try {
            val audio = awaitAudio() ?: return null
            synchronized(lock) {
                if (closed) null else audio.copy(
                    retain = { retain() },
                    alternative = audio.alternative?.copy(retain = { retain() })
                )
            }
        } catch (error: Throwable) {
            if (closed) return null
            if (error is CancellationException || error is java.io.InterruptedIOException) throw error
            if (error is InterruptedException) {
                Thread.currentThread().interrupt()
                throw java.io.InterruptedIOException("语音读取已取消")
            }
            logger("语音面板音频准备失败", error)
            val message = error.message?.takeIf { it in FAILURE_MESSAGES } ?: DECODE_FAILURE
            throw IOException(message, error)
        } finally {
            synchronized(lock) {
                running = false
                deleteWhenReleased()
            }
        }
    }
    private fun awaitAudio(): VoicePanelAudio? {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMillis.coerceIn(0L, 3_000L))
        val observed = HashMap<String, Pair<Long, Long>>()
        val attempted = HashSet<Triple<String, Long, Long>>()
        var foundBytes = false
        var pathFailed = false
        var lastFailure: Throwable? = null
        var attempt = 0
        while (!closed) {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("语音读取已取消")
            val files = try { resolveFiles().distinctBy { it.absolutePath }.take(16) }
                catch (error: Throwable) {
                    if (error is CancellationException || error is java.io.InterruptedIOException || error is InterruptedException) throw error
                    pathFailed = true
                    emptyList()
                }
            for (file in files) {
                if (closed) return null
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("语音读取已取消")
                val stamp = try {
                    if (!file.isFile || file.length() <= 0L) continue
                    file.length() to file.lastModified()
                } catch (_: SecurityException) { pathFailed = true; continue }
                foundBytes = true
                if (observed.put(file.absolutePath, stamp) != stamp) continue
                if (!attempted.add(Triple(file.absolutePath, stamp.first, stamp.second))) continue
                // A stable stale path must not block another valid path for this message.
                // Each failed decoder owns a separate work directory; never remove the host source.
                val work = File(directory, "candidate_${attempt++}")
                var accepted = false
                try {
                    val audio = inspect(file, work) { closed || Thread.currentThread().isInterrupted }
                    if (closed) return null
                    if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("语音读取已取消")
                    if (audio == null) throw IOException(DECODE_FAILURE)
                    accepted = true
                    return audio
                } catch (error: Throwable) {
                    if (closed) return null
                    if (error is CancellationException || error is java.io.InterruptedIOException || error is InterruptedException) throw error
                    lastFailure = error
                } finally {
                    if (!accepted) work.deleteRecursively()
                }
            }
            if (System.nanoTime() >= deadline) {
                lastFailure?.let { throw it }
                throw IOException(when {
                    foundBytes -> WRITING_FAILURE
                    pathFailed -> PATH_FAILURE
                    else -> MISSING_FAILURE
                })
            }
            Thread.sleep(100L)
        }
        return null
    }
    private fun retain(): AutoCloseable {
        synchronized(lock) {
            // An existing bridge/export lease may hand ownership to another consumer after dismissal.
            // Once the last lease is released a closed session can never be resurrected.
            check(!closed || references > 0) { "语音面板已关闭" }
            references++
        }
        val released = java.util.concurrent.atomic.AtomicBoolean(false)
        return AutoCloseable {
            if (released.compareAndSet(false, true)) synchronized(lock) {
                references--
                deleteWhenReleased()
            }
        }
    }
    private fun deleteWhenReleased() {
        if (closed && !running && references == 0) directory.deleteRecursively()
    }
    override fun close() {
        synchronized(lock) {
            closed = true
            deleteWhenReleased()
        }
    }
    private companion object {
        const val MISSING_FAILURE = "语音文件尚未下载完成，请稍后重试"
        const val WRITING_FAILURE = "语音文件仍在写入，请稍后重试"
        const val PATH_FAILURE = "语音文件路径读取失败，请稍后重试"
        const val DECODE_FAILURE = "语音文件解码失败或格式暂不支持"
        val FAILURE_MESSAGES = setOf(MISSING_FAILURE, WRITING_FAILURE, PATH_FAILURE, DECODE_FAILURE)
    }
}
