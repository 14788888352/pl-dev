package t.mma.hooks.items.quoteai

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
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
import java.util.concurrent.atomic.AtomicLong

/** A generated answer belongs to a review session; only its Send action uses WeChat. */
internal class QuoteAiRuntime(
    private val context: Context,
    private val nativeBackend: QuoteAiNativeBackend = QuoteAiXiaoweiBackend(context)
) : AutoCloseable {
    private val startedAt = System.currentTimeMillis()
    private val worker = executor(2, 6, "Hchat-QuoteAi")
    private val failures = executor(1, 8, "Hchat-QuoteAi-Failure")
    private val main = Handler(Looper.getMainLooper())
    private val sessions = ConcurrentHashMap<String, Session>()
    private val accountLock = Any()
    private var observedAccount: String? = null
    private var accountGeneration = 0L
    private val menuEpoch = AtomicLong()
    private val routingEpoch = AtomicLong()
    private var draft: Draft? = null // UI thread only; a draft has no client, worker or cache directory.
    @Volatile private var closed = false
    private val allow8080OutgoingStoredPath = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        info.versionName == "8.0.80" && code == 3220L
    }.getOrDefault(false)
    private val lifecycle = WeChatApis.lifecycle()?.subscribe { event ->
        if (event.isDestroy()) {
            sessions.values.filter { it.activity.get() === event.activity }.forEach(::cancel)
            main.post { if (draft?.activity?.get() === event.activity) dismissDraft() }
        }
    }

    fun onMessage(message: WeChatMessage?) {
        if (closed || message == null || message.msgId <= 0 || message.talker.isBlank() ||
            !QuoteAiSettings.isEnabled(context)) return
        val now = System.currentTimeMillis()
        if (!QuoteAiTrigger.isFresh(message.createTime, startedAt, now)) return
        val epoch = routingEpoch.get()
        val native = nativeMode()
        val command = if (native) QuoteAiTrigger.nativeCommand(message, QuoteAiSettings.xiaoweiKeyword(context))
            else QuoteAiTrigger.match(message, QuoteAiSettings.keyword(context), QuoteAiSettings.imageKeyword(context))
        if (command == null) return
        val account = accountSnapshot()
        if (account.wxid.isBlank() || message.selfWxId.isNotBlank() && message.selfWxId != account.wxid) return
        if (!QuoteAiClaims.claim(account.wxid, message.talker, message.msgId, now)) return
        val config = if (native) QuoteAiConfig() else QuoteAiSettings.load(context)
        val activity = WeChatApis.currentActivity()?.currentActivity()
        val task = Task(account.wxid, account.generation, message.talker, message, command, config,
            native = native, routingEpoch = epoch)
        if (activity == null) { notifyFailure(task, "当前页面暂不可用，请回到聊天后重试"); return }
        main.post {
            if (closed || !usable(activity) || !accountMatches(task) || !routeMatches(task) || !QuoteAiSettings.isEnabled(context)) return@post
            // A different chat must never become the visual owner of this task.
            if (WeChatApis.chatPage()?.currentTalker() != message.talker) {
                notifyFailure(task, "聊天已切换，请回到原会话重试")
                return@post
            }
            start(activity, task)
        }
    }

    /** The menu passes the verified row, not a synthetic outgoing quote or a keyword. */
    fun onLongPress(activity: Activity, message: WeChatMessage) {
        val epoch = menuEpoch.get()
        if (closed || message.msgId <= 0 || message.talker.isBlank() || message.selfWxId.isBlank()) return
        main.post {
            if (!canAsk(activity, message, epoch)) return@post
            val image = message.isImage()
            val emoji = message.isEmoji()
            val label = when {
                image -> "[图片]"
                emoji -> "[表情]"
                message.isText() -> message.bodyContent()
                message.isApp() && message.isQuote() -> message.quoteTitle().orEmpty()
                else -> return@post
            }.trim().take(80)
            if (label.isBlank()) return@post
            val account = accountSnapshot()
            if (message.selfWxId != account.wxid) return@post
            dismissDraft()
            val pending = Draft(WeakReference(activity), epoch)
            draft = pending
            pending.handle = QuoteAiTaskPanel.prompt(activity, label, image, emoji) submit@ { text, mode ->
                if (draft !== pending) return@submit
                draft = null
                val owner = pending.activity.get() ?: return@submit
                if (!canAsk(owner, message, epoch) || accountSnapshot() != account) return@submit
                val question = text.trim()
                val edit = mode == QuoteAiTaskPanel.Mode.EDIT
                if (question.isEmpty() || edit && !image && !emoji) return@submit
                val command = QuoteAiTrigger.Command(question, edit, mode == QuoteAiTaskPanel.Mode.GENERATE)
                start(owner, Task(account.wxid, account.generation, message.talker, message, command,
                    QuoteAiSettings.load(context), epoch))
            }
            if (pending.handle == null && draft === pending) {
                draft = null
                Toast.makeText(activity, "提问面板打开失败，请重试", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun canAsk(activity: Activity, source: WeChatMessage, epoch: Long): Boolean =
        !closed && epoch == menuEpoch.get() && QuoteAiSettings.isEnabled(context) && QuoteAiSettings.longPressEnabled(context) &&
            usable(activity) && WeChatApis.currentActivity()?.currentActivity() === activity &&
            WeChatApis.chatPage()?.currentTalker() == source.talker

    private fun dismissDraft() {
        val pending = draft ?: return
        draft = null
        pending.handle?.close()
    }

    fun cancelLongPress() {
        val epoch = menuEpoch.incrementAndGet()
        main.post { if ((draft?.epoch ?: epoch) < epoch) dismissDraft() }
        sessions.values.filter { (it.task.menuEpoch ?: epoch) < epoch }.forEach(::cancel)
    }

    /** A routing toggle invalidates automatic tasks even across a quick A → B → A. */
    fun onRoutingChanged() {
        if (!allow8080OutgoingStoredPath) return
        val epoch = routingEpoch.incrementAndGet()
        sessions.values.filter { !it.task.manual && it.task.routingEpoch < epoch }.forEach(::cancel)
    }

    private fun nativeMode(): Boolean = allow8080OutgoingStoredPath && QuoteAiSettings.isXiaoweiTakeover(context)

    private fun routeMatches(task: Task): Boolean = task.manual ||
        task.routingEpoch == routingEpoch.get() && task.native == nativeMode()

    private fun start(activity: Activity, task: Task) {
        fun failed(reason: String) {
            if (task.manual || task.native) Toast.makeText(activity, reason, Toast.LENGTH_SHORT).show()
            else notifyFailure(task, reason)
        }
        if (sessions.size >= 4) return failed("任务面板已满，请先完成或取消现有任务")
        val command = task.command
        val state = QuoteAiTaskState(QuoteAiTaskSnapshot(
            id = UUID.randomUUID().toString(), description = command.question,
            // Native owns its response modality; an attached photo can produce text.
            imageTask = !task.native && (command.generateImage || command.editImage && task.sourceType in setOf(3, 47)),
            generationMode = command.generateImage, nativeTextReview = task.native
        ))
        val session = Session(task, WeakReference(activity), state)
        sessions[state.snapshot().id] = session
        session.panel = QuoteAiTaskPanel.show(activity, state.snapshot(), object : QuoteAiTaskPanel.Actions {
            override fun cancel() { cancel(session) }
            override fun send(text: String, imageIndex: Int) { send(session, text, imageIndex) }
            override fun generate(prompt: String) { generate(session, prompt) }
            override fun adoptCurrentText(revision: Long, text: String) { adoptCurrentText(session, revision, text) }
            override fun presentationChanged(visible: Boolean) { presentationChanged(session, visible) }
        })
        if (session.panel == null) {
            cancel(session)
            return failed("任务面板打开失败，请重试")
        }
        request(session, initial = true)
    }

    private fun request(session: Session, initial: Boolean) {
        val revision = session.state.snapshot().revision
        if (!validOrCancel(session, revision)) return
        val client = if (session.task.native) null else QuoteAiClient()
        synchronized(session) { session.client = client }
        submit(session, revision) {
            var nativeRequest: NativeRequestHandle? = null
            try {
                if (!validOrCancel(session, revision)) return@submit
                val snapshot = session.state.snapshot()
                require(snapshot.description.isNotBlank()) { "请在关键词后填写问题或改图要求" }
                // Never prepare images, call an external model or mistake UI launch for
                // an answer when no verified native result adapter has been installed.
                if (session.task.native) {
                    check(nativeBackend.available) { QuoteAiNativeBackend.Unavailable.REASON }
                    val created = NativeRequestHandle(nativeBackend.createRequest())
                    nativeRequest = created
                    synchronized(session) {
                        if (!validOrCancel(session, revision)) { cancelNativeRequest(created); return@submit }
                        session.nativeRequest = created
                        created.presentation(session.presentationVisible)
                    }
                }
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
                    val quote = session.task.quote
                    val original = if (quote == null) session.task.source else original(session.task, quote) {
                        validOrCancel(session, revision)
                    }
                    // The selected reference owns these paths; the command's appmsg cover does not.
                    val quotedImageContent = quote?.imageMetadata.orEmpty()
                    val imageSource = when {
                        original?.isImage() == true -> original
                        quote != null && quote.type and 0xffff == 3 -> WeChatMessage.fromTransient(
                            session.task.talker, quote.sendTalker, quotedImageContent, session.task.source.createTime,
                            quote.sendTalker == session.task.account, 3, quote.svrId, quote.msgSource,
                            session.task.account, quote.imagePath
                        )
                        else -> null
                    }
                    if (session.emojiSource) {
                        // A stored identity owns both recognition and editing. Only an absent identity may
                        // be supplied by the selected reference; never forward its paths or a cover URL.
                        val stored = original?.takeIf { it.isEmoji() }
                        val emoji = if (quote == null || stored != null && QuoteAiEmojiSource.identity(stored).isNotBlank()) {
                            checkNotNull(stored) { "引用表情已失效" }
                        } else {
                            val md5 = WeChatMessage.currentEmojiMd5(quote.imageMetadata)
                            val content = md5?.let { "<emoji md5=\"$it\"/>" }.orEmpty()
                            WeChatMessage.fromTransient(session.task.talker, quote.sendTalker, content,
                                session.task.source.createTime, quote.sendTalker == session.task.account,
                                47, quote.svrId, "", session.task.account)
                        }
                        publishProgress(session, revision, "读取引用原表情")
                        image = QuoteAiEmojiSource.prepare(
                            emoji,
                            taskDirectory,
                            onProgress = { progress -> publishProgress(session, revision, progress) },
                            isActive = { validOrCancel(session, revision) }
                        )
                    } else if (imageSource != null) {
                        publishProgress(session, revision, "准备引用原图")
                        image = try {
                            QuoteAiImageSource.prepare(
                                imageSource,
                                taskDirectory,
                                onProgress = { progress -> publishProgress(session, revision, progress) },
                                quotedImageContent = quotedImageContent,
                                expectedAccount = session.task.account,
                                allow8080OutgoingStoredPath = allow8080OutgoingStoredPath,
                                isActive = { validOrCancel(session, revision) }
                            )
                        } catch (error: java.net.SocketTimeoutException) {
                            if (!allow8080OutgoingStoredPath) throw error
                            // Keep media preparation distinct from the later model request.
                            // Do not forward host/database errors, URLs or image credentials.
                            throw java.io.IOException("读取引用原图超时，请重试")
                        }
                    }
                    quotedText = when {
                        image != null -> "[引用图片]"
                        original?.isText() == true -> original.bodyContent()
                        original?.isQuote() == true -> original.quoteTitle().orEmpty()
                        else -> quote?.content.orEmpty().ifBlank { error("引用消息内容为空") }
                    }.take(60_000)
                }
                if (!validOrCancel(session, revision)) return@submit
                publishProgress(session, revision, if (session.task.native) "连接微信小微" else "连接模型", image)
                val input = QuoteAiInput(snapshot.description, quotedText, image,
                    editImage = image != null && !snapshot.generationMode && (session.task.command.editImage || !initial),
                    generateImage = snapshot.generationMode, emojiSource = session.emojiSource)
                val progress: (String) -> Unit = { publishProgress(session, revision, it, image) }
                val result = if (session.task.native) {
                    val active = checkNotNull(nativeRequest)
                    active.request.executeWithUpdates(input, taskDirectory, progress) { text, ended ->
                        publishNativeText(session, revision, active, text, ended)
                    }
                }
                    else checkNotNull(client).execute(session.task.config, input, taskDirectory, progress)
                if (!validOrCancel(session, revision)) return@submit
                if (session.state.complete(revision, result)) render(session)
            } catch (error: Exception) {
                if (validOrCancel(session, revision)) taskFailed(session, revision,
                    if (session.task.native) nativeReason(error) else safeReason(error, session.task.config))
            } finally {
                synchronized(session) {
                    if (session.client === client) session.client = null
                    if (session.nativeRequest === nativeRequest) session.nativeRequest = null
                }
                nativeRequest?.finish(abort = false)
            }
        }
    }

    private fun generate(session: Session, prompt: String) {
        if (!validOrCancel(session, session.state.snapshot().revision)) return
        val revision = synchronized(session) {
            val next = session.state.regenerate(prompt) ?: return
            retainCurrentAndSourceDirectoriesLocked(session)
            session.client?.cancel()
            cancelNativeRequest(session.nativeRequest)
            session.nativeRequest = null
            session.future?.cancel(true)
            session.client = null
            next
        }
        render(session)
        if (session.state.accepts(revision)) request(session, initial = false)
    }

    /** Freeze only the text the user actually saw; stopping the wait does not assert host final. */
    private fun adoptCurrentText(session: Session, revision: Long, text: String) {
        if (!session.task.native || !validOrCancel(session, revision)) return
        val retired = synchronized(session) {
            if (!valid(session, revision) || session.nativeRequest == null ||
                !session.state.adoptCurrentText(revision, text)) {
                render(session)
                return
            }
            val request = session.nativeRequest
            val future = session.future
            session.nativeRequest = null
            session.future = null
            retainCurrentAndSourceDirectoriesLocked(session)
            request to future
        }
        // Cancel only the captured old work. Its finally still owns native cleanup and
        // its real worker exit still owns cache release; neither lease is released here.
        cancelNativeRequest(retired.first)
        retired.second?.cancel(true)
        render(session)
    }

    private fun send(session: Session, text: String, imageIndex: Int) {
        val revision = session.state.snapshot().revision
        if (!valid(session, revision)) { cancel(session); return }
        if (!session.state.beginSend(text, imageIndex)) return
        val result = session.state.snapshot()
        render(session)
        submit(session, revision) {
            try {
                if (!validOrCancel(session, revision)) return@submit
                if (result.imageTask) {
                    val image = result.resultImages[imageIndex]
                    val imageDirectory = checkNotNull(image.parentFile) { "图片发送缓存已失效" }
                    check(image.isFile && synchronized(session) {
                        session.directories.values.any { it.directory == imageDirectory }
                    }) { "图片发送缓存已失效" }
                    // Persist while still on the send worker, before host admission.
                    // A process exit immediately after acceptance must not lose its lease.
                    try {
                        QuoteAiFiles.prepareSend(imageDirectory)
                    } catch (error: Exception) {
                        // No host call happened: do not turn a failed preparation into
                        // a new 24-hour lease. Failed rollback stays conservatively protected.
                        try { QuoteAiFiles.discardSendPreparation(imageDirectory) }
                        catch (cleanup: Exception) { HLog.e("$TAG 发送保护准备回滚失败", cleanup) }
                        throw error
                    }
                    if (!validOrCancel(session, revision)) {
                        QuoteAiFiles.discardSendPreparation(imageDirectory)
                        return@submit
                    }
                    val accepted = try {
                        WeChatApis.media()?.images()?.sendOriginal(session.task.talker, image.absolutePath) == true
                    } catch (error: Exception) {
                        // A throwing host call has unknown admission: preserve the durable
                        // lease rather than deleting a potentially accepted asynchronous send.
                        synchronized(session) {
                            session.directories.values.firstOrNull { it.directory == imageDirectory }?.retainForSend = true
                        }
                        throw error
                    }
                    if (!accepted) {
                        QuoteAiFiles.discardSendPreparation(imageDirectory)
                        taskFailed(session, revision, "图片发送失败")
                        return@submit
                    }
                    synchronized(session) {
                        // sendOriginal admits an asynchronous host send. Even cancellation
                        // after acceptance must keep this exact output directory available.
                        session.directories.values.firstOrNull { it.directory == image.parentFile }
                            ?.retainForSend = true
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
                if (validOrCancel(session, revision)) taskFailed(session, revision, safeReason(error, session.task.config))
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

    private fun publishNativeText(session: Session, revision: Long, request: NativeRequestHandle, text: String, ended: Boolean) {
        if (!validOrCancel(session, revision)) return
        synchronized(session) {
            if (session.nativeRequest !== request || !valid(session, revision)) return
            if (session.state.textSnapshot(revision, text, ended)) render(session)
        }
    }

    /** The panel reports actual draw/focus/lifecycle visibility, never launch intent. */
    private fun presentationChanged(session: Session, visible: Boolean) {
        if (!session.task.native) return
        synchronized(session) {
            val revision = session.state.snapshot().revision
            val activity = session.activity.get()
            session.presentationVisible = visible && activity != null && usable(activity) && valid(session, revision)
            session.nativeRequest?.presentation(session.presentationVisible)
        }
    }

    private fun taskFailed(session: Session, revision: Long, reason: String) {
        synchronized(session) {
            // Failure, cancellation and retention form one transaction: a late
            // failure must never re-pin directories already retired by finish().
            if (!valid(session, revision) || !session.state.fail(revision, reason)) return
            // Partial files with no live preview/retry reference are idle once the
            // worker exits; a failed panel alone must not pin every old task directory.
            val snapshot = session.state.snapshot()
            val previewDirectories = (snapshot.resultImages + listOfNotNull(snapshot.originalImage))
                .mapNotNull { it.parentFile?.absolutePath }.toSet()
            session.directories.values.forEach { it.retained = it.directory.absolutePath in previewDirectories }
            releaseObsoleteDirectoriesLocked(session)
        }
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

    private fun original(task: Task, quote: WeChatQuoteMsg, isActive: () -> Boolean): WeChatMessage? {
        fun checkActive() {
            if (Thread.currentThread().isInterrupted || !isActive()) {
                throw java.io.InterruptedIOException("引用原图身份解析已取消")
            }
        }
        checkActive()
        val store = WeChatApis.message().store() ?: return null
        // Self-sent quotes can arrive before WeChat assigns a server ID.
        // refermsg/strid is the local message ID in that path, so resolve it first.
        val localId = quote.strId.trim().toLongOrNull()?.takeIf { it > 0L }
        if (localId != null) {
            val local = store.getMessageById(localId)
            checkActive()
            if (local != null && local.msgId == localId && local.talker == task.talker &&
                (quote.svrId <= 0L || local.msgSvrId <= 0L || local.msgSvrId == quote.svrId) &&
                local.msgId != task.source.msgId && (local.selfWxId.isBlank() || local.selfWxId == task.account)) {
                return local
            }
        }
        if (quote.svrId > 0L) {
            checkActive()
            val original = store.getMessageBySvrId(task.talker, quote.svrId)
            checkActive()
            return original?.takeIf { it.talker == task.talker && it.msgSvrId == quote.svrId &&
                it.msgId != task.source.msgId && (it.selfWxId.isBlank() || it.selfWxId == task.account) }
        }
        return QuoteAiOriginalResolver.resolveMissingOutgoingImage(
            enabled = allow8080OutgoingStoredPath,
            account = task.account,
            talker = task.talker,
            commandMsgId = task.source.msgId,
            commandCreateTime = task.source.createTime,
            quote = if (allow8080OutgoingStoredPath) quote.copy(
                createTime = task.source.selectedQuoteCreateTime(),
                imageMetadata = task.source.selectedQuoteImageMetadata()
            ) else quote,
            query = { talker, start, end, limit -> store.getMessagesBetween(talker, start, end, limit) },
            isActive = isActive
        )
    }

    private fun currentAccount(): String = WeChatApis.account()
        ?.getSelfProfileField(WeChatAccountApi.FIELD_WXID).orEmpty().trim()

    private fun valid(session: Session, revision: Long): Boolean = !closed && !session.ended &&
        session.state.accepts(revision) && QuoteAiSettings.isEnabled(context) &&
        routeMatches(session.task) &&
        (!session.task.manual || session.task.menuEpoch == menuEpoch.get() && QuoteAiSettings.longPressEnabled(context) &&
            WeChatApis.chatPage()?.currentTalker() == session.task.talker) && accountMatches(session.task)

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
        if (task.manual || task.native) return // Native admission/status errors stay in the local panel.
        try {
            failures.execute {
                if (stillValid() && !closed && QuoteAiSettings.isEnabled(context) && accountMatches(task) && routeMatches(task) &&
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
            cancelNativeRequest(session.nativeRequest)
            session.nativeRequest = null
            session.future?.cancel(true)
        }
        finish(session)
    }

    private fun cancelNativeRequest(request: NativeRequestHandle?) { request?.finish(abort = true) }

    private fun finish(session: Session) {
        synchronized(session) {
            if (session.ended) return
            session.ended = true
            session.presentationVisible = false
            session.nativeRequest?.presentation(false)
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
        main.post { dismissDraft() }
        sessions.values.toList().forEach(::cancel)
        worker.shutdownNow()
        failures.shutdownNow()
    }

    private class Draft(val activity: WeakReference<Activity>, val epoch: Long, var handle: AutoCloseable? = null)

    private class Task(val account: String, val accountGeneration: Long, val talker: String,
        val source: WeChatMessage, val command: QuoteAiTrigger.Command, val config: QuoteAiConfig, val menuEpoch: Long? = null,
        val native: Boolean = false, val routingEpoch: Long = 0L) {
        val manual = menuEpoch != null
        val quote = if (manual) null else requireNotNull(source.getQuoteMsg())
        private val declaredSourceType = (quote?.type ?: source.type) and 0xffff
        val sourceType = if (declaredSourceType == 47 || (source.type and 0xffff) == 47 ||
            WeChatMessage.currentEmojiMd5(quote?.imageMetadata) != null) 47 else declaredSourceType
    }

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
        val sourceDirectory = session.state.snapshot().originalImage?.parentFile
        val iterator = session.directories.values.iterator()
        while (iterator.hasNext()) {
            val lease = iterator.next()
            // A replacement revision reads the original held by an older revision.
            // Cancelling the review must wait for every such worker to actually exit.
            val sourceInUse = lease.directory == sourceDirectory && session.activeWorkers.isNotEmpty()
            if (!lease.retained && !sourceInUse && (session.activeWorkers[lease.revision] ?: 0) == 0) {
                iterator.remove()
                QuoteAiFiles.release(lease.directory, retainForSend = lease.retainForSend)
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

    private class DirectoryLease(val revision: Long, val directory: File, var retained: Boolean,
        var retainForSend: Boolean = false)

    /** Cancel and worker finally can race; each request still receives one terminal close. */
    private class NativeRequestHandle(val request: QuoteAiNativeBackend.Request) {
        private var released = false
        private var visible: Boolean? = null

        @Synchronized fun presentation(value: Boolean) {
            if (released || visible == value) return
            visible = value
            runCatching { request.presentation(value) }.onFailure { HLog.e("$TAG 小微页面状态回执失败", it) }
        }

        @Synchronized fun finish(abort: Boolean) {
            if (released) return
            presentation(false)
            released = true
            if (abort) runCatching { request.cancel() }.onFailure { HLog.e("$TAG 小微请求取消失败", it) }
            runCatching { request.close() }.onFailure { HLog.e("$TAG 小微请求释放失败", it) }
        }
    }

    private class Session(val task: Task, val activity: WeakReference<Activity>, val state: QuoteAiTaskState) {
        val emojiSource = !task.command.generateImage && task.sourceType == 47
        @Volatile var ended = false
        @Volatile var panel: QuoteAiTaskPanel? = null
        var client: QuoteAiClient? = null
        var nativeRequest: NativeRequestHandle? = null
        var presentationVisible = false
        var future: Future<*>? = null
        val directories = LinkedHashMap<Long, DirectoryLease>()
        val activeWorkers = HashMap<Long, Int>()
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

        private fun safeReason(error: Exception, config: QuoteAiConfig): String {
            if (error is QuoteAiException) return QuoteAiClient.failureReason(error, config)
            if (error is java.io.InterruptedIOException) return "请求超时或已中断"
            var reason = error.message.orEmpty()
            for (key in listOf(config.apiKey, config.imageApiKey)) if (key.isNotBlank()) reason = reason.replace(key, "[密钥]")
            if (reason.contains("http", true) || reason.contains('<') || reason.length > 160) return "接口请求失败，请检查站点、协议和模型"
            return reason.replace(Regex("[\\r\\n\\t]+"), " ").trim().ifBlank { "任务执行失败" }.take(90)
        }

        private fun nativeReason(error: Exception): String {
            if (error is java.net.SocketTimeoutException) return "等待小微回答超时，请重试"
            if (error is java.io.InterruptedIOException || error is InterruptedException) return "小微任务已中断"
            val message = error.message.orEmpty()
            if (message == QuoteAiNativeBackend.Unavailable.REASON) return message
            // Native payloads, URLs and request identifiers are not user-facing errors.
            HLog.e("$TAG 小微请求失败", error)
            var cause: Throwable? = error
            repeat(12) {
                val failure = cause as? t.mma.hooks.items.quoteai.xiaowei.XiaoweiFailure
                if (failure != null) return failure.panelMessage
                val next = cause?.cause
                if (next === cause) return@repeat
                cause = next
            }
            return "小微任务失败，请检查原生回答通道"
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
    fun release(directory: File, retainForSend: Boolean = false) = cache.release(directory, retainForSend)
    fun prepareSend(directory: File) = cache.prepareSend(directory)
    fun discardSendPreparation(directory: File) = cache.discardSendPreparation(directory)
    fun cacheInfo(context: Context): CacheInfo = cache.cacheInfo(context.cacheDir)
    fun clearCache(context: Context): CacheClearResult = cache.clearCache(context.cacheDir)
}
