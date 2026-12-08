package t.mma.hooks.items.quoteai

import android.content.Context
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.contact.WeChatAccountApi
import t.mma.hooks.api.model.WeChatMessage
import t.mma.hooks.api.model.WeChatQuoteMsg
import t.mma.utils.HLog
import java.io.File
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Bounded off-main work; a task always keeps the account and chat it started in. */
internal class QuoteAiRuntime(private val context: Context) : AutoCloseable {
    private val startedAt = System.currentTimeMillis()
    private val worker = executor(2, 4, "Hchat-QuoteAi")
    private val failures = executor(1, 8, "Hchat-QuoteAi-Failure")
    @Volatile private var closed = false

    fun onMessage(message: WeChatMessage?) {
        if (closed || message == null || message.msgId <= 0 || message.talker.isBlank() ||
            !QuoteAiSettings.isEnabled(context)) return
        val now = System.currentTimeMillis()
        if (!QuoteAiTrigger.isFresh(message.createTime, startedAt, now)) return
        val command = QuoteAiTrigger.match(message, QuoteAiSettings.keyword(context)) ?: return
        val account = currentAccount()
        if (account.isBlank() || message.selfWxId.isNotBlank() && message.selfWxId != account) return
        if (!QuoteAiClaims.claim(account, message.talker, message.msgId, now)) return
        // Capture settings before the user switches profiles or edits the trigger.
        val config = QuoteAiSettings.load(context)
        val task = Task(account, message.talker, message, command, config)
        try {
            worker.execute { process(task) }
        } catch (_: RejectedExecutionException) {
            try {
                failures.execute { fail(task, "任务繁忙，请稍后重试") }
            } catch (error: RejectedExecutionException) {
                HLog.e("$TAG 失败提示队列已满", error)
            }
        }
    }

    private fun process(task: Task) {
        var directory: File? = null
        try {
            if (!valid(task)) return
            require(task.command.question.isNotBlank()) { "请在关键词后填写问题或改图要求" }
            val quote = task.source.getQuoteMsg() ?: error("引用消息解析失败")
            val original = original(task, quote)
            directory = QuoteAiFiles.create(context)
            val imageSource = when {
                original?.isImage() == true -> original
                quote.type and 0xffff == 3 -> WeChatMessage.fromTransient(
                    task.talker, quote.sendTalker, quote.content, task.source.createTime,
                    false, 3, quote.svrId
                )
                else -> null
            }
            val image = imageSource?.let { QuoteAiImageSource.prepare(it, directory) }
            val quotedText = when {
                image != null -> "[引用图片]"
                original?.isText() == true -> original.bodyContent()
                original?.isQuote() == true -> original.getQuoteMsg()?.title.orEmpty()
                else -> quote.content.ifBlank { error("引用消息内容为空") }
            }.take(60_000)
            if (!valid(task)) return
            val result = QuoteAiClient().execute(
                task.config,
                QuoteAiInput(task.command.question, quotedText, image,
                    editImage = image != null && task.command.editImage),
                directory
            )
            if (!valid(task)) return
            require(result.text.isNotBlank() || result.images.isNotEmpty()) { "模型没有返回结果" }
            var sentImages = 0
            for (file in result.images) {
                if (!valid(task)) return
                if (WeChatApis.media()?.images()?.sendOriginal(task.talker, file.absolutePath) != true) {
                    fail(task, if (sentImages > 0) "部分图片发送失败" else "图片发送失败")
                    return
                }
                sentImages++
            }
            if (result.text.isNotBlank()) {
                // Native text packets have practical size limits; preserve all text in ordered pieces.
                for (part in textParts(result.text)) {
                    if (!valid(task)) return
                    if (WeChatApis.message().sender()?.sendText(task.talker, part) != true) {
                        fail(task, "文字结果发送失败")
                        return
                    }
                }
            }
        } catch (error: Exception) {
            // Errors sent to chat are short and never expose URLs, keys or raw server payloads.
            HLog.e("$TAG 任务失败: ${error.javaClass.simpleName}")
            fail(task, safeReason(error, task.config))
        } finally {
            directory?.let { QuoteAiFiles.release(it) }
        }
    }

    private fun original(task: Task, quote: WeChatQuoteMsg): WeChatMessage? {
        if (quote.svrId <= 0) return null
        val original = WeChatApis.message().store()?.getMessageBySvrId(task.talker, quote.svrId) ?: return null
        return original.takeIf {
            it.talker == task.talker && it.msgSvrId == quote.svrId && it.msgId != task.source.msgId &&
                (it.selfWxId.isBlank() || it.selfWxId == task.account)
        }
    }

    private fun currentAccount(): String = WeChatApis.account()
        ?.getSelfProfileField(WeChatAccountApi.FIELD_WXID).orEmpty().trim()

    private fun valid(task: Task): Boolean = !closed && QuoteAiSettings.isEnabled(context) &&
        currentAccount() == task.account

    private fun fail(task: Task, reason: String) {
        if (!valid(task)) return
        if (WeChatApis.message().sender()?.sendText(task.talker, "AI失败：${reason.take(90)}") != true) {
            HLog.e("$TAG 失败原因发送失败")
        }
    }

    override fun close() {
        closed = true
        worker.shutdownNow()
        failures.shutdownNow()
    }

    private data class Task(
        val account: String, val talker: String, val source: WeChatMessage,
        val command: QuoteAiTrigger.Command, val config: QuoteAiConfig
    )

    companion object {
        private const val TAG = "[Hchat:QuoteAi]"

        private fun executor(threads: Int, capacity: Int, name: String) = ThreadPoolExecutor(
            threads, threads, 20, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(capacity),
            { task -> Thread(task, name).apply { isDaemon = true } },
            ThreadPoolExecutor.AbortPolicy()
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
            if (error is java.net.SocketTimeoutException || error is java.io.InterruptedIOException) return "请求超时"
            if (error is java.net.UnknownHostException) return "站点连接失败"
            if (error is java.net.ConnectException) return "连接站点失败"
            var reason = error.message.orEmpty()
            if (config.apiKey.isNotBlank()) reason = reason.replace(config.apiKey, "[密钥]")
            if (reason.contains("http", true) || reason.contains('<') || reason.length > 200) return "接口请求失败，请检查站点、协议和模型"
            reason = reason.replace(Regex("[\\r\\n\\t]+"), " ").trim()
            return reason.ifBlank { "任务执行失败" }.take(90)
        }
    }
}

/** Retain submitted media because the host consumes image paths asynchronously. */
internal object QuoteAiFiles {
    private val active = ConcurrentHashMap.newKeySet<String>()

    @Synchronized
    fun create(context: Context): File {
        val root = File(context.cacheDir, "Hchat_quote_ai")
        check(root.isDirectory || root.mkdirs()) { "缓存目录创建失败" }
        val now = System.currentTimeMillis()
        root.listFiles()?.filter { it.isDirectory && it.canonicalPath !in active && now - it.lastModified() > 86_400_000L }
            ?.forEach { it.deleteRecursively() }
        require(root.walkTopDown().filter { it.isFile }.sumOf { it.length() } < 256L * 1024 * 1024) { "图片缓存已满，请清理微信缓存后重试" }
        return File(root, UUID.randomUUID().toString()).also {
            check(it.mkdir()) { "任务缓存创建失败" }
            active += it.canonicalPath
        }
    }

    fun release(directory: File) { active.remove(directory.canonicalPath) }
}
