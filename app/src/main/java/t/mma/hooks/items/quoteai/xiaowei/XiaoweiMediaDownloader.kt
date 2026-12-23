package t.mma.hooks.items.quoteai.xiaowei

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import t.mma.utils.KavaReflector
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.net.URI
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Future
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 8.0.80/3220 resource transport, called only after Store has bound the image.
 * Download success is a file-transfer outcome, never a query/final-answer signal.
 * The caller owns a returned file; this object owns only unfinished transfers.
 */
internal class XiaoweiMediaDownloader(
    context: Context,
    private val loader: ClassLoader,
    private val current: () -> Boolean
) : AutoCloseable {
    private val cacheDirectory = context.cacheDir
    private val lock = Any()
    @Volatile private var closed = false
    @Volatile private var pending: Pending? = null
    private val host by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { HostApi(loader) }

    /** Blocks only the request worker; even a blocked host/VFS call cannot pin it past 120s. */
    fun download(image: XiaoweiImage, directory: File): File {
        val fileId = image.fileId.orEmpty()
        val key = image.key.orEmpty()
        requireDescriptor(image.url, fileId, key, image.fileType)
        val operation = Pending(SystemClock.elapsedRealtime() + MAX_WAIT_MS)
        synchronized(lock) {
            check(!closed && pending == null) { "小微图片下载器已关闭或正在处理任务" }
            pending = operation
            try {
                workers.purge()
                operation.future = workers.submit {
                    try {
                        transfer(operation, image.url, fileId, key, image.fileType.ifEmpty { "2" }, directory)
                    } catch (error: Throwable) {
                        operation.failure = error
                        operation.ready.countDown()
                        throw error
                    }
                }
            } catch (error: Throwable) {
                pending = null
                operation.cancelled.set(true)
                throw error
            }
        }
        try {
            while (true) {
                requireCurrent(operation)
                if (!operation.ready.await(remaining(operation).coerceAtMost(POLL_MS), TimeUnit.MILLISECONDS)) continue
                requireCurrent(operation)
                operation.failure?.let { throw it }
                val result = checkNotNull(operation.output) { "小微图片输出缺失" }
                synchronized(lock) {
                    if (closed || pending !== operation || operation.cancelled.get()) throw retired()
                    operation.delivered = true
                    pending = null
                }
                operation.disposition.countDown()
                return result
            }
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw retired()
        } finally {
            if (!operation.delivered) {
                operation.cancelled.set(true)
                operation.latch.countDown()
                operation.disposition.countDown()
                operation.future?.cancel(true)
            }
            synchronized(lock) { if (pending === operation) pending = null }
        }
    }

    /** Pure local cancellation: no global service close/cancel and no waiting or file I/O. */
    override fun close() {
        val operation = synchronized(lock) {
            closed = true
            pending?.also { it.cancelled.set(true) }
        }
        operation?.latch?.countDown()
        operation?.disposition?.countDown()
        operation?.future?.cancel(true)
    }

    private fun transfer(
        operation: Pending, url: String, fileId: String, key: String, fileType: String, directory: File
    ): File {
        var temporary: File? = null
        var result: File? = null
        try {
            requireCurrent(operation)
            val destination = destination(directory)
            val api = host
            requireCurrent(operation)
            // k0 is only a marker. ZIDL_F2KhLrsEK.ZIDL_AX hard-casts it to uy.b,
            // writes these exact fields, then countDown(); a Proxy/SAM is invalid.
            val callback = KavaReflector.newInstance(
                api.callback, operation.success, operation.path, operation.latch
            ) ?: throw IOException("小微图片回调构造失败")
            val singleton = KavaReflector.readFieldOrThrow(api.singleton, null)
            check(api.downloaderType.isInstance(singleton)) { "小微图片下载服务未就绪" }
            requireCurrent(operation)
            KavaReflector.invokeOrThrow(api.download, singleton, url, fileId, key, fileType, 0L, callback)
            while (!operation.latch.await(remaining(operation).coerceAtMost(POLL_MS), TimeUnit.MILLISECONDS)) {
                requireCurrent(operation)
            }
            requireCurrent(operation)
            if (!operation.callbackSuccess) throw IOException("小微图片下载失败")
            val source = checkedSource(operation.callbackPath)
            temporary = File.createTempFile("xiaowei-", ".tmp", destination)
            val finalFile = File(destination, "xiaowei-${UUID.randomUUID()}.image")
            checkChild(destination, temporary)
            checkChild(destination, finalFile)
            copyImage(api, operation, source, temporary)
            requireCurrent(operation)
            // Same-directory ATOMIC_MOVE only: an unsupported atomic rename fails closed.
            Files.move(temporary.toPath(), finalFile.toPath(), StandardCopyOption.ATOMIC_MOVE)
            temporary = null
            result = finalFile
            operation.output = finalFile
            requireCurrent(operation)
            operation.ready.countDown()
            // Keep deletion ownership on this media worker until the caller accepts
            // the validated file. Cancellation and close() never perform file I/O.
            while (!operation.disposition.await(remaining(operation).coerceAtMost(POLL_MS), TimeUnit.MILLISECONDS)) {
                if (operation.delivered) break
                requireCurrent(operation)
            }
            if (!operation.delivered) throw retired()
            return finalFile
        } finally {
            temporary?.delete()
            if (!operation.delivered) result?.delete()
        }
    }

    private fun copyImage(api: HostApi, operation: Pending, source: String, target: File) {
        requireCurrent(operation)
        val wxam = BufferedInputStream(open(api.open, source), BUFFER_SIZE).use { input ->
            input.mark(4)
            val special = input.read() == 119 && input.read() == 120 && input.read() == 103 && input.read() == 102
            if (!special) {
                input.reset()
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var copied = 0L
                    while (true) {
                        requireCurrent(operation)
                        val count = input.read(buffer)
                        requireCurrent(operation)
                        if (count < 0) break
                        if (count == 0) continue
                        copied += count
                        checkSize(copied)
                        output.write(buffer, 0, count)
                    }
                    checkSize(copied)
                    output.fd.sync()
                }
            }
            special
        }
        if (wxam) convertWxam(operation, source, target)
        requireCurrent(operation)
        validate(target)
        requireCurrent(operation)
    }

    private fun convertWxam(operation: Pending, source: String, target: File) {
        val api = ConversionApi(loader)
        requireCurrent(operation)
        checkSize(KavaReflector.invokeOrThrow(api.length, null, source) as Long)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        KavaReflector.invokeOrThrow(api.bounds, null, source, bounds)
        checkDimensions(bounds)
        requireCurrent(operation)
        val service = KavaReflector.invokeOrThrow(api.service, null, api.serviceToken)
        check(api.converterType.isInstance(service)) { "微信图片转换服务未就绪" }
        requireCurrent(operation)
        val status = KavaReflector.invokeOrThrow(api.convert, service, source, target.absolutePath, 1)
        requireCurrent(operation)
        if (status != 0) throw IOException("微信图片格式转换失败")
        checkSize(target.length())
    }

    private fun open(method: Method, source: String): InputStream {
        try {
            return KavaReflector.invokeOrThrow(method, null, source) as? InputStream
                ?: throw IOException("小微图片缓存不可读")
        } catch (error: java.lang.reflect.InvocationTargetException) {
            if (error.cause is FileNotFoundException && source.startsWith("/")) {
                val file = File(source)
                if (file.isFile && file.canRead()) return FileInputStream(file)
            }
            throw error
        }
    }

    private fun destination(directory: File): File {
        val rawRoot = cacheDirectory.absoluteFile.toPath()
        val rawTarget = directory.absoluteFile.toPath()
        val root = cacheDirectory.canonicalFile
        val target = directory.canonicalFile
        // Permit Android's canonical alias for cacheDir itself, but no symlink/../ child escapes.
        val canonicalRoot = root.toPath()
        val aliasRoot = when {
            rawTarget.startsWith(rawRoot) -> rawRoot
            rawTarget.startsWith(canonicalRoot) -> canonicalRoot
            else -> throw IOException("小微图片输出目录无效")
        }
        if (rawTarget != rawTarget.normalize() || rawTarget == aliasRoot ||
            target.toPath() != canonicalRoot.resolve(aliasRoot.relativize(rawTarget))) {
            throw IOException("小微图片输出目录无效")
        }
        if (!target.isDirectory && !target.mkdirs()) throw IOException("小微图片输出目录不可用")
        if (!target.isDirectory || !target.canWrite() || target.canonicalFile != target) {
            throw IOException("小微图片输出目录不可用")
        }
        return target
    }

    private fun checkChild(directory: File, file: File) {
        if (file.canonicalFile.parentFile != directory || file.absoluteFile.parentFile != directory) {
            throw IOException("小微图片输出路径无效")
        }
    }

    private fun requireCurrent(operation: Pending) {
        if (Thread.currentThread().isInterrupted || operation.cancelled.get() || closed ||
            pending !== operation || !current()) throw retired()
        remaining(operation)
    }

    private fun remaining(operation: Pending): Long {
        val left = operation.deadline - SystemClock.elapsedRealtime()
        if (left <= 0L) throw SocketTimeoutException("小微图片下载超时")
        return left
    }

    private class Pending(val deadline: Long) {
        val success = AtomicBoolean(false)
        val path = arrayOfNulls<String>(1)
        val cancelled = AtomicBoolean(false)
        private val captured = AtomicBoolean(false)
        @Volatile var callbackSuccess = false
        @Volatile var callbackPath: String? = null
        val latch = object : CountDownLatch(1) {
            @Synchronized override fun countDown() {
                if (!cancelled.get() && captured.compareAndSet(false, true)) {
                    callbackSuccess = success.get()
                    callbackPath = path[0]
                }
                super.countDown()
            }
        }
        val ready = CountDownLatch(1)
        val disposition = CountDownLatch(1)
        @Volatile var future: Future<*>? = null
        @Volatile var output: File? = null
        @Volatile var failure: Throwable? = null
        @Volatile var delivered = false
    }

    private class HostApi(loader: ClassLoader) {
        val downloaderType = type(loader, "com.tencent.wechat.aff.chatbot.l0")
        private val callbackInterface = type(loader, "com.tencent.wechat.aff.chatbot.k0")
        private val callbackType = type(loader, "uy.b")
        val singleton = KavaReflector.findDeclaredField(downloaderType, "b")
            ?.also {
                check(Modifier.isStatic(it.modifiers) && it.type == downloaderType) {
                    "小微图片下载单例描述不符"
                }
            } ?: throw NoSuchFieldException("l0.b")
        val callback = KavaReflector.findConstructor(
            callbackType, AtomicBoolean::class.java, Array<String>::class.java, CountDownLatch::class.java
        ) ?: throw NoSuchMethodException("uy.b(AtomicBoolean,String[],CountDownLatch)")
        val download = exact(
            downloaderType, "a", false, Void.TYPE, String::class.java, String::class.java,
            String::class.java, String::class.java, java.lang.Long.TYPE, callbackInterface
        )
        val open = exact(type(loader, "com.tencent.mm.vfs.z6"), "E", true, InputStream::class.java, String::class.java)

        init {
            check(callbackInterface.isInterface && callbackInterface.isAssignableFrom(callbackType)) {
                "小微图片回调描述不符"
            }
        }
    }

    private class ConversionApi(loader: ClassLoader) {
        private val vfs = type(loader, "com.tencent.mm.vfs.z6")
        val length = exact(vfs, "k", true, java.lang.Long.TYPE, String::class.java)
        val bounds = exact(
            type(loader, "com.tencent.mm.graphics.e"), "d", true, Bitmap::class.java,
            String::class.java, BitmapFactory.Options::class.java
        )
        val serviceToken = type(loader, "u72.v")
        val service = exact(type(loader, "fi5.n0"), "c", true, type(loader, "fi5.m"), Class::class.java)
        val converterType = type(loader, "r72.z")
        val convert = exact(
            converterType, "Rj", false, Integer.TYPE, String::class.java, String::class.java, Integer.TYPE
        )
    }

    private companion object {
        const val MAX_WAIT_MS = 120_000L
        const val POLL_MS = 100L
        const val MAX_BYTES = 16L * 1024L * 1024L
        const val BUFFER_SIZE = 32 * 1024
        // Bounded across abandoned requests too; an uninterruptible host call cannot spawn unbounded workers.
        val workers = ThreadPoolExecutor(
            2, 2, 20L, TimeUnit.SECONDS, ArrayBlockingQueue(4),
            { work -> Thread(work, "Hchat-Xiaowei-Media").apply { isDaemon = true } },
            ThreadPoolExecutor.AbortPolicy()
        ).apply { allowCoreThreadTimeOut(true) }

        fun type(loader: ClassLoader, name: String): Class<*> =
            KavaReflector.loadClass(name, loader) ?: throw ClassNotFoundException(name)

        fun exact(owner: Class<*>, name: String, static: Boolean, result: Class<*>, vararg args: Class<*>): Method {
            val method = KavaReflector.findDeclaredMethod(owner, name, *args)
                ?: throw NoSuchMethodException("${owner.name}.$name")
            check(Modifier.isStatic(method.modifiers) == static && method.returnType == result) {
                "小微媒体接口描述不符: ${owner.name}.$name"
            }
            return method
        }

        fun requireDescriptor(url: String, fileId: String, key: String, fileType: String) {
            require(url.length <= 4096 && fileId.length <= 4096 && key.length <= 128 && fileType.length <= 32 &&
                listOf(url, fileId, key, fileType).none { text -> text.any { it == '\u0000' || it == '\r' || it == '\n' } } &&
                (url.isNotBlank() || fileId.isNotBlank() && key.isNotBlank())) { "小微图片资源描述无效" }
        }

        fun checkedSource(value: String?): String {
            val path = value ?: throw IOException("小微图片缓存路径为空")
            if (path.isBlank() || path.length > 4096 || path != path.trim() ||
                path.any { it.isISOControl() || it == '\\' }) throw IOException("小微图片缓存路径无效")
            val decoded = when {
                path.startsWith("/") && !path.startsWith("//") -> path
                path.startsWith("wcf://") -> {
                    val uri = try { URI(path) } catch (_: Exception) { throw IOException("小微图片缓存路径无效") }
                    if (uri.rawAuthority.isNullOrBlank() || uri.userInfo != null || uri.query != null || uri.fragment != null) {
                        throw IOException("小微图片缓存路径无效")
                    }
                    uri.path.orEmpty()
                }
                else -> throw IOException("小微图片缓存路径无效")
            }
            if (!decoded.startsWith("/") || decoded.split('/').any { it == "." || it == ".." } ||
                decoded.any { it.isISOControl() || it == '\\' }) throw IOException("小微图片缓存路径无效")
            return path
        }

        fun checkSize(size: Long) {
            if (size <= 0L || size > MAX_BYTES) throw IOException("小微图片为空或超过 16 MiB")
        }

        fun checkDimensions(bounds: BitmapFactory.Options) {
            if (bounds.outWidth !in 1..16384 || bounds.outHeight !in 1..16384 ||
                bounds.outWidth.toLong() * bounds.outHeight > 32_000_000L) throw IOException("小微图片格式或尺寸无效")
        }

        fun validate(file: File) {
            if (!file.isFile || !file.canRead()) throw IOException("小微图片文件不可读")
            checkSize(file.length())
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            checkDimensions(bounds)
        }

        fun retired() = CancellationException("小微图片任务已取消")
    }
}
