package t.mma.hooks.items.floatingchat

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Future
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** One-shot gallery results. A delivered Media owns its cache file until discarded/submitted. */
internal class FriendDirectPickerBridge : AutoCloseable {
    enum class Kind { IMAGE, VIDEO }

    class Media internal constructor(val path: String, val mimeType: String, val kind: Kind) {
        private val ownership = AtomicInteger() // 0 = selection, 1 = submitted, 2 = discarded
        /** The host send API can retain the path after returning; never unlink submitted input. */
        fun retainForSend() { check(ownership.compareAndSet(0, 1) || ownership.get() == 1) }
        fun discard() { if (ownership.compareAndSet(0, 2)) runCatching { File(path).delete() } }
    }

    private class Pending(val activity: WeakReference<Activity>, val imageOnly: Boolean,
                          val callback: (Media?) -> Unit) {
        val cancelled = AtomicBoolean()
        @Volatile var task: Future<*>? = null
    }
    private val pending = ConcurrentHashMap<Int, Pending>()
    private val live = ConcurrentHashMap.newKeySet<Pending>()
    private val hookedClasses = ConcurrentHashMap.newKeySet<Class<*>>()
    private val hooks = mutableListOf<XC_MethodHook.Unhook>()
    private val worker = ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(2), { job ->
            Thread(job, "Hchat-FriendMediaPicker").apply { priority = Thread.MIN_PRIORITY }
        }).apply { allowCoreThreadTimeOut(true) }
    @Volatile private var closed = false

    override fun close() {
        if (closed) return
        closed = true
        live.toList().forEach { cancel(it) }
        pending.clear()
        worker.shutdownNow()
        hooks.toList().forEach { handle -> runCatching { handle.unhook() } }
        hooks.clear()
        hookedClasses.clear()
    }

    /** Compatibility contract: images only; the old path consumer owns the delivered path. */
    fun pickImage(activity: Activity, callback: (String?) -> Unit): AutoCloseable =
        pick(activity, imageOnly = true) { media ->
            callback(media?.path)
            media?.retainForSend()
        }

    fun pickMedia(activity: Activity, callback: (Media?) -> Unit): AutoCloseable =
        pick(activity, imageOnly = false, callback = callback)

    private fun pick(activity: Activity, imageOnly: Boolean, callback: (Media?) -> Unit): AutoCloseable {
        if (closed || !FriendDirectDialogs.isUsable(activity)) return AutoCloseable { }
        hook(activity.javaClass)
        val request = Pending(WeakReference(activity), imageOnly, callback)
        val code = allocateCode(request) ?: return AutoCloseable { }
        live.add(request)
        val modern = Build.VERSION.SDK_INT >= 33
        val intent = if (modern) Intent(MediaStore.ACTION_PICK_IMAGES).apply {
            // No type is the Photo Picker's image + video contract, not "*/*".
            if (imageOnly) type = "image/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else galleryIntent(imageOnly)
        runCatching { activity.startActivityForResult(intent, code) }.onFailure { error ->
            FriendDirectDialogs.report("启动系统相册", error)
            if (closed || request.cancelled.get() || !FriendDirectDialogs.isUsable(activity)) {
                pending.remove(code, request)
                finish(activity, request, null, "系统相册启动结果")
            } else if (modern) {
                launchGallery(activity, code, request)
            } else if (!imageOnly) {
                // Some galleries only advertise image/*, even when their UI supports video.
                launchImageGallery(activity, code, request)
            } else {
                pending.remove(code, request)
                finish(activity, request, null, "系统相册启动结果")
            }
        }
        return AutoCloseable { cancel(request) }
    }

    private fun galleryIntent(imageOnly: Boolean): Intent = Intent(Intent.ACTION_PICK).apply {
        // Keep the known gallery collection URI. setType after setData would clear it.
        setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, if (imageOnly) "image/*" else "*/*")
        if (!imageOnly) putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun launchGallery(activity: Activity, code: Int, request: Pending) {
        runCatching { activity.startActivityForResult(galleryIntent(request.imageOnly), code) }
            .onFailure { error ->
                FriendDirectDialogs.report("启动图库回退", error)
                if (!request.imageOnly && !closed && !request.cancelled.get() && FriendDirectDialogs.isUsable(activity)) {
                    launchImageGallery(activity, code, request)
                } else {
                    pending.remove(code, request)
                    finish(activity, request, null, "系统相册启动结果")
                }
            }
    }

    private fun launchImageGallery(activity: Activity, code: Int, request: Pending) {
        runCatching { activity.startActivityForResult(galleryIntent(true), code) }.onFailure { error ->
            FriendDirectDialogs.report("启动图片图库回退", error)
            pending.remove(code, request)
            finish(activity, request, null, "系统相册启动结果")
        }
    }

    private fun cancel(request: Pending) {
        request.cancelled.set(true)
        live.remove(request)
        pending.entries.removeAll { it.value === request }
        request.task?.let { task ->
            task.cancel(true)
            (task as? Runnable)?.let { worker.remove(it) }
        }
    }

    private fun finish(activity: Activity, request: Pending, media: Media?, stage: String) {
        activity.runOnUiThread {
            if (!live.remove(request) || closed || request.cancelled.get() || !FriendDirectDialogs.isUsable(activity)) {
                media?.discard()
            } else {
                try { request.callback(media) } catch (error: Throwable) {
                    media?.discard()
                    FriendDirectDialogs.report(stage, error)
                }
            }
        }
    }

    private fun hook(activityClass: Class<*>) {
        var current: Class<*>? = activityClass
        while (current != null && Activity::class.java.isAssignableFrom(current)) {
            val target = current
            if (hookedClasses.add(target)) runCatching {
                hooks.addAll(XposedBridge.hookAllMethods(target, "onActivityResult", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (closed) return
                        val code = param.args.getOrNull(0) as? Int ?: return
                        val request = pending[code] ?: return
                        val activity = request.activity.get()
                        if (activity == null) { cancel(request); return }
                        if (param.thisObject !== activity || !pending.remove(code, request)) return
                        val resultCode = param.args.getOrNull(1) as? Int ?: Activity.RESULT_CANCELED
                        val data = param.args.getOrNull(2) as? Intent
                        val uri = data?.data
                        if (resultCode != Activity.RESULT_OK || uri == null) {
                            finish(activity, request, null, "取消相册回调")
                            return
                        }
                        try {
                            request.task = worker.submit {
                                val media = runCatching { materialize(activity, uri, data?.type, request) }
                                    .onFailure { error ->
                                        if (!closed && !request.cancelled.get()) FriendDirectDialogs.report("读取相册素材", error)
                                    }.getOrNull()
                                finish(activity, request, media, "相册回调")
                            }
                        } catch (error: Throwable) {
                            FriendDirectDialogs.report("相册读取入队", error)
                            finish(activity, request, null, "相册回调")
                        }
                    }
                }))
            }.onFailure { hookedClasses.remove(target) }
            current = current.superclass
        }
    }

    private fun materialize(activity: Activity, uri: Uri, resultType: String?, request: Pending): Media {
        check(!closed && !request.cancelled.get() && !Thread.currentThread().isInterrupted)
        val resolver = activity.contentResolver
        val declared = normalizedMime(runCatching { resolver.getType(uri) }.getOrNull()) ?: normalizedMime(resultType)
        val root = File(activity.cacheDir, "hchat_friend_direct").apply { check(isDirectory || mkdirs()) }
        var file: File? = null
        var completed = false
        try {
            val media = resolver.openInputStream(uri)?.buffered()?.use { input ->
                input.mark(64)
                val header = ByteArray(32)
                var count = 0
                while (count < header.size) {
                    val read = input.read(header, count, header.size - count)
                    if (read <= 0) break
                    count += read
                }
                input.reset()
                val mime = sniffMime(header, count) ?: normalizedMime(declared)
                    ?: normalizedMime(MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                        uri.toString().substringBefore('?').substringAfterLast('.', "").lowercase(Locale.ROOT)))
                    ?: error("相册素材类型未知")
                val kind = if (mime.startsWith("video/")) Kind.VIDEO else Kind.IMAGE
                check(!request.imageOnly || kind == Kind.IMAGE) { "图片选择器返回了视频" }
                val suffix = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
                    ?.takeIf { it.matches(Regex("[A-Za-z0-9]{1,8}")) }
                    ?: if (kind == Kind.VIDEO) "video" else "image"
                synchronized(cacheLock) {
                    val files = root.listFiles().orEmpty().filter { it.isFile }
                    check(files.size < MAX_CACHE_FILES) { "快捷回复缓存已满" }
                    val existing = files.sumOf { it.length() }
                    check(existing < MAX_CACHE_BYTES) { "快捷回复缓存已满" }
                    val outputFile = File.createTempFile("reply_", ".$suffix", root).also { file = it }
                    var total = 0L
                    val limit = if (kind == Kind.VIDEO) MAX_VIDEO_BYTES else MAX_IMAGE_BYTES
                    FileOutputStream(outputFile).use { output ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            check(!closed && !request.cancelled.get() && !Thread.currentThread().isInterrupted)
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue
                            total += read
                            check(total <= limit && existing + total <= MAX_CACHE_BYTES) { "相册素材超过缓存限制" }
                            output.write(buffer, 0, read)
                        }
                    }
                    check(total > 0L && !closed && !request.cancelled.get()) { "相册素材读取已取消或为空" }
                    Media(outputFile.absolutePath, mime, kind)
                }
            } ?: error("相册素材读取失败")
            completed = true
            return media
        } finally {
            if (!completed) file?.let { runCatching { it.delete() } }
        }
    }

    private fun normalizedMime(value: String?): String? = value?.substringBefore(';')?.trim()
        ?.lowercase(Locale.ROOT)?.takeIf {
            (it.startsWith("image/") || it.startsWith("video/")) && !it.endsWith("/*")
        }

    private fun sniffMime(bytes: ByteArray, count: Int): String? {
        fun ascii(start: Int, length: Int) = String(bytes, start, length, Charsets.US_ASCII)
        if (count >= 3 && (bytes[0].toInt() and 255) == 255 && (bytes[1].toInt() and 255) == 216 && (bytes[2].toInt() and 255) == 255) return "image/jpeg"
        if (count >= 8 && (bytes[0].toInt() and 255) == 137 && ascii(1, 3) == "PNG") return "image/png"
        if (count >= 6 && ascii(0, 6) in listOf("GIF87a", "GIF89a")) return "image/gif"
        if (count >= 12 && ascii(0, 4) == "RIFF" && ascii(8, 4) == "WEBP") return "image/webp"
        if (count >= 12 && ascii(4, 4) == "ftyp") return when (ascii(8, 4)) {
            "heic", "heix", "hevc", "hevx", "mif1", "msf1" -> "image/heic"
            "avif", "avis" -> "image/avif"
            "qt  " -> "video/quicktime"
            else -> "video/mp4"
        }
        return null
    }

    private fun allocateCode(request: Pending): Int? {
        repeat(REQUEST_END - REQUEST_START + 1) {
            val code = nextCode.updateAndGet { if (it >= REQUEST_END) REQUEST_START else it + 1 }
            if (pending.putIfAbsent(code, request) == null) return code
        }
        request.activity.get()?.runOnUiThread {
            if (!closed && !request.cancelled.get()) FriendDirectDialogs.guard("相册请求过多") { request.callback(null) }
        }
        return null
    }

    companion object {
        private const val REQUEST_START = 0x7A10
        private const val REQUEST_END = 0x7AFF
        private const val MAX_IMAGE_BYTES = 32L * 1024 * 1024
        private const val MAX_VIDEO_BYTES = 200L * 1024 * 1024
        private const val MAX_CACHE_BYTES = 512L * 1024 * 1024
        private const val MAX_CACHE_FILES = 128
        private val cacheLock = Any()
        private val nextCode = AtomicInteger(REQUEST_START)
    }
}
