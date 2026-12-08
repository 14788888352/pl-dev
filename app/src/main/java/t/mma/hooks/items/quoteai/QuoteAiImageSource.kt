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

/** Uses only complete originals/HD parents; a cached medium image is never a download result. */
internal object QuoteAiImageSource {
    private const val LIMIT = 20L * 1024 * 1024

    fun prepare(
        message: WeChatMessage,
        directory: File,
        onProgress: (String) -> Unit = {},
        quotedImageContent: String = ""
    ): File {
        checkInterrupted()
        val api = WeChatApis.media()?.images() ?: throw IOException("原图接口未就绪，请稍后重试")
        val image = message.getImageMsg()
        val expectedLength = image?.bigLength?.coerceAtLeast(0)?.toLong() ?: 0L
        if (expectedLength > LIMIT) throw ImageTooLargeException()
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("原图缓存目录创建失败")
        var native = if (message.msgId > 0) WeChatApis.database()?.nativeMessageById(message.msgId) else null
        var verifiedOriginalLength = expectedLength
        fun nativeSnapshot(): File? {
            checkInterrupted()
            val completeLength = if (message.msgId > 0) api.originalLengthForMessage(message) else 0L
            if (completeLength > LIMIT) throw ImageTooLargeException()
            if (completeLength > 0 && verifiedOriginalLength <= 0) verifiedOriginalLength = completeLength
            // XML hdlength can prove an already complete file even while HD metadata is absent/stale.
            // Without it, only a completed HD parent (or an outgoing source) certifies the image.
            if (expectedLength <= 0 && completeLength <= 0 && !message.isOutgoing()) return null
            val length = if (expectedLength > 0) expectedLength else completeLength
            if (native == null && message.msgId > 0) native = WeChatApis.database()?.nativeMessageById(message.msgId)
            val path = native?.let(api::resolveBestAvailablePath)
            if (!path.isNullOrBlank()) snapshot(File(path), directory, length)?.let { return it }
            // Resolve tokens only with an independent exact original length. The generic token
            // resolver can choose thumbnails/medium files and is deliberately excluded here.
            if (expectedLength > 0 && message.imagePath.isNotBlank()) {
                val source = File(message.imagePath)
                if (source.isAbsolute) snapshot(source, directory, expectedLength)?.let { return it }
                val original = api.resolveOriginalPathToken(message.imagePath)
                if (!original.isNullOrBlank()) {
                    // A VFS refresh may complete the same materialized path between these probes.
                    snapshot(File(original), directory, expectedLength)?.let { return it }
                }
            }
            return null
        }
        nativeSnapshot()?.let { return it }
        // Reuse exact-length local files named by the message or quoted XML before starting a download.
        // Incoming image paths are accepted only when XML/native metadata proves the full image length.
        if (message.isOutgoing() && message.imagePath.isNotBlank()) {
            val source = File(message.imagePath.trim())
            if (source.isAbsolute) snapshot(source, directory, expectedLength)?.let { return it }
        }
        val quotedPathTokens = LinkedHashSet<String>()
        addImagePathTokens(quotedPathTokens, message.content)
        addImagePathTokens(quotedPathTokens, message.bodyContent())
        addImagePathTokens(quotedPathTokens, quotedImageContent)
        val quotedOriginalLength = verifiedOriginalLength
        if (quotedOriginalLength > 0) for (token in quotedPathTokens) {
            checkInterrupted()
            val direct = File(token)
            if (direct.isAbsolute) snapshot(direct, directory, quotedOriginalLength)?.let { return it }
            val resolved = api.resolveOriginalPathToken(token).takeIf { it.isNotBlank() }
            if (resolved != null) snapshot(File(resolved), directory, quotedOriginalLength)?.let { return it }
        }

        checkInterrupted()
        // Both native cache and the independent original CDN share one budget. A stuck native
        // scene must not postpone a perfectly usable CDN by another 45 seconds.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
        onProgress("正在自动下载引用原图")
        val nativeStarted = message.msgId > 0 && message.msgSvrId > 0 && api.canDownloadForMessage() &&
            api.downloadForMessage(message)
        if (nativeStarted) nativeSnapshot()?.let { return it }
        val completed = CountDownLatch(1)
        val pause = CountDownLatch(1)
        val succeeded = AtomicBoolean(false)
        val closed = AtomicBoolean(false)
        var downloaded: File? = null
        var cdnStarted = false
        var cdnChecked = false
        var failure = "原图下载信息未就绪，请稍后重试"
        try {
            checkInterrupted()
            if (image != null && image.bigImgUrl.isNotBlank() && image.key.isNotBlank()) {
                failure = "原图下载接口未就绪，请稍后重试"
                if (api.canDownloadCdn()) {
                    val target = File.createTempFile("quoted-download-", ".bin", directory)
                    downloaded = target
                    cdnStarted = api.downloadCdn(image.md5, image.bigImgUrl, image.key, target.absolutePath,
                        1, image.bigLength.coerceAtLeast(0),
                        object : WeChatImageApi.DownloadCallback {
                            override fun onSuccess(file: File) {
                                if (!closed.get() && file.absolutePath == target.absolutePath) succeeded.set(true)
                                completed.countDown()
                                if (closed.get()) target.delete()
                            }
                            override fun onError(message: String) {
                                completed.countDown()
                                if (closed.get()) target.delete()
                            }
                        })
                    failure = "原图下载提交失败，请重试"
                }
            }
            while (true) {
                checkInterrupted()
                if (cdnStarted && !cdnChecked && completed.count == 0L) {
                    cdnChecked = true
                    if (succeeded.get()) snapshot(downloaded!!, directory, expectedLength)?.let { return it }
                    failure = "原图缺失或不完整，请重试"
                }
                if (nativeStarted) nativeSnapshot()?.let { return it }
                if (!nativeStarted && (!cdnStarted || cdnChecked)) throw IOException(failure)
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) throw IOException("原图自动下载超时，请重试")
                await(if (cdnStarted && !cdnChecked) completed else pause,
                    minOf(remaining, TimeUnit.MILLISECONDS.toNanos(250)), TimeUnit.NANOSECONDS)
            }
        } finally {
            closed.set(true)
            // Native scenes own WeChat's cache. Only our CDN file/snapshot belongs to this task;
            // a late CDN callback also removes its output after cancellation, timeout or native win.
            downloaded?.delete()
        }
    }

    private fun addImagePathTokens(target: MutableSet<String>, xml: String) {
        if (xml.isBlank()) return
        val unescaped = xml.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
            .replace("&apos;", "'").replace("&amp;", "&")
        for (source in listOf(xml, unescaped)) {
            WeChatMessage.xmlAttr(source, "imgpath").trim().takeIf { it.isNotBlank() }?.let(target::add)
            WeChatMessage.xmlTag(source, "imgpath").trim().takeIf { it.isNotBlank() }?.let(target::add)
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
        val modified = source.lastModified()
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
            if (total != length || source.length() != length || source.lastModified() != modified ||
                (expectedLength > 0 && total != expectedLength) || !validImage(target)) return null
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
