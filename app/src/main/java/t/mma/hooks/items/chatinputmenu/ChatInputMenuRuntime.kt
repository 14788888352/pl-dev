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
import t.mma.hooks.items.sendcardvoice.SendCardVoiceFilePicker
import t.mma.hooks.items.tiantianmusic.TiantianMusicAudioProcessor
import t.mma.hooks.items.tiantianmusic.TiantianMusicFilePicker
import t.mma.hooks.items.tiantianmusic.TiantianMusicFiles
import t.mma.hooks.items.script.ScriptSendButtonHook
import t.mma.hooks.items.voicepreview.VoicePanelAudioHeaders
import t.mma.ui.miuix.ChatInputBubbleMenu
import t.mma.ui.miuix.ChatInputMenuIcon
import t.mma.ui.miuix.VoiceForwardMiuixDialog
import t.mma.ui.miuix.TiantianMusicDialog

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
        val pendingVoice = AtomicReference<File?>()
        val awaitingVoiceResult = AtomicBoolean(false)
        val staged = AtomicReference<File?>()
        val files = TiantianMusicFiles()
        val musicBusy = AtomicBoolean(false)
        val musicTicket = AtomicReference<TiantianMusicFilePicker.Ticket?>()
        val musicCallback = AtomicReference<((TiantianMusicAudioProcessor.Track?) -> Unit)?>()
        val pendingMusic = AtomicReference<TiantianMusicFilePicker.Result.Selected?>()

        fun discard() {
            pendingVoice.getAndSet(null)?.let { runCatching { it.delete() } }
            awaitingVoiceResult.set(false)
            staged.getAndSet(null)?.let(files::retire)
            musicCallback.set(null)
            musicTicket.getAndSet(null)?.cancel()
            pendingMusic.getAndSet(null)?.let { File(it.path).delete() }
            musicBusy.set(false)
            files.close()
        }
    }

    private class Work(private val task: () -> Unit, private val aborted: () -> Unit) : Runnable {
        private val consumed = AtomicBoolean(false)
        override fun run() { if (consumed.compareAndSet(false, true)) task() }
        fun cancel() { if (consumed.compareAndSet(false, true)) aborted() }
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
                        main.post { dispatchPendingVoice(request); dispatchPendingMusic(request) }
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
                        main.post { dispatchPendingVoice(request); dispatchPendingMusic(request) }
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
        worker.shutdownNow().forEach { (it as? Work)?.cancel() }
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
        val actions = ChatInputMenuSettings.actions(preferences, includeMusic = isTiantianMusicBuild())
        var created: VoiceForwardMiuixDialog.DialogHandle? = null
        return runCatching {
            val onSelected: (Int) -> Unit = selected@{ index ->
                if (!isRequestActive(request)) return@selected cancelRequest(request)
                when (actions.getOrNull(index) ?: return@selected cancelRequest(request)) {
                    ChatInputAction.CARD -> sendCard(activity, request)
                    ChatInputAction.VOICE -> pickVoiceFile(activity, request)
                    ChatInputAction.MUSIC -> openTiantianMusic(activity, request)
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
            SendCardVoiceFilePicker.launch(activity) { result ->
                val path = (result as? SendCardVoiceFilePicker.Result.Selected)?.path
                if (path == null) {
                    cancelRequest(request)
                    return@launch
                }
                val picked = File(path)
                if (!isRequestOwned(request)) {
                    runCatching { picked.delete() }
                    return@launch
                }
                request.pendingVoice.set(picked)
                if (!isRequestOwned(request)) { request.pendingVoice.getAndSet(null)?.delete(); return@launch }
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
            request.pendingVoice.getAndSet(null)?.delete()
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
        val owned = request.files.own(picked)
        if (!owned || !request.files.acquire(picked)) {
            if (owned) request.files.retire(picked)
            return
        }
        val accepted = submitWorker("读取语音文件", request, onAborted = { request.files.release(picked); request.files.retire(picked) }) {
            var retained = false
            try {
                prepareVoice(activity, picked, request)
                retained = request.staged.get() === picked && isRequestCurrent(request)
            } finally {
                request.files.release(picked)
                if (!retained) request.files.retire(picked)
            }
        }
        if (!accepted) { request.files.release(picked); request.files.retire(picked); finish(activity, request, "输入栏菜单正在处理其他任务") }
    }

    private fun prepareVoice(
        activity: Activity,
        picked: File,
        request: MenuRequest
    ) {
        val file = picked
        var staged = false
        try {
            val format = VoicePanelAudioHeaders.detect(file)
            if (format == "未知格式" || !VoicePanelAudioHeaders.hasPayload(file, format) ||
                (format == "M4A/MP4" && !hasAudioTrack(file))
            ) return finish(activity, request, "请选择有效的音频文件")
            val voices = WeChatApis.media()?.voices() ?: return finish(activity, request, "语音发送 API 未就绪")
            val duration = voices.detectDurationMillis(file.absolutePath)
            if (!isRequestActive(request)) return cancelRequest(request)
            request.staged.getAndSet(file)?.let(request.files::retire)
            staged = true
            // Cancellation can race the hand-off, including shutdownNow() clearing the queued callbacks.
            if (!isRequestCurrent(request) || !main.post { confirmVoice(activity, request, format, duration) }) {
                request.discard()
                cancelRequest(request)
            }
        } finally {
            if (!staged) request.files.retire(file)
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
                        if (!request.files.acquire(file)) return@submitWorker
                        try {
                            val sent = isRequestActive(request) && WeChatApis.media()?.voices()?.sendPickedVoice(
                                request.talker, file, format, millis
                            ) { isRequestCurrent(request) } == true
                            finish(activity, request, if (sent) "语音文件已发送" else "语音文件发送失败")
                        } finally {
                            request.files.release(file)
                            request.files.retire(file)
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

    private fun openTiantianMusic(activity: Activity, request: MenuRequest) {
        if (!isTiantianMusicBuild()) return cancelRequest(request)
        runCatching {
            val handle = TiantianMusicDialog.show(
                activity = activity,
                talker = request.talker,
                isAllowed = { isRequestActive(request) },
                onPickAudio = { callback ->
                    if (!isRequestActive(request) || !request.musicBusy.compareAndSet(false, true)) {
                        callback(null)
                    } else {
                        request.musicCallback.set(callback)
                        request.awaitingVoiceResult.set(true)
                        val ticket = TiantianMusicFilePicker.launch(activity) picker@{ result ->
                            val selected = result as? TiantianMusicFilePicker.Result.Selected
                            if (selected == null) {
                                request.awaitingVoiceResult.set(false)
                                request.musicBusy.set(false)
                                request.musicCallback.getAndSet(null)?.let { callback ->
                                    runCatching { callback(null) }
                                        .onFailure { logger("导入本地音频取消回调异常", it) }
                                }
                                return@picker
                            }
                            if (!isRequestOwned(request)) {
                                File(selected.path).delete()
                                return@picker
                            }
                            request.pendingMusic.getAndSet(selected)?.let { File(it.path).delete() }
                            if (!isRequestOwned(request)) { request.pendingMusic.getAndSet(null)?.let { File(it.path).delete() }; return@picker }
                            main.post { dispatchPendingMusic(request) }
                        }
                        request.musicTicket.set(ticket)
                        if (!isRequestOwned(request)) request.musicTicket.getAndSet(null)?.cancel()
                    }
                },
                onFindChorus = { track, callback ->
                    musicTask(request, track, "分析副歌", null, callback) {
                        TiantianMusicAudioProcessor.suggestChorus(track) { !isRequestActive(request) || Thread.currentThread().isInterrupted }
                    }
                },
                onPreview = { track, start, end, dynamic, callback ->
                    musicTask(request, track, "生成试听", null, callback) {
                        val output = File(appContext.cacheDir, "hchat_tiantian_${System.nanoTime()}.wav")
                        val owned = request.files.own(output)
                        if (!owned || !request.files.acquire(output)) {
                            if (owned) request.files.retire(output)
                            null
                        } else try {
                            if (TiantianMusicAudioProcessor.createPreview(track, start, end, dynamic, output) {
                                    !isRequestActive(request) || Thread.currentThread().isInterrupted
                                } > 0) output else { request.files.retire(output); null }
                        } finally { request.files.release(output) }
                    }
                },
                onReleaseFile = { request.files.retire(it) },
                onSendVoice = { track, startMs, endMs, dynamic, callback ->
                    musicTask(request, track, "生成并发送天天动听语音", false, callback) {
                            val output = File(appContext.cacheDir, "hchat_tiantian_${System.nanoTime()}.silk")
                            try {
                                val duration = TiantianMusicAudioProcessor.createVoice(
                                    track, startMs, endMs, dynamic, output
                                ) { !isRequestActive(request) || Thread.currentThread().isInterrupted }
                                duration > 0 && isRequestActive(request) &&
                                    (WeChatApis.media()?.voices()?.sendPickedVoice(
                                        request.talker, output, "SILK", duration
                                    ) { isRequestCurrent(request) } == true)
                            } finally { output.delete() }
                    }
                },
                onSendAudioFile = { track, title, callback ->
                    musicTask(request, track, "发送本地音频文件", false, callback) {
                                isRequestActive(request) &&
                                    (WeChatApis.media()?.files()?.send(
                                        request.talker, track.file.absolutePath, title, ""
                                    ) { isRequestCurrent(request) } == true)
                    }
                },
                onSendMusicLink = { webpageUrl, musicDataUrl, title, artist, callback ->
                    musicTask(request, null, "发送音乐卡片", false, callback) {
                                isRequestActive(request) && TiantianMusicLinks.valid(webpageUrl) &&
                                    TiantianMusicLinks.valid(musicDataUrl) && title.isNotBlank() &&
                                    (WeChatApis.media()?.files()?.shareMusic(
                                        request.talker, title, artist, webpageUrl, musicDataUrl, ByteArray(0), APP_ID
                                    ) { isRequestCurrent(request) } == true)
                    }
                },
                onDismiss = {
                    if (dialogRequest === request) {
                        activeDialog = null
                        dialogRequest = null
                    }
                    cancelRequest(request)
                }
            )
            if (!handle.isShowing() || !isRequestActive(request)) {
                handle.close()
                return
            }
            activeDialog = handle
            dialogRequest = request
        }.onFailure {
            logger("打开天天动听失败", it)
            finish(activity, request, "天天动听暂时无法打开")
        }
    }

    private fun dispatchPendingMusic(request: MenuRequest) {
        if (!isRequestOwned(request)) {
            request.pendingMusic.getAndSet(null)?.let { File(it.path).delete() }
            request.musicCallback.getAndSet(null)?.let { callback ->
                runCatching { callback(null) }
                    .onFailure { logger("导入本地音频失效回调异常", it) }
            }
            request.musicBusy.set(false)
            return
        }
        val activity = request.activity.get() ?: run {
            request.pendingMusic.getAndSet(null)?.let { File(it.path).delete() }
            request.musicCallback.getAndSet(null)?.let { callback ->
                runCatching { callback(null) }
                    .onFailure { logger("导入本地音频页面失效回调异常", it) }
            }
            request.musicBusy.set(false)
            return
        }
        if (WeChatApis.currentActivity()?.currentActivity() !== activity || !isRequestActive(request)) return
        val selected = request.pendingMusic.getAndSet(null) ?: return
        request.awaitingVoiceResult.set(false)
        request.musicTicket.set(null)
        val picked = File(selected.path)
        val callback = request.musicCallback.getAndSet(null) ?: run {
            request.musicBusy.set(false)
            File(selected.path).delete()
            return
        }
        val owned = request.files.own(picked)
        if (!owned || !request.files.acquire(picked)) {
            if (owned) request.files.retire(picked)
            request.musicBusy.set(false)
            runCatching { callback(null) }
                .onFailure { logger("导入本地音频失败回调异常", it) }
            return
        }
        fun cleanup() { request.files.release(picked); request.files.retire(picked); request.musicBusy.set(false) }
        if (!submitWorker("导入本地音频", request, onAborted = ::cleanup) {
                val imported = try {
                    TiantianMusicAudioProcessor.importAudio(appContext, picked, selected.displayName) {
                        !isRequestActive(request) || Thread.currentThread().isInterrupted
                    }
                } finally { cleanup() }
                if (imported != null && !request.files.own(imported.file)) return@submitWorker
                if (!main.post {
                    if (isRequestActive(request)) {
                        runCatching { callback(imported) }
                            .onFailure {
                                imported?.file?.let(request.files::retire)
                                logger("导入本地音频结果回调异常", it)
                            }
                    } else imported?.file?.let(request.files::retire)
                }) {
                    imported?.file?.let(request.files::retire)
                }
            }) {
                cleanup()
                runCatching { callback(null) }
                    .onFailure { logger("导入本地音频失败回调异常", it) }
            }
    }

    private fun <T> musicTask(request: MenuRequest, track: TiantianMusicAudioProcessor.Track?, label: String,
                              failure: T, callback: (T) -> Unit, work: () -> T) {
        if (!isRequestActive(request) || !request.musicBusy.compareAndSet(false, true)) { callback(failure); return }
        if (track != null && !request.files.acquire(track.file)) { request.musicBusy.set(false); callback(failure); return }
        fun release() { track?.let { request.files.release(it.file) }; request.musicBusy.set(false) }
        if (!submitWorker(label, request, onAborted = ::release) {
                val result = try { runCatching(work).onFailure { logger("$label 失败", it) }.getOrDefault(failure) }
                    finally { release() }
                if (!main.post {
                    if (isRequestActive(request)) {
                        runCatching { callback(result) }
                            .onFailure {
                                if (result is File) request.files.retire(result)
                                logger("$label 结果回调异常", it)
                            }
                    } else if (result is File) request.files.retire(result)
                } && result is File) request.files.retire(result)
            }) {
                release()
                runCatching { callback(failure) }
                    .onFailure { logger("$label 失败回调异常", it) }
            }
    }

    private fun submitWorker(
        label: String,
        request: MenuRequest,
        onAborted: () -> Unit = {},
        task: () -> Unit
    ): Boolean {
        if (!isRequestActive(request)) return false
        return try {
            worker.execute(Work({
                if (!isRequestActive(request)) { onAborted(); cancelRequest(request) }
                else runCatching { task() }.onFailure {
                    logger("$label 失败", it)
                    request.activity.get()?.let { host -> finish(host, request, "${label}失败") } ?: cancelRequest(request)
                }
            }, onAborted))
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

    private fun isTiantianMusicBuild(): Boolean = runCatching {
        val version = WeChatApis.version()
        version?.versionName() == "8.0.80" && version.versionCode() == 3220L
    }.getOrDefault(false)

    companion object {
        private const val HOST_PACKAGE = "com.tencent.mm"
        private const val APP_ID = "wx4310bbd51be7d979"

        fun isSupportedHost(): Boolean = runCatching {
            // ScriptSendButtonHook verifies the actual ChatFooter controls before dispatch.
            WeChatApis.version()?.packageName() == HOST_PACKAGE
        }.getOrDefault(false)
    }
}
