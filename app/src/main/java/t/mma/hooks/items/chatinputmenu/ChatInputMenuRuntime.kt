package t.mma.hooks.items.chatinputmenu

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.util.Locale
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

    private class MenuRequest(activity: Activity, val talker: String) {
        val activity = WeakReference(activity)
        val pendingVoice = AtomicReference<ConversationGroupSendPicker.PickedFile?>()
        val awaitingVoiceResult = AtomicBoolean(false)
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
        ) { _, footer -> onLongPress(footer) }
        subscriptions += ScriptSendButtonHook.registerLongPressHandler(
            "${ChatInputMenuSettings.ID}_plus",
            ScriptSendButtonHook.LongPressTarget.PLUS
        ) { _, footer -> onLongPress(footer) }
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
            request.pendingVoice.set(null)
            request.awaitingVoiceResult.set(false)
        }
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

    private fun cancelRequest(request: MenuRequest) {
        if (!activeRequest.compareAndSet(request, null)) return
        request.pendingVoice.set(null)
        request.awaitingVoiceResult.set(false)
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

    private fun onLongPress(footer: Any): Boolean {
        if (!enabled() || !isSupportedHost()) return false
        val activity = activityFromContext((footer as? View)?.context) ?: return false
        if (!isAlive(activity)) return false
        val talker = currentTalker()
        if (talker.isBlank()) return false
        if (Looper.myLooper() == Looper.getMainLooper()) return showMenu(activity, talker)
        return main.post {
            if (enabled() && isAlive(activity)) showMenu(activity, talker)
        }
    }

    private fun showMenu(activity: Activity, talker: String): Boolean {
        if (!enabled() || !isAlive(activity) || !isSupportedHost() || !isCurrentTalker(talker)) return false
        if (runCatching { activeDialog?.isShowing() == true }.getOrDefault(false)) return false
        activeRequest.get()?.let(::cancelRequest)
        val request = MenuRequest(activity, talker)
        activeRequest.set(request)
        val voiceReady = voiceAvailable()
        if (!isRequestActive(request)) {
            cancelRequest(request)
            return false
        }
        val choices = buildList {
            add("联系人名片" to "选择一位联系人并发送名片")
            if (voiceReady) add("语音文件" to "从系统文件选择器发送本地音频")
        }
        var created: VoiceForwardMiuixDialog.DialogHandle? = null
        return runCatching {
            val handle = VoiceForwardMiuixDialog.showListChoices(
                activity = activity,
                title = "输入栏快捷菜单",
                summary = "选择要发送的内容",
                choices = choices,
                onSelected = { index ->
                    if (!isRequestActive(request)) return@showListChoices
                    when (index) {
                        0 -> loadContacts(activity, talker, request)
                        1 -> if (voiceReady) pickVoiceFile(activity, talker, request)
                    }
                },
                onDismiss = {
                    if (activeDialog === created) {
                        activeDialog = null
                        dialogRequest = null
                    }
                }
            )
            created = handle
            activeDialog = handle
            dialogRequest = request
            true
        }.onFailure {
            cancelRequest(request)
            logger("显示输入栏长按菜单失败", it)
        }.getOrDefault(false)
    }

    private fun loadContacts(activity: Activity, talker: String, request: MenuRequest) {
        val accepted = submitWorker("读取联系人名片", request) {
            val result = runCatching {
                WeChatApis.contact().contacts()?.getPickerContacts().orEmpty()
                    .mapNotNull { contact ->
                        val id = contact.wxId.trim()
                        if (id.isEmpty()) return@mapNotNull null
                        VoiceForwardMiuixDialog.ContactItem(
                            id = id,
                            label = contact.displayName(),
                            group = false,
                            avatarUrl = contact.avatarUrl,
                            avatarBackupUrl = contact.avatarBackupUrl,
                            official = contact.isOfficialAccount(),
                            searchAliases = listOf(
                                contact.nickname,
                                contact.remarkName,
                                contact.customWxId
                            ).filter(String::isNotBlank)
                        )
                    }
                    .distinctBy { it.id }
                    .sortedBy { it.label.lowercase(Locale.ROOT) }
            }
            main.post {
                if (!isRequestActive(request)) return@post
                result.onSuccess { contacts ->
                    if (contacts.isEmpty()) {
                        toast(activity, "没有可发送的联系人名片")
                    } else {
                        showContacts(activity, talker, request, contacts)
                    }
                }.onFailure {
                    logger("读取联系人名片失败", it)
                    toast(activity, "读取联系人名片失败")
                }
            }
        }
        if (!accepted && isRequestActive(request)) toast(activity, "输入栏菜单正在处理其他任务")
    }

    private fun showContacts(
        activity: Activity,
        talker: String,
        request: MenuRequest,
        contacts: List<VoiceForwardMiuixDialog.ContactItem>
    ) {
        if (!isRequestActive(request)) return
        var created: VoiceForwardMiuixDialog.DialogHandle? = null
        runCatching {
            val handle = VoiceForwardMiuixDialog.showContacts(
                activity = activity,
                contacts = contacts,
                title = "选择联系人名片",
                confirmText = "发送",
                showGroupFilter = false,
                singleSelection = true,
                onConfirm = { selected ->
                    if (!isRequestActive(request)) return@showContacts
                    val contact = selected.singleOrNull() ?: return@showContacts
                    sendCard(activity, talker, contact.id, request)
                },
                onDismiss = {
                    if (activeDialog === created) {
                        activeDialog = null
                        dialogRequest = null
                    }
                }
            )
            created = handle
            activeDialog = handle
            dialogRequest = request
        }.onFailure {
            cancelRequest(request)
            logger("显示联系人名片选择器失败", it)
            toast(activity, "打开联系人名片选择器失败")
        }
    }

    private fun sendCard(activity: Activity, talker: String, wxId: String, request: MenuRequest) {
        if (!isRequestActive(request) || wxId.isBlank()) return
        val accepted = submitWorker("发送联系人名片", request) {
            val sent = runCatching {
                val sender = WeChatApis.message().sender()
                if (!isRequestActive(request)) return@submitWorker
                sender?.sendShareCard(talker, wxId) { isRequestCurrent(request) } == true
            }.onFailure {
                logger("发送联系人名片失败", it)
            }.getOrDefault(false)
            postToast(activity, if (sent) "名片已发送" else "名片发送失败", request)
        }
        if (!accepted && isRequestActive(request)) toast(activity, "输入栏菜单正在处理其他任务")
    }

    private fun pickVoiceFile(activity: Activity, talker: String, request: MenuRequest) {
        if (!isRequestActive(request)) return
        if (!voiceAvailable()) {
            toast(activity, "语音发送 API 未就绪")
            return
        }
        runCatching {
            request.awaitingVoiceResult.set(true)
            ConversationGroupSendPicker.launch(
                activity = activity,
                mimeType = "audio/*",
                chooserTitle = "选择语音文件",
                persistReadPermission = false
            ) { picked ->
                if (picked == null) {
                    request.awaitingVoiceResult.set(false)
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
            toast(activity, "打开语音文件选择器失败")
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
        val accepted = submitWorker("发送语音文件", request) {
            sendVoice(activity, request.talker, picked, request)
        }
        if (!accepted && isRequestActive(request)) {
            toast(activity, "输入栏菜单正在处理其他任务")
        }
    }

    private fun sendVoice(
        activity: Activity,
        talker: String,
        picked: ConversationGroupSendPicker.PickedFile,
        request: MenuRequest
    ) {
        var materialized: File? = null
        try {
            if (!isRequestActive(request)) return
            if (!voiceAvailable()) {
                postToast(activity, "语音发送 API 未就绪", request)
                return
            }
            materialized = materializeVoice(picked, request)
            val voices = WeChatApis.media()?.voices()
            if (!isRequestActive(request)) return
            val sent = voices?.send(talker, materialized.absolutePath) { isRequestCurrent(request) } == true
            postToast(activity, if (sent) "语音文件已发送" else "语音文件发送失败", request)
        } catch (error: Throwable) {
            if (isRequestActive(request)) {
                logger("发送语音文件失败", error)
                postToast(activity, "语音文件处理失败", request)
            }
        } finally {
            runCatching { materialized?.delete() }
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
        val extension = picked.displayName.substringAfterLast('.', "")
            .filter(Char::isLetterOrDigit)
            .take(8)
            .lowercase(Locale.ROOT)
            .ifBlank { "audio" }
        val target = File.createTempFile("hchat_voice_", ".$extension", root)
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
                if (!isRequestActive(request)) return@execute
                runCatching { task() }.onFailure { logger("$label 失败", it) }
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

    private fun postToast(activity: Activity, message: String, request: MenuRequest) {
        main.post {
            if (isRequestActive(request)) toast(activity, message)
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

    companion object {
        private const val HOST_PACKAGE = "com.tencent.mm"
        private const val HOST_VERSION_NAME = "8.0.80"
        private const val HOST_VERSION_CODE = 3220L
        private const val VOICE_CACHE_DIR = "hchat_chat_input_menu_voice"
        private const val VOICE_FILE_PREFIX = "hchat_voice_"
        private const val CACHE_MAX_AGE_MS = 24L * 60L * 60L * 1000L

        fun isSupportedHost(): Boolean = runCatching {
            WeChatApis.version()?.let { version ->
                version.packageName() == HOST_PACKAGE &&
                    version.versionName() == HOST_VERSION_NAME &&
                    version.versionCode() == HOST_VERSION_CODE
            } == true
        }.getOrDefault(false)
    }
}
