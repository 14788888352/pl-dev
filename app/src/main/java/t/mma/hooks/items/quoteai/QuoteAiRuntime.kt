package t.mma.hooks.items.quoteai

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.contact.WeChatAccountApi
import t.mma.hooks.api.model.WeChatMessage
import t.mma.hooks.api.model.WeChatQuoteMsg
import t.mma.utils.HLog
import java.io.File
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** A generated answer belongs to a review session; only its Send action uses WeChat. */
internal class QuoteAiRuntime(
    private val context: Context,
    // Instance-scoped test injection only until a real native answer adapter is verified.
    private val nativeBackend: QuoteAiNativeBackend = QuoteAiNativeBackend.Unavailable
) : AutoCloseable {
    /** An instance owns exactly one backend; switching never reuses its queued work. */
    val xiaoweiTakeover = QuoteAiSettings.isXiaoweiTakeover(context)
    private val startedAt = System.currentTimeMillis()
    private val worker = executor(2, 6, "Hchat-QuoteAi")
    private val failures = executor(1, 8, "Hchat-QuoteAi-Failure")
    private val main = Handler(Looper.getMainLooper())
    private val sessions = ConcurrentHashMap<String, Session>()
    private val accountLock = Any()
    private var observedAccount: String? = null
    private var accountGeneration = 0L
    @Volatile private var closed = false
    @Volatile private var modeRevoked = false
    private val lifecycle = WeChatApis.lifecycle()?.subscribe { event ->
        if (event.isDestroy()) sessions.values.filter { it.activity.get() === event.activity }.forEach(::cancel)
    }

    fun onMessage(message: WeChatMessage?) {
        if (closed || message == null || message.msgId <= 0 || message.talker.isBlank() ||
            !modeEnabled()) return
        val now = System.currentTimeMillis()
        if (!QuoteAiTrigger.isFresh(message.createTime, startedAt, now)) return
        val command = QuoteAiTrigger.match(message, QuoteAiSettings.keyword(context), QuoteAiSettings.imageKeyword(context)) ?: return
        val account = accountSnapshot()
        if (account.wxid.isBlank() || message.selfWxId.isNotBlank() && message.selfWxId != account.wxid) return
        if (!QuoteAiClaims.claim(account.wxid, message.talker, message.msgId, now)) return
        // Native takeover never reads, migrates or validates the suspended model connection.
        val config = if (xiaoweiTakeover) QuoteAiConfig() else QuoteAiSettings.load(context)
        val activity = WeChatApis.currentActivity()?.currentActivity()
        val task = Task(account.wxid, account.generation, message.talker, message, command, config)
        if (activity == null) { notifyFailure(task, "当前页面暂不可用，请回到聊天后重试"); return }
        main.post {
            if (closed || !usable(activity) || !accountMatches(task) || !modeEnabled()) return@post
            // A different chat must never become the visual owner of this task.
            if (WeChatApis.chatPage()?.currentTalker() != message.talker) {
                notifyFailure(task, "聊天已切换，请回到原会话重试")
                return@post
            }
            if (sessions.size >= 4) { notifyFailure(task, "任务面板已满，请先完成或取消现有任务"); return@post }
            val generate = command.generateImage
            val quote = message.getQuoteMsg() ?: return@post
            val initial = QuoteAiTaskSnapshot(id = UUID.randomUUID().toString(), description = command.question)
            val state = QuoteAiTaskState(if (xiaoweiTakeover && !nativeBackend.available) {
                if (WeChatApis.currentActivity()?.currentActivity() !== activity) return@post
                initial.copy(phase = QuoteAiTaskPhase.HANDOFF, progressText = "确认要复制的问题，再到小微粘贴提问。",
                    handoff = QuoteAiHandoff.from(quote.type, quote.content, generate))
            } else initial.copy(imageTask = generate || command.editImage && (quote.type and 0xffff) in setOf(3, 47),
                generationMode = generate))
            val session = Session(task, WeakReference(activity), state)
            sessions[state.snapshot().id] = session
            val panel = QuoteAiTaskPanel.show(activity, state.snapshot(), object : QuoteAiTaskPanel.Actions {
                override fun cancel() = cancel(session)
                override fun send(text: String, imageIndex: Int) = send(session, text, imageIndex)
                override fun generate(prompt: String) = generate(session, prompt)
                override fun handoffChat(): String? = handoffChat(session)
                override fun review(question: String, answer: String) {
                    if (handoffChat() == null) return
                    if (state.reviewHandoff(state.snapshot().revision, question, answer)) render(session)
                }
            })
            session.panel = panel
            if (panel == null) {
                cancel(session)
                notifyFailure(task, "任务面板打开失败，请重试")
                return@post
            }
            if (state.snapshot().handoff == null) request(session, initial = true)
        }
    }

    /** UI-thread gate shared by copy, returning from the host, manual review and final send. */
    private fun handoffChat(session: Session, phase: QuoteAiTaskPhase = QuoteAiTaskPhase.HANDOFF): String? {
        val snapshot = session.state.snapshot()
        if (!xiaoweiTakeover || snapshot.handoff == null || snapshot.phase != phase) return null
        if (!validOrCancel(session, snapshot.revision)) return null
        val owner = session.activity.get()
        if (owner == null || !usable(owner) || WeChatApis.currentActivity()?.currentActivity() !== owner ||
            WeChatApis.chatPage()?.currentTalker() != session.task.talker) {
            cancel(session)
            return null
        }
        return session.task.talker
    }

    private fun request(session: Session, initial: Boolean) {
        val revision = session.state.snapshot().revision
        if (!validOrCancel(session, revision)) return
        if (xiaoweiTakeover && !nativeBackend.available) {
            taskFailed(session, revision, QuoteAiNativeBackend.Unavailable.REASON)
            return
        }
        val client = if (xiaoweiTakeover) null else QuoteAiClient()
        synchronized(session) { session.client = client }
        submit(session, revision) {
            var nativeRequest: NativeRequest? = null
            try {
                if (!validOrCancel(session, revision)) return@submit
                val snapshot = session.state.snapshot()
                require(snapshot.description.isNotBlank()) { "请在关键词后填写问题或改图要求" }
                val taskDirectory = QuoteAiFiles.create(context)
                registerDirectory(session, revision, taskDirectory)
                // A new description edits the quoted source again, never the previous output.
                var image = if (!initial && !snapshot.generationMode) {
                    snapshot.originalImage?.also {
                        check(it.isFile && it.canRead() && it.length() > 0L) { "引用原图已失效，请重新引用图片" }
                    }
                } else null
                var quotedText = if (image != null) "[引用图片]" else ""
                if (initial && !snapshot.generationMode) {
                    val quote = session.task.source.getQuoteMsg() ?: error("引用消息解析失败")
                    val original = original(session.task, quote)
                    // The selected reference owns these paths; the command's appmsg cover does not.
                    val quotedImageContent = quote.imageMetadata
                    val imageSource = when {
                        original?.isImage() == true -> original
                        quote.type and 0xffff == 3 -> WeChatMessage.fromTransient(
                            session.task.talker, quote.sendTalker, quotedImageContent, session.task.source.createTime,
                            false, 3, quote.svrId, quote.msgSource, session.task.account, quote.imagePath
                        )
                        else -> null
                    }
                    if (session.emojiSource) {
                        // Only this new edit branch reads emoji assets; chat and image paths stay unchanged.
                        val emoji = original?.takeIf { it.isEmoji() } ?: WeChatMessage.fromTransient(
                            session.task.talker, quote.sendTalker, quotedEmojiContent(quote), session.task.source.createTime,
                            false, 47, quote.svrId, quote.msgSource, session.task.account, quote.imagePath
                        )
                        publishProgress(session, revision, "读取引用原表情")
                        image = QuoteAiEmojiSource.prepare(emoji, taskDirectory) { progress ->
                            publishProgress(session, revision, progress)
                        }
                    } else if (imageSource != null) {
                        publishProgress(session, revision, "准备引用原图")
                        image = QuoteAiImageSource.prepare(
                            imageSource,
                            taskDirectory,
                            onProgress = { progress -> publishProgress(session, revision, progress) },
                            quotedImageContent = quotedImageContent,
                            expectedAccount = session.task.account,
                            isActive = { validOrCancel(session, revision) }
                        )
                    }
                    quotedText = when {
                        image != null -> "[引用图片]"
                        original?.isText() == true -> original.bodyContent()
                        original?.isQuote() == true -> original.getQuoteMsg()?.title.orEmpty()
                        else -> quote.content.ifBlank { error("引用消息内容为空") }
                    }.take(60_000)
                }
                if (!validOrCancel(session, revision)) return@submit
                publishProgress(session, revision, if (xiaoweiTakeover) "连接小微" else "连接模型", image)
                val input = QuoteAiInput(snapshot.description, quotedText, image,
                    editImage = image != null && !snapshot.generationMode && (session.task.command.editImage || !initial),
                    generateImage = snapshot.generationMode, emojiSource = session.emojiSource)
                val progress: (String) -> Unit = { publishProgress(session, revision, it, image) }
                val result = if (xiaoweiTakeover) {
                    val request = NativeRequest(nativeBackend.createRequest())
                    nativeRequest = request
                    val accepted = synchronized(session) {
                        if (!valid(session, revision)) false
                        else { session.nativeRequest = request; true }
                    }
                    if (!accepted) {
                        request.cancel()
                        validOrCancel(session, revision)
                        return@submit
                    }
                    request.request.execute(input, taskDirectory, progress)
                } else {
                    checkNotNull(client).execute(session.task.config, input, taskDirectory, progress)
                }
                if (!validOrCancel(session, revision)) return@submit
                if (session.state.complete(revision, result)) render(session)
            } catch (error: Exception) {
                if (validOrCancel(session, revision)) taskFailed(session, revision, safeReason(error, session.task.config, xiaoweiTakeover))
            } finally {
                nativeRequest?.close()
                synchronized(session) {
                    if (session.client === client) session.client = null
                    if (session.nativeRequest === nativeRequest) session.nativeRequest = null
                }
            }
        }
    }

    private fun generate(session: Session, prompt: String) {
        if (!validOrCancel(session, session.state.snapshot().revision)) return
        val revision = synchronized(session) {
            val next = session.state.regenerate(prompt) ?: return
            retainCurrentAndSourceDirectoriesLocked(session)
            session.client?.cancel()
            session.nativeRequest?.cancel()
            session.nativeRequest?.close()
            session.future?.cancel(true)
            session.client = null
            session.nativeRequest = null
            next
        }
        render(session)
        if (session.state.accepts(revision)) request(session, initial = false)
    }

    private fun send(session: Session, text: String, imageIndex: Int) {
        val snapshot = session.state.snapshot()
        if (snapshot.handoff != null && handoffChat(session, QuoteAiTaskPhase.READY) == null) return
        val revision = snapshot.revision
        if (!valid(session, revision)) { cancel(session); return }
        if (!session.state.beginSend(text, imageIndex)) return
        val result = session.state.snapshot()
        render(session)
        submit(session, revision) {
            try {
                if (!validOrCancel(session, revision)) return@submit
                if (result.imageTask) {
                    val image = result.resultImages[imageIndex]
                    if (!image.isFile || WeChatApis.media()?.images()?.sendOriginal(session.task.talker, image.absolutePath) != true) {
                        taskFailed(session, revision, "图片发送失败")
                        return@submit
                    }
                } else {
                    for (part in textParts(text)) {
                        if (!validOrCancel(session, revision)) return@submit
                        if (WeChatApis.message().sender()?.sendText(session.task.talker, part) != true) {
                            taskFailed(session, revision, "文字结果发送失败，已发送内容请在聊天中查看")
                            return@submit
                        }
                    }
                }
                if (session.state.sent(revision)) {
                    render(session)
                    finish(session)
                }
            } catch (error: Exception) {
                if (validOrCancel(session, revision)) taskFailed(session, revision, safeReason(error, session.task.config, xiaoweiTakeover))
            }
        }
    }

    private fun submit(session: Session, revision: Long, action: () -> Unit) {
        val future = synchronized(session) {
            if (!valid(session, revision)) return
            session.activeWorkers[revision] = (session.activeWorkers[revision] ?: 0) + 1
            WorkFutureTask({ action() }) { workFinished(session, revision) }.also { session.future = it }
        }
        try { worker.purge(); worker.execute(future) }
        catch (_: RejectedExecutionException) {
            future.cancel(false)
            taskFailed(session, revision, "任务繁忙，请稍后重试")
        }
    }

    private fun publishProgress(session: Session, revision: Long, message: String, image: File? = session.state.snapshot().originalImage) {
        if (validOrCancel(session, revision) && session.state.progress(revision, message, image)) render(session)
    }

    private fun taskFailed(session: Session, revision: Long, reason: String) {
        if (!valid(session, revision) || !session.state.fail(revision, reason)) return
        HLog.e("$TAG 任务失败：${reason.take(120)}")
        render(session)
        notifyFailure(session.task, reason) {
            valid(session, revision) && session.state.snapshot().phase == QuoteAiTaskPhase.FAILED
        }
    }

    private fun render(session: Session) {
        main.post {
            if (session.ended || closed) return@post
            val snapshot = session.state.snapshot()
            if (!valid(session, snapshot.revision)) { cancel(session); return@post }
            val activity = session.activity.get()
            if (activity == null || !usable(activity)) { cancel(session); return@post }
            session.panel?.render(snapshot)
        }
    }

    private fun quotedEmojiContent(quote: WeChatQuoteMsg): String {
        // Selected-reference metadata is already isolated by WeChatMessage. Only an emoji node
        // may supplement a placeholder; an image cover's md5/path must never become a sticker.
        val emoji = Regex("<emoji\\b[^>]*>", RegexOption.IGNORE_CASE)
        return emoji.find(quote.imageMetadata)?.value.orEmpty()
    }

    private fun original(task: Task, quote: WeChatQuoteMsg): WeChatMessage? {
        if (quote.svrId <= 0) return null
        val original = WeChatApis.message().store()?.getMessageBySvrId(task.talker, quote.svrId) ?: return null
        return original.takeIf { it.talker == task.talker && it.msgSvrId == quote.svrId &&
            it.msgId != task.source.msgId && (it.selfWxId.isBlank() || it.selfWxId == task.account) }
    }

    private fun currentAccount(): String = WeChatApis.account()
        ?.getSelfProfileField(WeChatAccountApi.FIELD_WXID).orEmpty().trim()

    private fun modeEnabled(): Boolean {
        if (closed || modeRevoked) return false
        if (!QuoteAiSettings.isEnabled(context)) return false
        if (QuoteAiSettings.isXiaoweiTakeover(context) == xiaoweiTakeover) return true
        // Once observed, revocation is permanent even if a flag returns before a queued UI action.
        // Feature also closes/replaces owners synchronously on every preference transition (ABA).
        modeRevoked = true
        return false
    }

    private fun valid(session: Session, revision: Long): Boolean = !closed && !session.ended &&
        session.state.accepts(revision) && modeEnabled() && accountMatches(session.task)

    private fun validOrCancel(session: Session, revision: Long): Boolean {
        if (valid(session, revision)) return true
        // Revoke synchronously: a switch back before Handler dispatch must not revive the task.
        // An obsolete revision must never cancel the replacement request.
        synchronized(session) {
            if (!session.ended && session.state.snapshot().revision == revision) cancel(session)
        }
        return false
    }

    private fun notifyFailure(task: Task, reason: String, stillValid: () -> Boolean = { true }) {
        // Native status, busy, admission and send errors belong only to the HC review panel.
        if (xiaoweiTakeover) return
        try {
            failures.execute {
                if (stillValid() && !closed && modeEnabled() && accountMatches(task) &&
                    WeChatApis.message().sender()?.sendText(task.talker, "AI失败：${reason.take(90)}") != true) {
                    HLog.e("$TAG 失败提示发送失败")
                }
            }
        } catch (_: RejectedExecutionException) { HLog.e("$TAG 失败提示队列已满") }
    }

    private fun cancel(session: Session) {
        session.state.cancel()
        synchronized(session) {
            session.client?.cancel()
            session.nativeRequest?.cancel()
            session.nativeRequest?.close()
            session.nativeRequest = null
            session.future?.cancel(true)
        }
        finish(session)
    }

    private fun finish(session: Session) {
        synchronized(session) {
            if (session.ended) return
            session.ended = true
            session.directories.values.forEach { it.retained = false }
            releaseObsoleteDirectoriesLocked(session)
        }
        sessions.remove(session.state.snapshot().id, session)
        main.post {
            session.panel?.render(session.state.snapshot())
            session.panel?.close()
            session.panel = null
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        lifecycle?.unsubscribe()
        sessions.values.toList().forEach(::cancel)
        worker.shutdownNow()
        failures.shutdownNow()
    }

    private data class Task(val account: String, val accountGeneration: Long, val talker: String,
        val source: WeChatMessage, val command: QuoteAiTrigger.Command, val config: QuoteAiConfig)

    private data class AccountSnapshot(val wxid: String, val generation: Long)

    private fun accountSnapshot(): AccountSnapshot = synchronized(accountLock) {
        val current = currentAccount()
        val previous = observedAccount
        if (previous != null && current != previous) accountGeneration++
        observedAccount = current
        AccountSnapshot(current, accountGeneration)
    }

    private fun accountMatches(task: Task): Boolean {
        val current = accountSnapshot()
        return current.wxid == task.account && current.generation == task.accountGeneration
    }

    private fun registerDirectory(session: Session, revision: Long, directory: File) {
        synchronized(session) {
            val snapshot = session.state.snapshot()
            val sourceDirectory = snapshot.originalImage?.parentFile?.absolutePath
            val lease = DirectoryLease(revision, directory,
                retained = !session.ended && (snapshot.revision == revision || directory.absolutePath == sourceDirectory))
            check(session.directories.put(revision, lease) == null) { "任务目录 revision 重复" }
            releaseObsoleteDirectoriesLocked(session)
        }
    }

    /** Preserve only the live revision and the immutable original-image directory. */
    private fun retainCurrentAndSourceDirectoriesLocked(session: Session) {
        val snapshot = session.state.snapshot()
        val sourceDirectory = snapshot.originalImage?.parentFile?.absolutePath
        session.directories.values.forEach { lease ->
            lease.retained = !session.ended &&
                (lease.revision == snapshot.revision || lease.directory.absolutePath == sourceDirectory)
        }
        releaseObsoleteDirectoriesLocked(session)
    }

    /** Release a retired directory only after every worker for its revision has exited. */
    private fun releaseObsoleteDirectoriesLocked(session: Session) {
        val iterator = session.directories.values.iterator()
        while (iterator.hasNext()) {
            val lease = iterator.next()
            if (!lease.retained && (session.activeWorkers[lease.revision] ?: 0) == 0) {
                iterator.remove()
                QuoteAiFiles.release(lease.directory)
            }
        }
    }

    private fun workFinished(session: Session, revision: Long) {
        synchronized(session) {
            val remaining = (session.activeWorkers[revision] ?: return) - 1
            if (remaining == 0) session.activeWorkers.remove(revision)
            else session.activeWorkers[revision] = remaining
            releaseObsoleteDirectoriesLocked(session)
        }
    }

    private class DirectoryLease(val revision: Long, val directory: File, var retained: Boolean)

    private class Session(val task: Task, val activity: WeakReference<Activity>, val state: QuoteAiTaskState) {
        val emojiSource = task.command.editImage && task.source.getQuoteMsg()?.type?.and(0xffff) == 47
        @Volatile var ended = false
        @Volatile var panel: QuoteAiTaskPanel? = null
        var client: QuoteAiClient? = null
        var nativeRequest: NativeRequest? = null
        var future: Future<*>? = null
        val directories = LinkedHashMap<Long, DirectoryLease>()
        val activeWorkers = HashMap<Long, Int>()
    }

    /** Runtime calls each native lifecycle operation once, including cancel/create races. */
    private class NativeRequest(val request: QuoteAiNativeBackend.Request) : AutoCloseable {
        private val cancelled = AtomicBoolean()
        private val released = AtomicBoolean()
        fun cancel() {
            if (cancelled.compareAndSet(false, true)) try { request.cancel() }
            catch (error: Exception) { HLog.e("$TAG 小微请求取消失败", error) }
        }
        override fun close() {
            if (released.compareAndSet(false, true)) try { request.close() }
            catch (error: Exception) { HLog.e("$TAG 小微请求释放失败", error) }
        }
    }

    /** Future.cancel may complete before an interrupted task body actually exits. */
    private class WorkFutureTask(action: () -> Unit, private val onFinished: () -> Unit) :
        FutureTask<Unit>({ action() }) {
        private val lock = Any()
        private var started = false
        private var notified = false

        override fun run() {
            val shouldRun = synchronized(lock) {
                if (started) false else { started = true; true }
            }
            if (!shouldRun) return
            try { super.run() } finally { notifyFinished() }
        }

        override fun done() {
            val finishBeforeStart = synchronized(lock) { isCancelled && !started }
            if (finishBeforeStart) notifyFinished()
        }

        private fun notifyFinished() {
            val notify = synchronized(lock) {
                if (notified) false else { notified = true; true }
            }
            if (notify) onFinished()
        }
    }

    companion object {
        private const val TAG = "[Hchat:QuoteAi]"
        private fun usable(activity: Activity): Boolean = !activity.isFinishing && !activity.isDestroyed &&
            activity.window?.decorView?.let { it.isAttachedToWindow && it.windowToken != null } == true

        private fun executor(threads: Int, capacity: Int, name: String) = ThreadPoolExecutor(
            threads, threads, 20, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(capacity),
            { task -> Thread(task, name).apply { isDaemon = true } }, ThreadPoolExecutor.AbortPolicy()
        ).apply { allowCoreThreadTimeOut(true) }

        internal fun textParts(text: String): List<String> {
            val parts = ArrayList<String>()
            var start = 0
            while (start < text.length) {
                var end = (start + 3000).coerceAtMost(text.length)
                if (end < text.length && Character.isHighSurrogate(text[end - 1])) end--
                parts += text.substring(start, end)
                start = end
            }
            return parts
        }

        private fun safeReason(error: Exception, config: QuoteAiConfig, native: Boolean = false): String {
            if (!native && error is QuoteAiException) return QuoteAiClient.failureReason(error, config)
            if (error is java.io.InterruptedIOException) return "请求超时或已中断"
            var reason = error.message.orEmpty()
            for (key in listOf(config.apiKey, config.imageApiKey)) if (key.isNotBlank()) reason = reason.replace(key, "[密钥]")
            if (reason.contains("http", true) || reason.contains('<') || reason.length > 160) return "接口请求失败，请检查站点、协议和模型"
            return reason.replace(Regex("[\\r\\n\\t]+"), " ").trim().ifBlank { "任务执行失败" }.take(90)
        }
    }
}

/** Synchronous cache APIs belong on a worker; release itself performs no file I/O. */
internal object QuoteAiFiles {
    data class CacheInfo(
        val totalBytes: Long = 0, val reclaimableBytes: Long = 0, val protectedBytes: Long = 0,
        val activeDirectories: Int = 0, val retainedDirectories: Int = 0,
        val failedFiles: Int = 0, val skippedFiles: Int = 0
    )
    data class CacheClearResult(
        val deletedBytes: Long = 0, val remainingBytes: Long = 0, val protectedBytes: Long = 0,
        val deletedFiles: Int = 0, val failedFiles: Int = 0, val skippedFiles: Int = 0
    )
    private val cache = QuoteAiCache()
    fun create(context: Context): File = cache.create(context.cacheDir)
    fun release(directory: File) = cache.release(directory)
    fun cacheInfo(context: Context): CacheInfo = cache.cacheInfo(context.cacheDir)
    fun clearCache(context: Context): CacheClearResult = cache.clearCache(context.cacheDir)
}
