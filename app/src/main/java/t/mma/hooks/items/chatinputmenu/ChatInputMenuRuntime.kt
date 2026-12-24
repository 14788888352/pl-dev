package t.mma.hooks.items.chatinputmenu

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.ui.WeChatChatPageApi
import t.mma.hooks.api.ui.WeChatLifecycleApi
import t.mma.hooks.items.conversationgroup.ConversationGroupSendPicker
import t.mma.hooks.items.script.ScriptSendButtonHook
import t.mma.hooks.items.voicepreview.VoicePanelAudioHeaders
import t.mma.ui.miuix.ChatInputBubbleMenu
import t.mma.ui.miuix.ChatInputMenuIcon
import t.mma.ui.miuix.VoiceForwardMiuixDialog

internal class ChatInputMenuRuntime(
    context: Context,
    private val logger: (String, Throwable?) -> Unit
) {
    private val appContext = context.applicationContext ?: context
    private val preferences = ChatInputMenuSettings.preferences(appContext)
    private val main = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(4),
        { runnable -> Thread(runnable, "Hchat-InputMenu").apply { isDaemon = true } }
    )
    private val subscriptions = mutableListOf<ScriptSendButtonHook.Subscription>()
    private val activeRequest = AtomicReference<MenuRequest?>()
    private var lifecycleSubscription: WeChatLifecycleApi.Subscription? = null
    private var chatPageSubscription: WeChatChatPageApi.Subscription? = null
    @Volatile private var closed = false
    private var activeDialog: VoiceForwardMiuixDialog.DialogHandle? = null
    private var dialogRequest: MenuRequest? = null

    private class MenuRequest(activity: Activity, val talker: String, footer: View) {
        val activity = WeakReference(activity)
        val footer = WeakReference(footer)
        val pendingVoice = AtomicReference<ConversationGroupSendPicker.PickedFile?>()
        val awaitingVoiceResult = AtomicBoolean(false)
        val staged = AtomicReference<File?>()

        fun discard() {
            pendingVoice.set(null)
            awaitingVoiceResult.set(false)
            staged.getAndSet(null)?.delete()
        }
    }

    fun install() {
        if (closed || !isSupportedHost()) return
        lifecycleSubscription = WeChatApis.lifecycle()?.subscribe { event ->
            if (event.isDestroy()) {
                activeRequest.get()?.let { request ->
                    if (request.activity.get() === event.activity) cancelRequest(request)
                }
            } else if (event.isResume()) {
                activeRequest.get()?.let { request ->
                    if (request.activity.get() === event.activity) {
                        main.post { dispatchPendingVoice(request) }
                    }
                }
            }
        }
        chatPageSubscription = WeChatApis.chatPage()?.subscribe { event ->
            if (event.isEnter() && event.talker.isNotBlank()) {
                activeRequest.get()?.let { request ->
                    if (event.talker.trim() != request.talker) {
                        cancelRequest(request)
                    } else {
                        main.post { dispatchPendingVoice(request) }
                    }
                }
            } else if (event.isExit()) {
                activeRequest.get()?.let { request ->
                    if (event.talker.trim() == request.talker) {
                        // Activity EXIT uses the Activity class name; the real
                        // Fragment exit uses declaringClass#method. Preserve only
                        // the former while awaiting the system document result.
                        val pickerPause = request.awaitingVoiceResult.get() &&
                            event.activityName == request.activity.get()?.javaClass?.name
                        if (!pickerPause) cancelRequest(request)
                    }
                }
            }
        }
        subscriptions += ScriptSendButtonHook.registerLongPressHandler(
            "${ChatInputMenuSettings.ID}_send",
            ScriptSendButtonHook.LongPressTarget.SEND
        ) { _, footer, anchor -> onLongPress(footer, anchor) }
        subscriptions += ScriptSendButtonHook.registerLongPressHandler(
            "${ChatInputMenuSettings.ID}_plus",
            ScriptSendButtonHook.LongPressTarget.PLUS
        ) { _, footer, anchor -> onLongPress(footer, anchor) }
    }

    fun destroy() {
        if (closed) return
        closed = true
        subscriptions.forEach { runCatching { it.unsubscribe() } }
        subscriptions.clear()
        runCatching { lifecycleSubscription?.unsubscribe() }
        lifecycleSubscription = null
        runCatching { chatPageSubscription?.unsubscribe() }
        chatPageSubscription = null
        activeRequest.getAndSet(null)?.discard()
        worker.shutdownNow()
        main.removeCallbacksAndMessages(null)
        runOnMain {
            val dialog = activeDialog
            activeDialog = null
            dialogRequest = null
            runCatching { dialog?.close() }
                .onFailure { logger("关闭输入栏菜单失败", it) }
        }
    }

    private fun enabled(): Boolean = !closed && runCatching {
        preferences.getBoolean(ChatInputMenuSettings.KEY_ENABLE, ChatInputMenuSettings.DEFAULT_ENABLE)
    }.getOrDefault(ChatInputMenuSettings.DEFAULT_ENABLE)

    // SendGuard may execute under network admission locks. Keep its check local;
    // lifecycle/chat-page events invalidate this identity on exit or replacement.
    private fun isRequestCurrent(request: MenuRequest): Boolean =
        !closed && activeRequest.get() === request

    private fun isRequestOwned(request: MenuRequest): Boolean =
        isRequestCurrent(request) && enabled() &&
            request.activity.get()?.let(::isAlive) == true

    private fun isRequestActive(request: MenuRequest): Boolean =
        isRequestOwned(request) && isCurrentTalker(request.talker)

    fun cancelOpenMenu() {
        activeRequest.get()?.let(::cancelRequest)
    }

    private fun cancelRequest(request: MenuRequest) {
        if (!activeRequest.compareAndSet(request, null)) return
        request.discard()
        runOnMain {
            if (dialogRequest === request) {
                val dialog = activeDialog
                activeDialog = null
                dialogRequest = null
                runCatching { dialog?.close() }
                    .onFailure { logger("取消输入栏菜单失败", it) }
            }
        }
    }

    private fun onLongPress(footer: Any, anchor: View): Boolean {
        if (!enabled() || !isSupportedHost()) return false
        if (footer !is View) return false
        val activity = activityFromContext(footer.context) ?: return false
        if (!isAlive(activity)) return false
        val talker = currentTalker()
        if (talker.isBlank()) return false
        if (Looper.myLooper() == Looper.getMainLooper()) return showMenu(activity, talker, footer, anchor)
        return main.post {
            if (enabled() && isAlive(activity)) showMenu(activity, talker, footer, anchor)
        }
    }

    private fun showMenu(activity: Activity, talker: String, footer: View, anchor: View): Boolean {
        if (!enabled() || !isAlive(activity) || !isSupportedHost() || !isCurrentTalker(talker)) return false
        if (runCatching { activeDialog?.isShowing() == true }.getOrDefault(false)) return false
        activeRequest.get()?.let(::cancelRequest)
        val request = MenuRequest(activity, talker, footer)
        activeRequest.set(request)
        if (!isRequestActive(request)) {
            cancelRequest(request)
            return false
        }
        val actions = ChatInputMenuSettings.actions(preferences)
        var created: VoiceForwardMiuixDialog.DialogHandle? = null
        return runCatching {
            val onSelected: (Int) -> Unit = selected@{ index ->
                if (!isRequestActive(request)) return@selected cancelRequest(request)
                when (actions.getOrNull(index) ?: return@selected cancelRequest(request)) {
                    ChatInputAction.CARD -> sendCard(activity, request)
                    ChatInputAction.VOICE -> pickVoiceFile(activity, request)
                }
            }
            val onDismiss = {
                if (activeDialog === created) {
                    activeDialog = null
                    dialogRequest = null
                }
            }
            val handle = if (usesAnchoredBubble()) {
                ChatInputBubbleMenu.show(
                    activity = activity,
                    anchor = anchor,
                    actions = actions,
                    appearance = ChatInputMenuSettings.appearance(preferences),
                    onCancel = { cancelRequest(request) },
                    onSelected = onSelected,
                    onDismiss = onDismiss
                ) ?: run { cancelRequest(request); return false }
            } else {
                VoiceForwardMiuixDialog.showListChoices(
                    activity = activity,
                    title = "聊天功能",
                    summary = "",
                    position = VoiceForwardMiuixDialog.DialogPosition.CENTER,
                    choices = actions.map { it.title to "" },
                    emptyText = "没有可用的聊天输入栏功能。",
                    dismissText = "关闭",
                    leadingIcon = { index -> ChatInputMenuIcon(actions[index]) },
                    onCancel = { cancelRequest(request) },
                    onSelected = onSelected,
                    onDismiss = onDismiss
                )
            }
            if (!handle.isShowing()) {
                cancelRequest(request)
                return false
            }
            created = handle
            activeDialog = handle
            dialogRequest = request
            true
        }.onFailure {
            cancelRequest(request)
            logger("显示输入栏长按菜单失败", it)
        }.getOrDefault(false)
    }

    private fun sendCard(activity: Activity, request: MenuRequest) {
        val footer = request.footer.get()?.takeIf { it.isAttachedToWindow } ?: return cancelRequest(request)
        val input = (ScriptSendButtonHook.findInputView(footer) as? View)?.takeIf { it.isAttachedToWindow }
            ?: return finish(activity, request, "未找到当前聊天输入框")
        val xml = ScriptSendButtonHook.readInputText(footer)
        if (xml.isBlank()) return finish(activity, request, "输入内容为空！")
        val accepted = submitWorker("发送卡片消息", request) {
            val sent = runCatching {
                val sender = WeChatApis.message().sender()
                isRequestActive(request) && sender?.sendCardXml(request.talker, xml) { isRequestCurrent(request) } == true
            }.onFailure {
                logger("发送卡片消息失败", it)
            }.getOrDefault(false)
            main.post {
                if (!isRequestActive(request)) return@post cancelRequest(request)
                if (!sent) return@post finish(activity, request, "发送卡片消息失败，请检查格式")
                // The host can replace its input view or the user can continue typing during the send.
                runCatching {
                    if (footer.isAttachedToWindow && input.isAttachedToWindow && request.footer.get() === footer &&
                        ScriptSendButtonHook.findInputView(footer) === input &&
                        ScriptSendButtonHook.readInputText(footer) == xml
                    ) ScriptSendButtonHook.clearInputText(footer)
                }.onFailure { logger("清空卡片原文失败", it) }
                cancelRequest(request)
            }
        }
        if (!accepted) finish(activity, request, "输入栏菜单正在处理其他任务")
    }

    private fun pickVoiceFile(activity: Activity, request: MenuRequest) {
        if (!voiceAvailable()) return finish(activity, request, "语音发送 API 未就绪")
        runCatching {
            request.awaitingVoiceResult.set(true)
            ConversationGroupSendPicker.launch(
                activity = activity,
                mimeType = "*/*",
                chooserTitle = "选择语音文件",
                persistReadPermission = false
            ) { picked ->
                if (picked == null) {
                    cancelRequest(request)
                    return@launch
                }
                if (!isRequestOwned(request)) return@launch
                request.pendingVoice.set(picked)
                // Activity results may arrive before onResume restores the
                // current-Activity and talker APIs. Resume/ENTER retries this.
                main.post { dispatchPendingVoice(request) }
            }
        }.onFailure {
            request.awaitingVoiceResult.set(false)
            logger("打开语音文件选择器失败", it)
            finish(activity, request, "打开语音文件选择器失败")
        }
    }

    private fun dispatchPendingVoice(request: MenuRequest) {
        if (!isRequestOwned(request)) {
            request.pendingVoice.set(null)
            request.awaitingVoiceResult.set(false)
            return
        }
        val activity = request.activity.get() ?: return
        val currentActivity = runCatching {
            WeChatApis.currentActivity()?.currentActivity()
        }.getOrNull()
        if (currentActivity !== activity || !isRequestActive(request)) return
        val picked = request.pendingVoice.getAndSet(null) ?: return
        request.awaitingVoiceResult.set(false)
        val accepted = submitWorker("读取语音文件", request) { prepareVoice(activity, picked, request) }
        if (!accepted) finish(activity, request, "输入栏菜单正在处理其他任务")
    }

    private fun prepareVoice(
        activity: Activity,
        picked: ConversationGroupSendPicker.PickedFile,
        request: MenuRequest
    ) {
        val file = materializeVoice(picked, request)
        var staged = false
        try {
            val format = VoicePanelAudioHeaders.detect(file)
            if (format == "未知格式" || !VoicePanelAudioHeaders.hasPayload(file, format) ||
                (format == "M4A/MP4" && !hasAudioTrack(file))
            ) return finish(activity, request, "请选择有效的音频文件")
            val voices = WeChatApis.media()?.voices() ?: return finish(activity, request, "语音发送 API 未就绪")
            val duration = voices.detectDurationMillis(file.absolutePath)
            if (!isRequestActive(request)) return cancelRequest(request)
            request.staged.set(file)
            staged = true
            // Cancellation can race the hand-off, including shutdownNow() clearing the queued callbacks.
            if (!isRequestCurrent(request) || !main.post { confirmVoice(activity, request, format, duration) }) {
                request.discard()
                cancelRequest(request)
            }
        } finally {
            if (!staged) file.delete()
        }
    }

    private fun hasAudioTrack(file: File): Boolean = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
        } finally {
            retriever.release()
        }
    }.getOrDefault(false)

    private fun confirmVoice(activity: Activity, request: MenuRequest, format: String, duration: Int) {
        if (!isRequestActive(request)) return cancelRequest(request)
        runCatching {
            val handle = VoiceForwardMiuixDialog.showNumberInput(
                activity = activity, title = "发送语音文件", label = "语音时长（毫秒）",
                initialValue = duration, minValue = 1, invalidText = "时长格式不正确",
                onDismiss = {
                    if (dialogRequest === request) {
                        activeDialog = null
                        dialogRequest = null
                    }
                },
                onCancel = { cancelRequest(request) },
                onConfirm = { millis ->
                    val accepted = submitWorker("发送语音文件", request) {
                        val file = request.staged.getAndSet(null) ?: return@submitWorker
                        try {
                            val sent = isRequestActive(request) && WeChatApis.media()?.voices()?.sendPickedVoice(
                                request.talker, file, format, millis
                            ) { isRequestCurrent(request) } == true
                            finish(activity, request, if (sent) "语音文件已发送" else "语音文件发送失败")
                        } finally {
                            file.delete()
                        }
                    }
                    if (!accepted) finish(activity, request, "输入栏菜单正在处理其他任务")
                }
            )
            if (!handle.isShowing()) return cancelRequest(request)
            activeDialog = handle
            dialogRequest = request
        }.onFailure {
            logger("显示语音确认框失败", it)
            finish(activity, request, "打开语音确认框失败")
        }
    }

    private fun voiceAvailable(): Boolean = runCatching {
        WeChatApis.media()?.voices()?.isAvailable() == true
    }.getOrDefault(false)

    private fun materializeVoice(picked: ConversationGroupSendPicker.PickedFile, request: MenuRequest): File {
        check(isRequestActive(request) && !Thread.currentThread().isInterrupted) { "发送任务已取消" }
        val root = File(appContext.cacheDir, VOICE_CACHE_DIR)
        check((root.isDirectory || root.mkdirs()) && root.isDirectory) { "无法创建语音临时目录" }
        cleanupStaleVoiceFiles(root)
        val target = File.createTempFile(VOICE_FILE_PREFIX, ".bin", root)
        var copied = false
        try {
            check(isRequestActive(request) && !Thread.currentThread().isInterrupted) { "发送任务已取消" }
            val input = appContext.contentResolver.openInputStream(picked.uri)
                ?: error("无法读取所选音频文件")
            input.use { source ->
                FileOutputStream(target, false).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        check(isRequestActive(request) && !Thread.currentThread().isInterrupted) { "发送任务已取消" }
                        val count = source.read(buffer)
                        check(isRequestActive(request) && !Thread.currentThread().isInterrupted) { "发送任务已取消" }
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            }
            check(isRequestActive(request) && !Thread.currentThread().isInterrupted) { "发送任务已取消" }
            check(target.isFile && target.length() > 0L) { "所选音频文件为空" }
            copied = true
            return target
        } finally {
            if (!copied) runCatching { target.delete() }
        }
    }

    private fun cleanupStaleVoiceFiles(root: File) {
        val cutoff = System.currentTimeMillis() - CACHE_MAX_AGE_MS
        root.listFiles()?.forEach { file ->
            if (file.isFile && file.name.startsWith(VOICE_FILE_PREFIX) && file.lastModified() < cutoff) {
                runCatching { file.delete() }
            }
        }
    }

    private fun submitWorker(
        label: String,
        request: MenuRequest,
        task: () -> Unit
    ): Boolean {
        if (!isRequestActive(request)) return false
        return try {
            worker.execute {
                if (!isRequestActive(request)) return@execute cancelRequest(request)
                runCatching { task() }.onFailure {
                    logger("$label 失败", it)
                    request.activity.get()?.let { host -> finish(host, request, "${label}失败") } ?: cancelRequest(request)
                }
            }
            true
        } catch (error: RejectedExecutionException) {
            logger("$label 队列已满", error)
            false
        }
    }

    private fun currentTalker(): String =
        runCatching { WeChatApis.chatPage()?.currentTalker().orEmpty().trim() }.getOrDefault("")

    private fun isCurrentTalker(talker: String): Boolean =
        talker.isNotBlank() && currentTalker() == talker

    private fun finish(activity: Activity, request: MenuRequest, message: String) {
        runOnMain {
            if (isRequestActive(request)) toast(activity, message)
            cancelRequest(request)
        }
    }

    private fun toast(activity: Activity, message: String) {
        if (!enabled() || !isAlive(activity)) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
        } else {
            main.post { if (enabled() && isAlive(activity)) Toast.makeText(activity, message, Toast.LENGTH_SHORT).show() }
        }
    }

    private fun runOnMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post(action)
    }

    private fun activityFromContext(context: Context?): Activity? {
        var current = context
        var depth = 0
        while (current != null && depth < 8) {
            if (current is Activity) return current
            current = (current as? ContextWrapper)?.baseContext
            depth++
        }
        return null
    }

    private fun isAlive(activity: Activity): Boolean =
        !activity.isFinishing && (android.os.Build.VERSION.SDK_INT < 17 || !activity.isDestroyed)

    private fun usesAnchoredBubble(): Boolean = runCatching {
        val version = WeChatApis.version()
        version?.versionName() == "8.0.80" && version.versionCode() == 3220L
    }.getOrDefault(false)

    companion object {
        private const val HOST_PACKAGE = "com.tencent.mm"
        private const val VOICE_CACHE_DIR = "hchat_chat_input_menu_voice"
        private const val VOICE_FILE_PREFIX = "hchat_voice_"
        private const val CACHE_MAX_AGE_MS = 24L * 60L * 60L * 1000L

        fun isSupportedHost(): Boolean = runCatching {
            // ScriptSendButtonHook verifies the actual ChatFooter controls before dispatch.
            WeChatApis.version()?.packageName() == HOST_PACKAGE
        }.getOrDefault(false)
    }
}
