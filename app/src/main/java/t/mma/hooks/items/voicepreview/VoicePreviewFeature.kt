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
    private data class Source(val native: Any, val message: WeChatMessage, val fileName: String, val file: File)
    private val prefs = HchatStorage.preferences(context.hostContext(), VoicePreviewSettings.PREFS_NAME)
    private val main = Handler(Looper.getMainLooper())
    private val messagesByMenuItem = Collections.synchronizedMap(WeakHashMap<MenuItem, MenuMessageBinding>())
    private val messagesByMenuGroup = HashMap<Int, MenuMessageBinding>()
    private val installation = DexInstallScheduler.installation(VoicePreviewFeature.ID, "语音面板")
    private val clickHooks = VoicePanelMessageClicks(context, { enabled() && takeoverEnabled() }, ::interceptNativeVoice, logger)
    private val forwarder = VoicePanelForwarder(logger)
    private val menuHooks = VoicePanelMenus(context, ::addPreviewMenu, ::handlePreviewClick, logger)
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
            if (enabled() && takeoverEnabled() && alive(activity)) showPreview(activity, binding.nativeMessage)
        }
    }

    private fun interceptNativeVoice(activity: Activity, message: Any): Boolean {
        if (!enabled() || !takeoverEnabled()) return false
        if (!alive(activity)) return false
        // Once the user opts in, a voice click never silently falls back to native playback.
        runCatching { showPreview(activity, message) }.onFailure {
            logger("打开接管语音面板失败", it)
            toast(activity, "语音面板打开失败，请重试")
        }
        return true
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
        val session = VoicePanelPreparation(source.file, work, logger)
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
                    if (alive(activity)) forwarder.forward(activity, audio.sourcePath, audio.realDurationMillis)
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
            .onFailure { logger("语音消息记录读取失败", it) }.getOrNull()
        fun value(getter: String, field: String, fallback: String) = VoicePanelNativeMessages.value(native, getter, field, fallback)
        val message = stored ?: WeChatMessage(
            id, 0L, 34, 0, (value("getIsSend", "field_isSend", "isSend") as? Number)?.toInt() ?: 0,
            (value("getCreateTime", "field_createTime", "createTime") as? Number)?.toLong() ?: 0L,
            value("getTalker", "field_talker", "talker")?.toString().orEmpty(),
            value("getContent", "field_content", "content")?.toString().orEmpty(),
            value("getImgPath", "field_imgPath", "imgPath")?.toString().orEmpty(), "", "", 0,
            "", WeChatApis.account()?.selfWxId().orEmpty()
        )
        var fileName = message.imagePath
        if (fileName.isBlank()) {
            val body = message.bodyContent()
            val parts = body.trimEnd('\n', '\r').split(':')
            fileName = if (parts.size >= 3 && '<' !in body) (if (parts.size == 4) parts[1] else parts[0]).trim()
                else WeChatMessage.xmlAttr(body, "filename").ifBlank { WeChatMessage.xmlTag(body, "filename") }
        }
        val path = runCatching { WeChatApis.media()?.voices()?.resolvePath(native, fileName).orEmpty() }
            .onFailure { logger("语音消息路径读取失败", it) }.getOrDefault("")
        val file = if (path.isNotBlank()) File(path)
            else File(context.hostContext().cacheDir, "unavailable_voice_$id")
        return Source(native, message, fileName, file)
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
    private val source: File,
    private val directory: File,
    private val logger: (String, Throwable?) -> Unit,
    private val inspect: (File, File, () -> Boolean) -> VoicePanelAudio? = { input, work, cancelled ->
        VoicePanelAudioInspector().prepare(input, work, cancelled)
    }
) : AutoCloseable {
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
            val audio = inspect(source, directory) { closed }
            synchronized(lock) {
                if (closed) null else audio?.copy(retain = { retain() })
            }
        } catch (error: Throwable) {
            logger("语音面板音频准备失败", error)
            null
        } finally {
            synchronized(lock) {
                running = false
                deleteWhenReleased()
            }
        }
    }
    private fun retain(): AutoCloseable {
        synchronized(lock) {
            check(!closed) { "语音面板已关闭" }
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
}
