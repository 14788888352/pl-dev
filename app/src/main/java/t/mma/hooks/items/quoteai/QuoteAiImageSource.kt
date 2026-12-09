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

/** Incoming images prefer usable decoded cache; outgoing images retain original-only policy. */
internal object QuoteAiImageSource {
    private const val LIMIT = 20L * 1024 * 1024

    fun prepare(
        message: WeChatMessage,
        directory: File,
        onProgress: (String) -> Unit = {},
        quotedImageContent: String = ""
    ): File = if (message.isIncoming()) prepareReceived(message, directory, onProgress, quotedImageContent)
        else preparePrimary(message, directory, onProgress, quotedImageContent)

    private data class Variant(val url: String, val key: String, val type: Int, val length: Long, val label: String)
    private class Download(val variant: Variant, val target: File) {
        val completed = CountDownLatch(1)
        val succeeded = AtomicBoolean(false)
        val error = java.util.concurrent.atomic.AtomicReference("")
        var checked = false
    }

    /** Native HD, explicit normal and independent CDN variants share a single deadline. */
    private fun prepareReceived(
        message: WeChatMessage,
        directory: File,
        onProgress: (String) -> Unit,
        quotedImageContent: String
    ): File {
        checkInterrupted()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
        fun checkActive() {
            checkInterrupted()
            if (deadline - System.nanoTime() <= 0) throw IOException("引用图片下载超时，请重试")
        }
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("图片缓存目录创建失败")
        val api = WeChatApis.media()?.images()
        val image = message.getImageMsg(quotedImageContent)
        var info = if (message.msgId > 0) api?.imageDownloadInfoForMessage(message) else null
        var native = if (message.msgId > 0) WeChatApis.database()?.nativeMessageById(message.msgId) else null
        val tokens = LinkedHashSet<String>()
        message.imagePath.trim().takeIf { it.isNotBlank() }?.let(tokens::add)
        listOf(message.content, message.bodyContent(), quotedImageContent).forEach { addImagePathTokens(tokens, it) }
        var tooLarge = false
        fun copy(path: String, length: Long, label: String): File? {
            if (path.isBlank()) return null
            checkActive()
            return try {
                snapshot(File(path), directory, length)?.also { prepared ->
                    try {
                        checkActive()
                        onProgress("已取得引用${label}，继续处理")
                    } catch (error: Throwable) {
                        prepared.delete()
                        throw error
                    }
                }
            } catch (_: ImageTooLargeException) {
                tooLarge = true
                null
            }
        }
        fun cached(): File? {
            checkActive()
            info = if (message.msgId > 0) api?.imageDownloadInfoForMessage(message) else null
            if (native == null && message.msgId > 0) native = WeChatApis.database()?.nativeMessageById(message.msgId)
            val hdLength = image?.bigLength?.toLong()?.takeIf { it > 0 } ?: info?.completeLength(true) ?: 0L
            val normalLength = image?.midLength?.toLong()?.takeIf { it > 0 } ?: info?.completeLength(false) ?: 0L
            val paths = LinkedHashSet<String>()
            native?.let { api?.resolveBestAvailablePath(it) }?.takeIf { it.isNotBlank() }?.let(paths::add)
            for (token in tokens) {
                checkActive()
                val direct = File(token)
                if (direct.isAbsolute && direct.isFile) paths.add(direct.absolutePath)
                api?.resolveReadableImagePath(token)?.takeIf { it.isNotBlank() }?.let(paths::add)
            }
            // Resolve every quality branch before choosing a cache: a generic preview must
            // not beat an already available exact-length HD or normal token.
            for (token in tokens) {
                checkActive()
                api?.resolveOriginalPathToken(token)?.takeIf { it.isNotBlank() }?.let(paths::add)
                checkActive()
                api?.resolveImagePathToken(token, false)?.takeIf { it.isNotBlank() }?.let(paths::add)
                checkActive()
                api?.resolvePathToken(token)?.takeIf { it.isNotBlank() }?.let(paths::add)
            }
            if (hdLength in 1..LIMIT) {
                for (path in paths) copy(path, hdLength, "高清原图")?.let { return it }
            }
            if (normalLength in 1..LIMIT) {
                for (path in paths) copy(path, normalLength, "接收图片")?.let { return it }
            }
            // Unknown lengths, stale HD parents and partial database rows must not discard an
            // independently stable, decodable received cache. Never advertise this as verified HD.
            for (path in paths) copy(path, 0L, "缓存图片（清晰度以缓存为准）")?.let { return it }
            return null
        }
        cached()?.let { return it }
        checkActive()
        if (api == null) throw IOException("图片接口未就绪，请稍后重试")
        val downloads = ArrayList<Download>()
        val closed = AtomicBoolean(false)
        val pause = CountDownLatch(1)
        var nativeStarted = false
        var failure = "引用图片缓存与下载信息未就绪，请重试"
        fun submitNative(original: Boolean): Boolean {
            checkActive()
            return try {
                val submitted = if (original) api.downloadForMessage(message, true) else api.downloadNormalForMessage(message)
                checkActive()
                submitted
            } catch (error: Exception) {
                if (error is InterruptedIOException) throw error
                checkActive()
                false
            }
        }
        fun finished(allowPreview: Boolean = true): File? {
            checkActive()
            for (download in downloads) {
                if (!allowPreview && download.variant.type == 3) continue
                if (download.checked || download.completed.count != 0L) continue
                download.checked = true
                if (download.succeeded.get()) {
                    // Known wire lengths stay strict: a wrong CDN variant is not relabelled as
                    // unknown-length data. Only cache fallback deliberately lacks that proof.
                    copy(download.target.absolutePath, download.variant.length, download.variant.label)?.let { return it }
                }
                failure = download.error.get().ifBlank { "引用${download.variant.label}长度或内容校验失败，请重试" }
            }
            return null
        }
        try {
            onProgress("正在自动下载引用图片，同时尝试原图与普通接收图片")
            if (message.msgId > 0 && message.msgSvrId > 0 && api.canDownloadForMessage()) {
                val hdAvailable = (image?.bigLength ?: 0) > 0 || !image?.bigImgUrl.isNullOrBlank() || (info?.originalId ?: 0L) > 0
                if (hdAvailable && (image?.bigLength?.toLong() ?: 0L) <= LIMIT) {
                    nativeStarted = submitNative(true)
                    cached()?.let { return it }
                }
                checkActive()
                // The legacy boolean API can silently upgrade normal to HD if a parent exists.
                if ((image?.midLength?.toLong() ?: 0L) <= LIMIT) {
                    nativeStarted = submitNative(false) || nativeStarted
                    cached()?.let { return it }
                }
            }
            val variants = if (image == null) emptyList() else listOf(
                Variant(image.bigImgUrl, image.key, 1, image.bigLength.coerceAtLeast(0).toLong(), "高清原图"),
                Variant(image.midImgUrl, image.key, 2, image.midLength.coerceAtLeast(0).toLong(), "普通接收图片"),
                Variant(image.thumbUrl, image.thumbKey, 3, image.thumbLength.coerceAtLeast(0).toLong(), "缩略图预览")
            )
            if (api.canDownloadCdn()) for (variant in variants.distinctBy { Triple(it.url, it.key, it.type) }) {
                checkActive()
                if (deadline - System.nanoTime() <= 0) throw IOException("引用图片下载超时，请重试")
                if (variant.url.isBlank() || variant.key.isBlank()) continue
                if (variant.length > LIMIT) { tooLarge = true; continue }
                onProgress("正在尝试${variant.label}")
                val download = Download(variant, File.createTempFile("quoted-download-", ".bin", directory))
                downloads.add(download)
                val submitted = api.downloadCdn(image!!.md5, variant.url, variant.key, download.target.absolutePath,
                    variant.type, variant.length.toInt(), object : WeChatImageApi.DownloadCallback {
                        override fun onSuccess(file: File) {
                            if (!closed.get() && file.absolutePath == download.target.absolutePath) download.succeeded.set(true)
                            download.completed.countDown()
                            if (closed.get()) download.target.delete()
                        }
                        override fun onError(message: String) {
                            val code = Regex("errorCode=(-?\\d+)").find(message)?.groupValues?.get(1)
                            download.error.set(if (code != null) "图片CDN下载失败（错误码$code），请重试" else "图片CDN下载失败，请重试")
                            download.completed.countDown()
                            if (closed.get()) download.target.delete()
                        }
                    })
                if (!submitted && download.completed.count != 0L) {
                    download.error.set("图片CDN任务提交失败，请重试")
                    download.completed.countDown()
                }
                finished(allowPreview = false)?.let { return it }
            }
            while (true) {
                checkActive()
                // Completed HD/normal CDN beats a cache preview; a thumbnail CDN must still
                // yield to a now-readable HD/normal cache. No extra quality wait is introduced.
                finished(allowPreview = false)?.let { return it }
                cached()?.let { return it }
                finished()?.let { return it }
                if (!nativeStarted && downloads.all { it.checked }) {
                    if (tooLarge && downloads.isEmpty()) throw ImageTooLargeException()
                    throw IOException(failure)
                }
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) throw IOException("引用图片下载超时，缓存与各规格均未取得可读取图片，请重试")
                await(pause, minOf(remaining, TimeUnit.MILLISECONDS.toNanos(250)), TimeUnit.NANOSECONDS)
            }
        } finally {
            closed.set(true)
            // WeChat owns native cache. Only task-owned CDN targets are removed; late callbacks
            // repeat deletion, including when another variant or the native cache already won.
            downloads.forEach { it.target.delete() }
        }
    }

    private fun preparePrimary(
        message: WeChatMessage,
        directory: File,
        onProgress: (String) -> Unit,
        quotedImageContent: String
    ): File {
        checkInterrupted()
        val api = WeChatApis.media()?.images() ?: throw IOException("原图接口未就绪，请稍后重试")
        val image = message.getImageMsg(quotedImageContent)
        val declaredHd = image?.bigLength?.coerceAtLeast(0)?.toLong() ?: 0L
        val declaredNormal = image?.midLength?.coerceAtLeast(0)?.toLong() ?: 0L
        var info = if (message.msgId > 0) api.imageDownloadInfoForMessage(message) else null
        // Incoming images sent without the original checkbox have a complete normal payload but
        // no HD URL/length/parent. Requesting mode=1 for them cannot manufacture a sender original.
        // Unknown metadata and outgoing sources retain the original-only policy.
        var requireOriginal = !message.isIncoming() || declaredHd > 0 ||
            !image?.bigImgUrl.isNullOrBlank() || (info?.originalId ?: 0L) > 0 ||
            (declaredNormal <= 0 && (info?.normalLength ?: 0L) <= 0)
        fun expectedLength(): Long = if (requireOriginal) declaredHd else
            declaredNormal.takeIf { it > 0 } ?: info?.normalLength?.coerceAtLeast(0) ?: 0L
        if (expectedLength() > LIMIT) throw ImageTooLargeException()
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("原图缓存目录创建失败")
        var native = if (message.msgId > 0) WeChatApis.database()?.nativeMessageById(message.msgId) else null
        val quotedPathTokens = LinkedHashSet<String>()
        addImagePathTokens(quotedPathTokens, message.content)
        addImagePathTokens(quotedPathTokens, message.bodyContent())
        addImagePathTokens(quotedPathTokens, quotedImageContent)
        var normalNoticeShown = false
        fun reportNormal() {
            if (!requireOriginal && !normalNoticeShown) {
                normalNoticeShown = true
                onProgress("发送者未上传原图，正在读取完整接收图片")
            }
        }
        fun nativeSnapshot(): File? {
            checkInterrupted()
            info = if (message.msgId > 0) api.imageDownloadInfoForMessage(message) else null
            // A newly visible HD parent may upgrade quality, never downgrade it during a wait.
            if ((info?.originalId ?: 0L) > 0) requireOriginal = true
            val completeLength = info?.completeLength(requireOriginal) ?: 0L
            val length = expectedLength().takeIf { it > 0 } ?: completeLength
            if (length > LIMIT) throw ImageTooLargeException()
            // A partial normal row is not a completed receive, even if a leftover image decodes.
            if (!requireOriginal && info != null && completeLength <= 0) return null
            if (length <= 0 && !message.isOutgoing()) return null
            if (native == null && message.msgId > 0) native = WeChatApis.database()?.nativeMessageById(message.msgId)
            val path = native?.let(api::resolveBestAvailablePath)
            if (!path.isNullOrBlank()) snapshot(File(path), directory, length)?.let {
                reportNormal(); return it
            }
            // Both best-path and token materialization refresh VFS copies. Exact independent
            // length plus decoding rejects thumbs; the generic thumb/medium resolver stays out.
            if (length > 0) for (token in (listOf(message.imagePath) + quotedPathTokens).filter { it.isNotBlank() }.distinct()) {
                checkInterrupted()
                val direct = File(token)
                if (direct.isAbsolute) snapshot(direct, directory, length)?.let {
                    reportNormal(); return it
                }
                val resolved = if (requireOriginal) api.resolveOriginalPathToken(token)
                    else api.resolveImagePathToken(token, false)
                if (!resolved.isNullOrBlank()) snapshot(File(resolved), directory, length)?.let {
                    reportNormal(); return it
                }
            }
            return null
        }
        nativeSnapshot()?.let { return it }
        if (message.isOutgoing() && message.imagePath.isNotBlank()) {
            val source = File(message.imagePath.trim())
            if (source.isAbsolute) snapshot(source, directory, declaredHd)?.let { return it }
        }

        checkInterrupted()
        // Native cache and the independent CDN share one budget. Normal fileType=2 is used
        // only for the explicitly normal-only receive case; declared HD always uses type=1.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
        reportNormal()
        onProgress(if (requireOriginal) "正在自动下载引用原图" else "正在自动下载完整接收图片")
        val nativeStarted = message.msgId > 0 && message.msgSvrId > 0 && api.canDownloadForMessage() &&
            api.downloadForMessage(message, requireOriginal)
        if (nativeStarted) nativeSnapshot()?.let { return it }
        val completed = CountDownLatch(1)
        val pause = CountDownLatch(1)
        val succeeded = AtomicBoolean(false)
        val closed = AtomicBoolean(false)
        val cdnError = java.util.concurrent.atomic.AtomicReference("")
        var downloaded: File? = null
        var cdnStarted = false
        var cdnChecked = false
        var failure = if (requireOriginal) "原图下载信息未就绪，请稍后重试" else "完整图片下载信息未就绪，请稍后重试"
        val cdnOriginal = requireOriginal
        val cdnUrl = if (cdnOriginal) image?.bigImgUrl.orEmpty() else image?.midImgUrl.orEmpty()
        val cdnLength = expectedLength()
        try {
            checkInterrupted()
            if (cdnUrl.isNotBlank() && !image?.key.isNullOrBlank()) {
                failure = if (cdnOriginal) "原图下载接口未就绪，请稍后重试" else "完整图片下载接口未就绪，请稍后重试"
                if (api.canDownloadCdn()) {
                    val target = File.createTempFile("quoted-download-", ".bin", directory)
                    downloaded = target
                    cdnStarted = api.downloadCdn(image.md5, cdnUrl, image.key, target.absolutePath,
                        if (cdnOriginal) 1 else 2, cdnLength.toInt(),
                        object : WeChatImageApi.DownloadCallback {
                            override fun onSuccess(file: File) {
                                if (!closed.get() && file.absolutePath == target.absolutePath) succeeded.set(true)
                                completed.countDown()
                                if (closed.get()) target.delete()
                            }
                            override fun onError(message: String) {
                                // Surface the native error code, without exposing an arbitrary host
                                // callback string that may contain a CDN identifier or AES key.
                                val code = Regex("errorCode=(-?\\d+)").find(message)?.groupValues?.get(1)
                                val label = if (cdnOriginal) "原图" else "完整图片"
                                cdnError.set(if (code != null) "${label}CDN下载失败（错误码$code），请重试" else "${label}CDN下载失败，请重试")
                                completed.countDown()
                                if (closed.get()) target.delete()
                            }
                        })
                    failure = if (cdnOriginal) "原图下载提交失败，请重试" else "完整图片下载提交失败，请重试"
                }
            }
            while (true) {
                checkInterrupted()
                if (nativeStarted) nativeSnapshot()?.let { return it }
                if (cdnStarted && !cdnChecked && completed.count == 0L) {
                    cdnChecked = true
                    if (succeeded.get() && cdnOriginal == requireOriginal) {
                        snapshot(downloaded!!, directory, cdnLength)?.let { return it }
                    }
                    failure = cdnError.get().ifBlank { "${if (cdnOriginal) "原图" else "完整图片"}缺失或长度/内容校验失败，请重试" }
                }
                if (!nativeStarted && (!cdnStarted || cdnChecked)) throw IOException(failure)
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) {
                    val reason = when {
                        cdnError.get().isNotBlank() -> "${cdnError.get()}；微信缓存仍未完成"
                        nativeStarted && (!cdnStarted || cdnChecked) -> "微信原生${if (requireOriginal) "原图" else "完整图片"}下载超时，缓存仍未完成，请重试"
                        nativeStarted -> "微信原图与CDN下载超时，均未取得完整图片，请重试"
                        else -> "图片CDN下载超时，未收到完成回调，请重试"
                    }
                    throw IOException(reason)
                }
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
            for (match in Regex("\\bimgpath\\s*=\\s*(['\"])(.*?)\\1", RegexOption.IGNORE_CASE).findAll(source)) {
                match.groupValues[2].trim().takeIf { it.isNotBlank() }?.let(target::add)
            }
            for (match in Regex("<imgpath\\b[^>]*>(.*?)</imgpath>",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).findAll(source)) {
                match.groupValues[1].trim().removePrefix("<![CDATA[").removeSuffix("]]>")
                    .trim().takeIf { it.isNotBlank() }?.let(target::add)
            }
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
