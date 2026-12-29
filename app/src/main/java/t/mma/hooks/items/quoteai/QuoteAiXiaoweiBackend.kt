package t.mma.hooks.items.quoteai

import android.content.Context
import android.os.Build
import t.mma.hooks.api.contact.WeChatAccountApi
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.items.quoteai.xiaowei.XiaoweiHostSession
import t.mma.hooks.items.quoteai.xiaowei.XiaoweiFailure
import t.mma.hooks.items.quoteai.xiaowei.XiaoweiFailureStage
import t.mma.hooks.items.quoteai.xiaowei.XiaoweiInput
import t.mma.hooks.items.quoteai.xiaowei.XiaoweiMediaDownloader
import t.mma.hooks.items.quoteai.xiaowei.XiaoweiMessageStore
import t.mma.hooks.items.quoteai.xiaowei.XiaoweiReport
import t.mma.hooks.items.quoteai.xiaowei.XiaoweiRequestCoordinator
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Fixed-build, request-owned adapter using only existing Java/ZIDL host entry points. */
internal class QuoteAiXiaoweiBackend(
    private val context: Context,
    private val loader: ClassLoader = context.classLoader
) : QuoteAiNativeBackend {
    // No singleton reads, constructors, engine eligibility calls, database or JNI in admission.
    override val available: Boolean
        get() = exactBuild() && descriptorsPresent(loader)

    override fun createRequest(): QuoteAiNativeBackend.Request {
        check(available) { "当前微信构建的小微后台接口不可用" }
        val account = account()
        check(account.isNotBlank()) { "当前微信账号尚未就绪" }
        val owner = Any()
        check(inFlight.compareAndSet(null, owner)) { "上一项小微任务仍在处理或释放，请稍后重试" }
        return HostRequest(owner, account)
    }

    private inner class HostRequest(private val owner: Any, private val ownerAccount: String) : QuoteAiNativeBackend.Request {
        private val lock = Any()
        private val cancelled = AtomicBoolean()
        private var executed = false // Entry and close-before-entry share lock.
        private val released = AtomicBoolean()
        private val cleanupScheduled = AtomicBoolean()
        private val errorLogged = AtomicBoolean()
        private val coordinator = XiaoweiRequestCoordinator()
        @Volatile private var visible = false
        @Volatile private var workerExited = false
        @Volatile private var session: XiaoweiHostSession? = null
        @Volatile private var downloader: XiaoweiMediaDownloader? = null
        @Volatile private var inputDirectory: File? = null

        override fun execute(input: QuoteAiInput, directory: File, onProgress: (String) -> Unit): QuoteAiResult =
            executeWithUpdates(input, directory, onProgress) { _, _ -> }

        override fun executeWithUpdates(input: QuoteAiInput, directory: File, onProgress: (String) -> Unit,
                                        onText: (String, Boolean) -> Unit): QuoteAiResult {
            synchronized(lock) {
                check(!executed) { "小微任务已经执行" }
                if (cancelled.get()) throw InterruptedException("小微请求已关闭")
                executed = true
            }
            var store: XiaoweiMessageStore? = null
            try {
                requireCurrent()
                require(input.question.isNotBlank() && input.question.length <= 2048) { "小微问题需要为1–2048个字符" }
                require(input.quotedText.length <= 8192) { "引用文字超过小微的8192字符限制" }
                require(directory.isDirectory && directory.canWrite()) { "小微结果目录不可用" }
                val marker = "[请求编号 ${UUID.randomUUID()}]"
                val prepared = XiaoweiInput(input.question, input.quotedText, copyInput(input.imageFile), marker)
                requireCurrent()
                val reader = atStage(XiaoweiFailureStage.STORE_OPEN) {
                    XiaoweiMessageStore(loader, ::current).also { store = it; it.begin(marker) }
                } // Must precede every text/image submission.
                val host = XiaoweiHostSession(context, loader, ::current, object : XiaoweiHostSession.Listener {
                    override fun report(report: XiaoweiReport) { if (current()) coordinator.report(report) }
                    override fun error(error: Throwable) {
                        if (current()) {
                            logFailure("宿主回调失败", error)
                            coordinator.fail(if (error is XiaoweiFailure) error else XiaoweiFailure(XiaoweiFailureStage.REPORT, error))
                        }
                    }
                    override fun cleaned() { releaseIfClean() }
                })
                synchronized(lock) {
                    // Publish even after cancellation: close/finally must retain this exact
                    // cleanup handle. A current() check before assignment would leak it.
                    session = host
                }
                requireCurrent()
                host.presentation(visible)
                onProgress(if (prepared.image == null) "向微信小微提交问题" else "向微信小微提交引用图片")
                requireCurrent()
                host.start(prepared)
                val deadline = System.nanoTime() + REQUEST_TIMEOUT_NANOS
                requireCurrent()
                onProgress("小微正在生成")
                while (true) {
                    requireCurrent()
                    if (System.nanoTime() >= deadline) throw SocketTimeoutException("等待小微回答超时，请重试")
                    atStage(XiaoweiFailureStage.STORE_READ) { reader.read() }?.let(coordinator::update)
                    val snapshot = atStage(XiaoweiFailureStage.IDENTITY) { coordinator.snapshot() }
                    if (snapshot.newText && snapshot.text != null) {
                        requireCurrent()
                        onText(snapshot.text, snapshot.textEnded)
                    }
                    if (snapshot.image != null) {
                        onProgress("下载小微生成图片")
                        requireCurrent()
                        val media = XiaoweiMediaDownloader(context, loader, ::current)
                        synchronized(lock) { downloader = media }
                        try {
                            requireCurrent()
                            val image = atStage(XiaoweiFailureStage.DOWNLOAD) { media.download(snapshot.image, directory) }
                            requireCurrent()
                            return QuoteAiResult(snapshot.text.orEmpty(), listOf(image))
                        } finally {
                            media.close()
                            synchronized(lock) { if (downloader === media) downloader = null }
                        }
                    }
                    if (snapshot.textEnded) {
                        requireCurrent()
                        return QuoteAiResult(checkNotNull(snapshot.text))
                    }
                    Thread.sleep(250)
                }
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
                throw error
            } catch (error: Exception) {
                if (!cancelled.get()) logFailure("后台请求失败", error)
                throw error
            } catch (error: LinkageError) {
                logFailure("宿主接口链接失败", error)
                throw IOException("小微宿主接口初始化失败", error)
            } finally {
                cancelled.set(true)
                coordinator.close()
                runCatching { store?.close() }.onFailure { logFailure("读取器释放失败", it) }
                retireHost()
                workerExited = true
                releaseIfClean()
            }
        }

        override fun presentation(visible: Boolean) {
            this.visible = visible && !cancelled.get()
            runCatching { session?.presentation(this.visible) }.onFailure { logFailure("页面状态回执失败", it) }
        }

        override fun cancel() {
            cancelled.set(true)
            coordinator.close()
            synchronized(lock) { if (!executed) workerExited = true }
            retireHost()
            releaseIfClean()
        }

        override fun close() {
            cancel()
        }

        private fun retireHost() {
            // Each implementation only dispatches cancellation here; no waiting, JNI or
            // input-file deletion is allowed on the UI/callback caller's thread.
            runCatching { downloader?.close() }.onFailure { logFailure("下载器释放失败", it) }
            runCatching { session?.close() }.onFailure { logFailure("会话释放失败", it) }
        }

        private fun current(): Boolean {
            if (cancelled.get()) return false
            val active = !Thread.currentThread().isInterrupted && inFlight.get() === owner &&
                runCatching { account() == ownerAccount }.getOrElse {
                    logFailure("账号核验失败", it)
                    false
                }
            // A witnessed A→B→A account change or an interrupted caller cannot revive
            // this request merely because a later comparison happens to match again.
            if (!active) {
                cancelled.set(true)
                coordinator.close()
            }
            return active && !cancelled.get()
        }

        private fun requireCurrent() {
            if (!current()) throw InterruptedException("小微请求已取消或账号已切换")
        }

        private inline fun <T> atStage(stage: XiaoweiFailureStage, action: () -> T): T = try {
            action()
        } catch (error: InterruptedException) {
            throw error
        } catch (error: java.io.InterruptedIOException) {
            throw error
        } catch (error: Exception) {
            // Store/host guards may report inactivity as IOException or check failure.
            // Cancellation can win after requireCurrent() and before those guards;
            // it remains cancellation, never an operational stage failure.
            if (!current()) throw InterruptedException("小微请求已取消或账号已切换").apply { initCause(error) }
            if (error is XiaoweiFailure) throw error
            throw XiaoweiFailure(stage, error)
        }

        private fun copyInput(source: File?): File? {
            if (source == null) return null
            require(source.isFile && source.canRead() && source.length() in 1..INPUT_LIMIT) { "引用图片不可读或过大" }
            // The host may still read this after execute is interrupted. Keep an independent
            // copy until both the worker and native cleanup fences have finished.
            requireCurrent()
            val cache = context.cacheDir.canonicalFile
            val parent = File(cache, "Hchat_xiaowei_inputs")
            check(parent.isDirectory || parent.mkdirs()) { "小微输入目录不可用" }
            check(parent.canonicalFile.parentFile == cache) { "小微输入目录已变化" }
            val owned = File(parent, UUID.randomUUID().toString())
            check(owned.mkdir()) { "小微输入目录创建失败" }
            inputDirectory = owned
            val target = File(owned, "input.image")
            val beforeLength = source.length()
            val beforeTime = source.lastModified()
            var total = 0L
            source.inputStream().use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        requireCurrent()
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (n == 0) continue
                        total += n
                        check(total <= INPUT_LIMIT && total <= beforeLength) { "引用图片读取期间发生变化" }
                        output.write(buffer, 0, n)
                    }
                }
            }
            check(total == beforeLength && source.length() == beforeLength && source.lastModified() == beforeTime) {
                "引用图片读取期间发生变化"
            }
            requireCurrent()
            return target
        }

        private fun releaseIfClean() {
            if (!workerExited || released.get() || session?.cleanupComplete == false ||
                !cleanupScheduled.compareAndSet(false, true)) return
            try {
                cleanupWorkers.execute {
                    try {
                        // Only this generated directory is removed, never a host/source
                        // path. Listener.cleaned may run on main: all file IO stays here.
                        inputDirectory?.let { owned ->
                            val file = File(owned, "input.image")
                            if (file.exists() && !file.delete()) throw IOException("小微输入副本删除失败")
                            if (owned.exists() && !owned.delete()) throw IOException("小微输入目录删除失败")
                        }
                    } catch (error: Throwable) {
                        logFailure("输入副本释放失败", error)
                    } finally {
                        inputDirectory = null
                        released.set(true)
                        inFlight.compareAndSet(owner, null)
                    }
                }
            } catch (error: Throwable) {
                cleanupScheduled.set(false)
                // No uncertain release: a subsequent close/cleaned may retry admission.
                logFailure("清理任务调度失败", error)
            }
        }

        private fun logFailure(stage: String, error: Throwable) {
            if (errorLogged.compareAndSet(false, true)) HLog.e("$TAG 小微$stage: 8.0.80/3220", error)
        }
    }

    private fun exactBuild(): Boolean = runCatching {
        // Match ModuleEntry's host-prefix admission, including repackaged clones.
        if (!context.packageName.startsWith("com.tencent.mm")) return@runCatching false
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        info.versionName == "8.0.80" && code == 3220L
    }.getOrDefault(false)

    private fun account(): String = WeChatApis.account()?.getSelfProfileField(WeChatAccountApi.FIELD_WXID).orEmpty().trim()

    private fun descriptorsPresent(loader: ClassLoader): Boolean = runCatching {
        val headless = KavaReflector.loadClass("com.tencent.wechat.aff.chatbot.j3", loader) ?: return@runCatching false
        val half = KavaReflector.loadClass("com.tencent.wechat.aff.chatbot.l2", loader) ?: return@runCatching false
        val report = KavaReflector.loadClass("com.tencent.wechat.aff.chatbot.ZIDL_E4jAvA0rDGB", loader) ?: return@runCatching false
        val launch = KavaReflector.loadClass("com.tencent.wechat.aff.chatbot.ZIDL__nzUsqdwB", loader) ?: return@runCatching false
        val marker = KavaReflector.loadClass("ia3.y5", loader) ?: return@runCatching false
        val markerOwner = KavaReflector.loadClass("ia3.a6", loader) ?: return@runCatching false
        val jLong = java.lang.Long.TYPE
        val jInt = java.lang.Integer.TYPE
        fun method(type: Class<*>, name: String, result: Class<*>, vararg args: Class<*>): Boolean =
            KavaReflector.findDeclaredMethod(type, name, *args)?.let {
                it.returnType == result && it.parameterTypes.contentEquals(args) &&
                    !KavaReflector.isStatic(it) && !KavaReflector.isAbstract(it)
            } == true
        method(headless, "h", ByteArray::class.java, ByteArray::class.java) &&
            method(headless, "g", String::class.java, jLong) &&
            method(half, "j", String::class.java, String::class.java) &&
            method(half, "k", ByteArray::class.java, ByteArray::class.java) &&
            method(report, "ZIDL_A", java.lang.Void.TYPE, jInt, ByteArray::class.java, jLong, jLong, jInt, jLong,
                ByteArray::class.java) &&
            method(launch, "ZIDL_A", java.lang.Void.TYPE, ByteArray::class.java, jLong, jInt, ByteArray::class.java) &&
            KavaReflector.findConstructor(marker, markerOwner) != null
    }.getOrDefault(false)

    private companion object {
        const val TAG = "[Hchat:QuoteAi]"
        const val REQUEST_TIMEOUT_NANOS = 180_000_000_000L
        const val INPUT_LIMIT = 64L * 1024L * 1024L
        val inFlight = AtomicReference<Any?>()
        val cleanupWorkers by lazy {
            ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(4), { work ->
                Thread(work, "Hchat-Xiaowei-Cleanup").apply { isDaemon = true }
            }, ThreadPoolExecutor.AbortPolicy())
        }
    }
}
