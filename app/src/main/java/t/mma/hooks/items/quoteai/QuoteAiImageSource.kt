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

/** Uses only complete originals/HD parents; a cached medium image is never a download result. */
internal object QuoteAiImageSource {
    private const val LIMIT = 20L * 1024 * 1024

    fun prepare(message: WeChatMessage, directory: File, onProgress: (String) -> Unit = {}): File {
        checkInterrupted()
        val api = WeChatApis.media()?.images() ?: throw IOException("原图接口未就绪，请稍后重试")
        val image = message.getImageMsg()
        val expectedLength = image?.bigLength?.coerceAtLeast(0)?.toLong() ?: 0L
        if (expectedLength > LIMIT) throw ImageTooLargeException()
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("原图缓存目录创建失败")
        val nativeReady = message.msgId > 0 && message.msgSvrId > 0 && api.canDownloadForMessage()
        var native = if (message.msgId > 0) WeChatApis.database()?.nativeMessageById(message.msgId) else null
        fun nativeSnapshot(): File? {
            checkInterrupted()
            val completeLength = if (message.msgId > 0) api.originalLengthForMessage(message) else 0L
            // An incoming cached medium file must not win while the original is still downloading.
            if (nativeReady && completeLength <= 0) return null
            if (expectedLength <= 0 && completeLength <= 0 && !message.isOutgoing()) return null
            if (completeLength > LIMIT) throw ImageTooLargeException()
            if (completeLength > 0 && expectedLength > 0 && completeLength != expectedLength) return null
            if (native == null && message.msgId > 0) native = WeChatApis.database()?.nativeMessageById(message.msgId)
            val path = native?.let(api::resolveBestAvailablePath)
            if (path.isNullOrBlank()) return null
            return snapshot(File(path), directory, if (completeLength > 0) completeLength else expectedLength)
        }
        nativeSnapshot()?.let { return it }
        // Only an outgoing message's explicit absolute source is trusted without native resolution.
        // Incoming imgPath tokens and resolvePathToken can point to medium images or thumbnails.
        if (message.isOutgoing() && message.imagePath.isNotBlank()) {
            val source = File(message.imagePath)
            if (source.isAbsolute) snapshot(source, directory, expectedLength)?.let { return it }
        }

        checkInterrupted()
        if (nativeReady && api.downloadForMessage(message)) {
            onProgress("正在自动下载引用原图")
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
            val pause = CountDownLatch(1)
            while (true) {
                checkInterrupted()
                nativeSnapshot()?.let { return it }
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) break
                await(pause, minOf(remaining, TimeUnit.MILLISECONDS.toNanos(250)), TimeUnit.NANOSECONDS)
            }
            // No invented native-cancel method: admitted downloads belong to WeChat's own cache.
            // If they finish later they are harmless; this task owns only its validated snapshot.
            if (image == null || image.bigImgUrl.isBlank() || image.key.isBlank()) {
                throw IOException("原图自动下载超时，请重试")
            }
            onProgress("原生下载超时，正在尝试原图 CDN")
        } else onProgress("正在自动下载引用原图")

        checkInterrupted()
        if (image == null || image.bigImgUrl.isBlank() || image.key.isBlank()) {
            throw IOException("原图下载信息未就绪，请稍后重试")
        }
        if (!api.canDownloadCdn()) throw IOException("原图下载接口未就绪，请稍后重试")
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
            if (!submitted) throw IOException("原图下载提交失败，请重试")
            checkInterrupted()
            val done = await(completed, 45, TimeUnit.SECONDS)
            checkInterrupted()
            if (!done) throw IOException("原图下载超时，请重试")
            return result.get()?.let { snapshot(it, directory, expectedLength) }
                ?: throw IOException("原图缺失或不完整，请重试")
        } finally {
            closed.set(true)
            // A late native callback also cleans this owned download after cancellation/timeout.
            downloaded.delete()
        }
    }

    private fun await(latch: CountDownLatch, duration: Long, unit: TimeUnit): Boolean = try {
        latch.await(duration, unit)
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        throw InterruptedIOException("原图读取已取消")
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
