package t.mma.hooks.items.quoteai

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import android.widget.Toast
import t.mma.utils.HLog
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** A user's save survives dismiss; only the optional panel callback is detached on close. */
internal class QuoteAiAlbum(context: Context, private var onFinished: (() -> Unit)?) : AutoCloseable {
    private val application = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val saved = HashSet<String>()
    private val worker = ThreadPoolExecutor(1, 1, 12, TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(1), { runnable -> Thread(runnable, "Hchat-QuoteAi-Album").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy()).apply { allowCoreThreadTimeOut(true) }
    private var closed = false
    @Volatile var saving = false
        private set

    fun isSaved(file: File?): Boolean = file != null && file.absolutePath in saved

    /** Admission is on the UI thread; file probing, MIME detection and all storage IO are on the worker. */
    fun save(file: File): Boolean {
        if (closed || saving || isSaved(file)) return false
        saving = true
        try {
            worker.execute {
                val result = runCatching { writeImage(application, file) }
                result.exceptionOrNull()?.let { report("保存图片到相册", it) }
                val posted = main.post {
                    saving = false
                    if (result.isSuccess) saved += file.absolutePath
                    val message = when {
                        result.isSuccess -> "已保存到相册"
                        result.exceptionOrNull() is SecurityException -> "保存失败，请在系统设置中开启微信的存储权限后重试"
                        else -> "保存失败，请检查存储空间后重试"
                    }
                    runCatching { Toast.makeText(application, message, Toast.LENGTH_SHORT).show() }
                        .onFailure { report("显示相册保存反馈", it) }
                    onFinished?.invoke()
                }
                if (!posted) saving = false
            }
        } catch (error: RejectedExecutionException) {
            saving = false
            report("启动相册保存", error)
            runCatching { Toast.makeText(application, "保存任务繁忙，请重试", Toast.LENGTH_SHORT).show() }
            return false
        }
        return true
    }

    override fun close() {
        closed = true
        onFinished = null
        // Graceful shutdown keeps an already admitted copy and its application-context feedback alive.
        worker.shutdown()
    }

    companion object {
        private data class ImageFormat(val mime: String, val extension: String)

        /** Save the complete downloaded file, never the sampled bitmap or comparison Canvas. */
        private fun writeImage(context: Context, file: File) {
            require(file.isFile && file.length() > 0L) { "生成图片文件已失效" }
            val format = imageFormat(file)
            val modern = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
            if (!modern && context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                throw SecurityException("微信存储权限未开启")
            }
            val name = "Hchat_AI_${System.currentTimeMillis()}_${UUID.randomUUID()}.${format.extension}"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, format.mime)
            }
            var legacyFile: File? = null
            if (modern) {
                values.put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Hchat")
                values.put(MediaStore.Images.Media.IS_PENDING, 1)
            } else {
                val directory = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Hchat")
                check(directory.isDirectory || directory.mkdirs()) { "相册目录创建失败" }
                legacyFile = File(directory, name)
                values.put(MediaStore.Images.Media.DATA, legacyFile.absolutePath)
            }
            val resolver = context.contentResolver
            var inserted: android.net.Uri? = null
            var published = false
            try {
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw IOException("相册创建失败")
                inserted = uri
                val expected = file.length()
                val copied = file.inputStream().use { input ->
                    val output = resolver.openOutputStream(uri, "w") ?: throw IOException("相册写入失败")
                    output.use { input.copyTo(it) }
                }
                check(copied > 0L && copied == expected) { "图片保存不完整" }
                if (modern) {
                    val ready = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                    check(resolver.update(uri, ready, null, null) == 1) { "相册发布失败" }
                }
                published = true
            } finally {
                if (!published) {
                    inserted?.let { uri -> runCatching { resolver.delete(uri, null, null) }
                        .onFailure { report("清理未完成相册记录", it) } }
                    legacyFile?.let { pending -> runCatching { if (pending.exists()) check(pending.delete()) }
                        .onFailure { report("清理未完成相册文件", it) } }
                }
            }
        }

        private fun imageFormat(file: File): ImageFormat {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { "生成结果不是有效图片" }
            val mime = bounds.outMimeType?.lowercase(Locale.ROOT)?.let {
                when (it) { "image/jpg", "image/pjpeg" -> "image/jpeg"; "image/x-png" -> "image/png"; else -> it }
            } ?: throw IOException("图片格式识别失败")
            require(mime.startsWith("image/")) { "生成结果格式异常" }
            val extension = when (mime) {
                "image/jpeg" -> "jpg"
                "image/png" -> "png"
                "image/webp" -> "webp"
                "image/gif" -> "gif"
                "image/heif" -> "heif"
                "image/heic" -> "heic"
                "image/avif" -> "avif"
                "image/bmp", "image/x-ms-bmp" -> "bmp"
                else -> MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
                    ?.takeIf { it.matches(Regex("[A-Za-z0-9]+")) } ?: throw IOException("图片扩展名识别失败")
            }
            return ImageFormat(mime, extension)
        }

        private fun report(stage: String, error: Throwable) { runCatching { HLog.e("[Hchat:QuoteAi] $stage", error) } }
    }
}
