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
import t.mma.hooks.items.tiantianmusic.TiantianMusicFiles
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
    // Never speculate during menu browsing, and never queue music work ahead of
    // ordinary card/voice actions. At most one current request may wait here.
    private val musicWorker = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(1),
        { runnable -> Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            runnable.run()
        }, "Hchat-InputMusic").apply { isDaemon = true } }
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
        val musicSession = AtomicReference<TiantianMusicModuleSession?>()
        val musicPreparation = AtomicReference<MusicPreparation?>()

        fun discard() {
            musicPreparation.getAndSet(null)?.cancel()
            pendingVoice.getAndSet(null)?.let { runCatching { it.delete() } }
            awaitingVoiceResult.set(false)
            staged.getAndSet(null)?.let(files::retire)
            musicSession.getAndSet(null)?.close()
            files.close()
        }
    }

    private class Work(private val task: () -> Unit, private val aborted: () -> Unit) : Runnable {
        private val consumed = AtomicBoolean(false)
        override fun run() { if (consumed.compareAndSet(false, true)) task() }
        fun cancel() { if (consumed.compareAndSet(false, true)) aborted() }
    }

    private class MusicPreparation(private val removeQueued: (Work) -> Unit) {
        val cancelled = AtomicBoolean(false)
        val completed = AtomicBoolean(false)
        val queued = AtomicReference<Work?>()
        // Presentation state is accessed on main and retired with its request.
        var loadingTask: Runnable? = null
        var loading: VoiceForwardMiuixDialog.DialogHandle? = null

        fun cancel() {
            cancelled.set(true)
            queued.getAndSet(null)?.let { work -> removeQueued(work); work.cancel() }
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
                        main.post { resumeRequest(request) }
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
                        main.post { resumeRequest(request) }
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
        activeRequest.getAndSet(null)?.let { request ->
            retireMusicPreparation(request)
            request.discard()
        }
        worker.shutdownNow().forEach { (it as? Work)?.cancel() }
        musicWorker.shutdownNow().forEach { (it as? Work)?.cancel() }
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
        retireMusicPreparation(request)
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

    private fun resumeRequest(request: MenuRequest) {
        if (!isRequestOwned(request)) return cancelRequest(request)
        runCatching { request.musicSession.get()?.resume() }.onFailure {
            logger("恢复天天动听文件选择状态失败", it)
            cancelRequest(request)
        }
        // Ordinary voice results still wait for the host's Activity/talker APIs.
        dispatchPendingVoice(request)
    }

    private fun openTiantianMusic(activity: Activity, request: MenuRequest) {
        if (!isTiantianMusicBuild() || !isRequestActive(request)) return cancelRequest(request)
        val preparation = MusicPreparation { musicWorker.remove(it) }
        if (!request.musicPreparation.compareAndSet(null, preparation)) return
        val delayedLoading = Runnable {
            preparation.loadingTask = null
            if (!isMusicPreparationActive(request, preparation)) return@Runnable cancelRequest(request)
            if (preparation.completed.get()) return@Runnable
            val owner = request.activity.get() ?: return@Runnable cancelRequest(request)
            runCatching {
                var loading: VoiceForwardMiuixDialog.DialogHandle? = null
                loading = VoiceForwardMiuixDialog.showLoading(
                    activity = owner, title = "天天动听", message = "正在准备音乐工厂面板...",
                    onDismiss = {
                        if (dialogRequest === request && activeDialog === loading) {
                            activeDialog = null; dialogRequest = null
                        }
                        if (preparation.loading === loading) cancelRequest(request)
                    }
                )
                preparation.loading = loading
                if (!loading.isShowing() || !isMusicPreparationActive(request, preparation)) {
                    preparation.loading = null
                    loading.close()
                    cancelRequest(request)
                } else { activeDialog = loading; dialogRequest = request }
            }.onFailure {
                logger("打开天天动听加载层失败", it)
                finish(owner, request, "天天动听暂时无法打开")
            }
        }
        preparation.loadingTask = delayedLoading
        if (!main.postDelayed(delayedLoading, 180L)) return cancelRequest(request)
        val work = Work({
            preparation.queued.set(null)
            if (!isMusicPreparationActive(request, preparation)) return@Work cancelRequest(request)
            runCatching {
                val owner = request.activity.get() ?: return@runCatching cancelRequest(request)
                val session = TiantianMusicModuleSession.prepare(
                    context = appContext,
                    activity = owner,
                    classLoader = owner.classLoader,
                    talker = request.talker,
                    isAllowed = { isMusicPreparationActive(request, preparation) },
                    onPickerState = { request.awaitingVoiceResult.set(it && isRequestCurrent(request)) },
                    onDismiss = { cancelRequest(request) },
                    isCurrent = { !preparation.cancelled.get() && isRequestCurrent(request) }
                )
                // Cancellation may have discarded this request while prepare was
                // running. Publish first, then recheck so neither race leaks it.
                if (!request.musicSession.compareAndSet(null, session)) {
                    session.close()
                    return@runCatching
                }
                preparation.completed.set(true)
                if (!isMusicPreparationActive(request, preparation)) return@runCatching discardMusicSession(request, session)
                if (!main.post {
                    if (!isMusicPreparationActive(request, preparation)) return@post discardMusicSession(request, session)
                    runCatching {
                        preparation.loadingTask?.let(main::removeCallbacks)
                        preparation.loadingTask = null
                        val loadingHandle = preparation.loading
                        preparation.loading = null
                        if (dialogRequest === request && activeDialog === loadingHandle) {
                            activeDialog = null
                            dialogRequest = null
                        }
                        loadingHandle?.close()
                        val decor = owner.window?.decorView ?: return@post discardMusicSession(request, session)
                        // Remove the entire loading overlay before the original
                        // panel creates its next UI layer on a fresh frame.
                        decor.postOnAnimation {
                            if (!isMusicPreparationActive(request, preparation)) return@postOnAnimation discardMusicSession(request, session)
                            runCatching {
                                session.show()
                                if (!session.isShowing() || !isMusicPreparationActive(request, preparation)) {
                                    discardMusicSession(request, session)
                                } else {
                                    activeDialog = session
                                    dialogRequest = request
                                }
                            }.onFailure {
                                logger("显示天天动听原面板失败", it)
                                finish(owner, request, "天天动听暂时无法打开")
                            }
                        }
                    }.onFailure {
                        logger("切换天天动听加载层失败", it)
                        finish(owner, request, "天天动听暂时无法打开")
                    }
                }) discardMusicSession(request, session)
            }.onFailure {
                preparation.completed.set(true)
                if (preparation.cancelled.get() || !isRequestCurrent(request)) {
                    cancelRequest(request)
                    return@onFailure
                }
                logger("准备天天动听失败", it)
                request.activity.get()?.let { owner -> finish(owner, request, preparationFailureMessage(it)) }
                    ?: cancelRequest(request)
            }
        }, {})
        preparation.queued.set(work)
        if (preparation.cancelled.get()) return work.cancel()
        try {
            musicWorker.execute(work)
            if (preparation.cancelled.get()) { musicWorker.remove(work); work.cancel() }
        } catch (failure: RejectedExecutionException) {
            preparation.queued.compareAndSet(work, null)
            work.cancel()
            logger("准备天天动听队列已满", failure)
            finish(activity, request, "输入栏菜单正在处理其他任务")
        }
    }

    private fun isMusicPreparationActive(request: MenuRequest, preparation: MusicPreparation): Boolean =
        !preparation.cancelled.get() && request.musicPreparation.get() === preparation && isRequestActive(request)

    private fun retireMusicPreparation(request: MenuRequest) {
        val preparation = request.musicPreparation.getAndSet(null) ?: return
        preparation.cancel()
        runOnMain {
            preparation.loadingTask?.let(main::removeCallbacks)
            preparation.loadingTask = null
            val loading = preparation.loading
            preparation.loading = null
            runCatching { loading?.close() }.onFailure { logger("关闭天天动听加载层失败", it) }
        }
    }

    private fun preparationFailureMessage(failure: Throwable): String {
        val preparation = failure as? TiantianMusicModuleSession.PrepareException ?: return "准备天天动听失败"
        val kind = preparation.cause?.javaClass?.simpleName?.takeIf { it.isNotBlank() } ?: "Error"
        return "天天动听准备失败（${preparation.stage} · $kind）"
    }

    private fun discardMusicSession(request: MenuRequest, session: TiantianMusicModuleSession) {
        request.musicSession.compareAndSet(session, null)
        runCatching { session.close() }.onFailure { logger("关闭天天动听会话失败", it) }
        cancelRequest(request)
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
                    val preparation = it as? TiantianMusicModuleSession.PrepareException
                    val message = if (preparation != null) {
                        val kind = preparation.cause?.javaClass?.simpleName?.takeIf { name -> name.isNotBlank() }
                            ?: "Error"
                        "天天动听准备失败（${preparation.stage} · $kind）"
                    } else "${label}失败"
                    request.activity.get()?.let { host -> finish(host, request, message) } ?: cancelRequest(request)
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

        fun isSupportedHost(): Boolean = runCatching {
            // ScriptSendButtonHook verifies the actual ChatFooter controls before dispatch.
            WeChatApis.version()?.packageName() == HOST_PACKAGE
        }.getOrDefault(false)
    }
}
