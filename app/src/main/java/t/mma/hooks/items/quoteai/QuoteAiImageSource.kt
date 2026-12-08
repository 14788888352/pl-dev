package t.mma.hooks.items.quoteai

import android.graphics.BitmapFactory
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.media.WeChatImageApi
import t.mma.hooks.api.model.WeChatMessage
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Uses only the account-aware original/HD image API, never an imgPath thumbnail resolver. */
internal object QuoteAiImageSource {
    private const val LIMIT = 20L * 1024 * 1024

    fun prepare(message: WeChatMessage, directory: File): File {
        checkInterrupted()
        val api = WeChatApis.media()?.images() ?: throw IOException("原图接口未就绪，请先点开原图后重试")
        val image = message.getImageMsg()
        val expectedLength = image?.bigLength?.coerceAtLeast(0)?.toLong() ?: 0L
        if (expectedLength > LIMIT) throw ImageTooLargeException()
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("原图缓存目录创建失败")

        if (message.msgId > 0) {
            checkInterrupted()
            val native = WeChatApis.database()?.nativeMessageById(message.msgId)
            if (native != null) {
                // This API resolves an original or its HD parent, including materialized VFS paths.
                val path = api.resolveBestAvailablePath(native)
                if (!path.isNullOrBlank()) snapshot(File(path), directory, expectedLength)?.let { return it }
            }
        }
        // Only an outgoing message's explicit absolute source is trusted without native resolution.
        // Incoming imgPath tokens and resolvePathToken can point to medium images or thumbnails.
        if (message.isOutgoing() && message.imagePath.isNotBlank()) {
            val source = File(message.imagePath)
            if (source.isAbsolute) snapshot(source, directory, expectedLength)?.let { return it }
        }

        checkInterrupted()
        if (image == null || image.bigImgUrl.isBlank() || image.key.isBlank()) {
            throw IOException("原图未就绪，请先点开原图后重试")
        }
        if (!api.canDownloadCdn()) throw IOException("原图下载未就绪，请先点开原图后重试")
        val downloaded = File.createTempFile("quoted-download-", ".bin", directory)
        val completed = CountDownLatch(1)
        val result = AtomicReference<File?>()
        val closed = AtomicBoolean(false)
        try {
            checkInterrupted()
            val submitted = api.downloadCdn(image.md5, image.bigImgUrl, image.key, downloaded.absolutePath,
                1, image.bigLength.coerceAtLeast(0),
                object : WeChatImageApi.DownloadCallback {
                    override fun onSuccess(file: File) {
                        if (!closed.get()) result.set(file)
                        completed.countDown()
                        if (closed.get()) downloaded.delete()
                    }
                    override fun onError(message: String) {
                        completed.countDown()
                        if (closed.get()) downloaded.delete()
                    }
                })
            if (!submitted) throw IOException("原图下载失败，请先点开原图后重试")
            checkInterrupted()
            val done = try { completed.await(45, TimeUnit.SECONDS) }
            catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("原图读取已取消")
            }
            checkInterrupted()
            if (!done) throw IOException("原图下载超时，请先点开原图后重试")
            return result.get()?.let { snapshot(it, directory, expectedLength) }
                ?: throw IOException("原图缺失或不完整，请先点开原图后重试")
        } finally {
            closed.set(true)
            // A late native callback also cleans this owned download after cancellation/timeout.
            downloaded.delete()
        }
    }

    /** Copy the complete encoded file unchanged; decoding below is validation only. */
    private fun snapshot(source: File, directory: File, expectedLength: Long): File? {
        checkInterrupted()
        if (!source.isFile || !source.canRead()) return null
        val length = source.length()
        if (length <= 0 || (expectedLength > 0 && length != expectedLength)) return null
        if (length > LIMIT) throw ImageTooLargeException()
        val target = File.createTempFile("quoted-image-", ".bin", directory)
        var complete = false
        try {
            var total = 0L
            source.inputStream().use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        checkInterrupted()
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > LIMIT) throw ImageTooLargeException()
                        output.write(buffer, 0, count)
                    }
                }
            }
            checkInterrupted()
            if (total != length || (expectedLength > 0 && total != expectedLength) || !validImage(target)) return null
            complete = true
            return target
        } catch (error: IOException) {
            if (error is InterruptedIOException || error is ImageTooLargeException) throw error
            return null
        } finally {
            if (!complete) target.delete()
        }
    }

    private fun validImage(file: File): Boolean {
        checkInterrupted()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth !in 1..16384 || bounds.outHeight !in 1..16384 ||
            bounds.outWidth.toLong() * bounds.outHeight > 80_000_000L ||
            bounds.outMimeType?.startsWith("image/") != true) return false
        val sample = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (bounds.outWidth / inSampleSize > 512 || bounds.outHeight / inSampleSize > 512) inSampleSize *= 2
        }
        checkInterrupted()
        val decoded = BitmapFactory.decodeFile(file.absolutePath, sample) ?: return false
        decoded.recycle()
        checkInterrupted()
        return true
    }

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("原图读取已取消")
    }

    private class ImageTooLargeException : IOException("引用原图超过20MB")
}
