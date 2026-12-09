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

/** Use original/FULLSIZE resources for received edits; never upload normal or thumbnail fallbacks. */
internal object QuoteAiImageSource {
    private const val LIMIT = 20L * 1024 * 1024

    fun prepare(
        message: WeChatMessage,
        directory: File,
        onProgress: (String) -> Unit = {},
        quotedImageContent: String = "",
        timeoutMillis: Long = 45_000
    ): File = if (message.isIncoming()) prepareReceived(message, directory, onProgress, quotedImageContent, timeoutMillis)
        else preparePrimary(message, directory, onProgress, quotedImageContent)

    private data class Variant(val url: String, val key: String, val type: Int, val length: Long, val md5: String, val probe: Boolean = false)
    private class Download(val variant: Variant, val target: File) {
        val completed = CountDownLatch(1)
        val succeeded = AtomicBoolean(false)
        val error = java.util.concurrent.atomic.AtomicReference("")
        var checked = false
    }
    private data class Ready(val file: File, val original: Boolean, val width: Int, val height: Int, val label: String = if (original) "高清原图" else "完整接收图")

    /** Received edits use only the HD parent or the native FULLSIZE request. */
    private fun prepareReceived(
        message: WeChatMessage,
        directory: File,
        onProgress: (String) -> Unit,
        quotedImageContent: String,
        timeoutMillis: Long
    ): File {
        checkInterrupted()
        require(timeoutMillis in 1..45_000) { "图片读取预算无效" }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        fun expired() = deadline - System.nanoTime() <= 0
        fun checkActive() {
            checkInterrupted()
            if (expired()) throw java.net.SocketTimeoutException("引用原图获取超时，请重试")
        }
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("图片缓存目录创建失败")
        val api = WeChatApis.media()?.images() ?: throw IOException("图片接口未就绪，请稍后重试")
        val primary = message.getImageMsg(quotedImageContent)
        var info: WeChatImageApi.ImageDownloadInfo? = null
        var records: WeChatImageApi.ImageSourceInfo? = null
        val downloads = ArrayList<Download>()
        val submitted = HashSet<Variant>()
        val checkedCache = HashSet<String>()
        val knownOriginalPaths = LinkedHashSet<String>()
        val knownNormalPaths = LinkedHashSet<String>()
        val knownThumbPaths = LinkedHashSet<String>()
        val closed = AtomicBoolean(false)
        val pause = CountDownLatch(1)
        var nativeHdStarted = false
        var nativeHdAttempted = false
        var hdAttemptImageId = 0L
        var tooLarge = false
        var failure = "尚未取得引用原图，请先在微信打开原图后重试"

        fun parsed(xml: String): t.mma.hooks.api.model.WeChatImageMsg? = if (xml.isBlank()) null else
            WeChatMessage.fromTransient(message.talker, message.sendTalker(), xml, message.createTime, false, 3, message.msgSvrId).getImageMsg()
        var metadata = listOfNotNull(primary)
        fun refresh() {
            checkActive()
            if (message.msgId > 0) {
                info = api.imageDownloadInfoForMessage(message)
                records = api.imageSourceInfoForMessage(message)
            }
            metadata = listOfNotNull(primary, parsed(records?.originalMetadata.orEmpty()), parsed(records?.normalMetadata.orEmpty()))
            checkActive()
        }
        fun handOff(ready: Ready): File {
            val label = ready.label
            try {
                checkInterrupted()
                onProgress("源图：$label · ${ready.width}×${ready.height} · ${(ready.file.length() + 1023) / 1024}KB")
            } catch (error: Throwable) {
                ready.file.delete()
                throw error
            }
            return ready.file
        }
        fun copy(path: String, length: Long, original: Boolean, cache: Boolean): Ready? {
            checkActive()
            if (path.isBlank()) return null
            val source = File(path)
            if (cache) {
                // A stable file is not quality evidence by itself. Every cache candidate has an
                // independent exact length, and a known thumbnail path is never promoted to HD.
                if (length <= 0) return null
                if (path in knownThumbPaths) return null
                if (original && path in knownNormalPaths && path !in knownOriginalPaths) return null
                val signature = "$original:$path:$length:${source.length()}:${source.lastModified()}"
                if (!checkedCache.add(signature)) return null
            }
            return try {
                val file = snapshot(source, directory, length, ::checkActive) ?: return null
                var accepted = false
                try {
                    checkActive()
                    val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(file.absolutePath, dimensions)
                    checkActive()
                    val ready = Ready(file, original, dimensions.outWidth, dimensions.outHeight)
                    accepted = true
                    ready
                } finally { if (!accepted) file.delete() }
            } catch (_: ImageTooLargeException) {
                tooLarge = true
                null
            }
        }
        fun cached(): Ready? {
            checkActive()
            val originalPaths = LinkedHashSet<String>()
            fun addReadable(path: String, target: MutableSet<String>) {
                if (path.isBlank()) return
                checkActive()
                val direct = File(path)
                if (direct.isAbsolute && direct.isFile) target.add(direct.absolutePath)
                api.resolveReadableImagePath(path).takeIf { it.isNotBlank() }?.let(target::add)
                checkActive()
                // ImgInfo2 bigImgPath may be a bare image2 key, not a path or thumbnail token.
                api.resolveImageStoragePath(path).takeIf { it.isNotBlank() }?.let(target::add)
            }
            knownOriginalPaths.clear()
            knownNormalPaths.clear()
            knownThumbPaths.clear()
            addReadable(records?.originalPath.orEmpty(), knownOriginalPaths)
            originalPaths.addAll(knownOriginalPaths)
            addReadable(records?.normalPath.orEmpty(), knownNormalPaths)
            addReadable(records?.thumbPath.orEmpty(), knownThumbPaths)
            records?.thumbPath?.takeIf { it.isNotBlank() }?.let { thumb ->
                checkActive()
                api.resolveOriginalPathToken(thumb).takeIf { it.isNotBlank() }?.let(knownThumbPaths::add)
                checkActive()
                api.resolveImagePathToken(thumb, false).takeIf { it.isNotBlank() }?.let(knownThumbPaths::add)
            }
            val completeParentLength = info?.completeLength(true) ?: 0L
            val xmlHdLengths = metadata.map { it.bigLength.toLong() }.filter { it > 0 }.distinct()
            val hdLengths = (listOf(completeParentLength) + xmlHdLengths).filter { it > 0 }.distinct()
            // Only the HD parent row supplies a local original path. A generic best path/token,
            // received-row path, or matching byte count cannot promote a preview to an original.
            for (length in hdLengths) {
                for (path in originalPaths) {
                    if (path in knownThumbPaths) continue
                    copy(path, length, true, cache = true)?.let { return it }
                }
            }
            return null
        }
        fun submitNative(): Boolean {
            checkActive()
            return try {
                val value = api.downloadForMessage(message, true)
                checkActive()
                value
            } catch (error: Exception) {
                if (error is InterruptedIOException) throw error
                checkActive()
                false
            }
        }
        fun collect(): Ready? {
            checkActive()
            for (download in downloads.sortedBy { it.variant.type }) {
                if (download.checked || download.completed.count != 0L) continue
                download.checked = true
                if (download.succeeded.get()) {
                    var ready = copy(download.target.absolutePath, download.variant.length, download.variant.type == 1, cache = false)
                    if (ready != null && download.variant.probe && download.variant.length <= 0) {
                        ready = ready.copy(label = "完整尺寸图")
                    }
                    if (ready != null) {
                        return ready
                    }
                }
                failure = download.error.get().ifBlank { "引用原图长度/内容校验失败，请重试" }
            }
            return null
        }
        fun startCdn() {
            checkActive()
            if (!api.canDownloadCdn()) return
            val explicitHd = metadata.any { it.bigImgUrl.isNotBlank() && it.key.isNotBlank() }
            val variants = metadata.flatMap { image -> buildList {
                add(Variant(image.bigImgUrl, image.key, 1, image.bigLength.coerceAtLeast(0).toLong(), image.md5))
                // WeChat can store mid/big resources under one CDN fileid. Ask FULLSIZE for the
                // actual received fileid when the separate big URL is absent; never invent a URL.
                // An unknown-length probe is reported as full-size, not as verified sender HD.
                if (!explicitHd && image.bigImgUrl.isBlank() && image.midImgUrl.isNotBlank()) {
                    val hdLength = image.bigLength.toLong().takeIf { it > 0 } ?: info?.completeLength(true) ?: 0L
                    add(Variant(image.midImgUrl, image.key, 1, hdLength, image.md5, probe = true))
                }
            } }.distinct().sortedWith(compareBy<Variant> { it.type }.thenBy { it.probe })
            for (variant in variants) {
                checkActive()
                if (variant.url.isBlank() || variant.key.isBlank() || !submitted.add(variant)) continue
                if (variant.length > LIMIT) { tooLarge = true; continue }
                // Bound refreshed host metadata: never create an unbounded family of CDN tasks.
                if (downloads.size >= 8) continue
                onProgress(if (variant.probe) "正在通过原图通道获取完整尺寸资源" else "正在下载引用高清原图")
                val download = Download(variant, File.createTempFile("quoted-download-", ".bin", directory))
                downloads.add(download)
                val accepted = api.downloadCdn(variant.md5, variant.url, variant.key, download.target.absolutePath,
                    variant.type, variant.length.toInt(), object : WeChatImageApi.DownloadCallback {
                        override fun onSuccess(file: File) {
                            if (!closed.get() && file.absolutePath == download.target.absolutePath) download.succeeded.set(true)
                            download.completed.countDown()
                            if (closed.get()) download.target.delete()
                        }
                        override fun onError(message: String) {
                            val code = Regex("errorCode=(-?\\d+)").find(message)?.groupValues?.get(1)
                            download.error.set(if (code == null) "图片CDN下载失败，请重试" else "图片CDN下载失败（错误码$code），请重试")
                            download.completed.countDown()
                            if (closed.get()) download.target.delete()
                        }
                    })
                if (!accepted && download.completed.count != 0L) {
                    download.error.set("图片CDN任务提交失败，请重试")
                    download.completed.countDown()
                }
            }
        }
        try {
            refresh()
            cached()?.let { return handOff(it) }
            while (true) {
                checkActive()
                if (message.msgId > 0 && message.msgSvrId > 0 && api.canDownloadForMessage()) {
                    val currentId = info?.imageId ?: 0L
                    if (!nativeHdAttempted || (!nativeHdStarted && hdAttemptImageId == 0L && currentId > 0)) {
                        nativeHdAttempted = true
                        hdAttemptImageId = currentId
                        if (metadata.none { it.bigLength.toLong() > LIMIT }) nativeHdStarted = submitNative()
                    }
                }
                refresh()
                cached()?.let { return handOff(it) }
                startCdn()
                collect()?.let { return handOff(it) }
                // A native download may have created a new HD parent/path/XML in this round.
                refresh()
                cached()?.let { return handOff(it) }
                val hdPending = nativeHdStarted || downloads.any { it.variant.type == 1 && !it.checked }
                val pending = hdPending || downloads.any { !it.checked }
                if (!pending) {
                    if (tooLarge) throw ImageTooLargeException()
                    throw IOException(failure)
                }
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) break
                await(pause, minOf(remaining, TimeUnit.MILLISECONDS.toNanos(200)), TimeUnit.NANOSECONDS)
                if (expired()) break
                refresh()
                collect()?.let { return handOff(it) }
            }
            throw IOException("引用原图下载超时，请先在微信打开原图后重试")
        } finally {
            closed.set(true)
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
    private fun snapshot(source: File, directory: File, expectedLength: Long, checkActive: () -> Unit = ::checkInterrupted): File? {
        checkActive()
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
                        checkActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > LIMIT) throw ImageTooLargeException()
                        output.write(buffer, 0, count)
                    }
                }
            }
            checkActive()
            if (total != length || source.length() != length || source.lastModified() != modified ||
                (expectedLength > 0 && total != expectedLength) || !validImage(target, checkActive)) return null
            complete = true
            return target
        } catch (error: IOException) {
            if (error is InterruptedIOException || error is ImageTooLargeException) throw error
            return null
        } finally {
            if (!complete) target.delete()
        }
    }

    private fun validImage(file: File, checkActive: () -> Unit): Boolean {
        checkActive()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth !in 1..16384 || bounds.outHeight !in 1..16384 ||
            bounds.outWidth.toLong() * bounds.outHeight > 80_000_000L ||
            bounds.outMimeType?.startsWith("image/") != true) return false
        val sample = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (bounds.outWidth / inSampleSize > 512 || bounds.outHeight / inSampleSize > 512) inSampleSize *= 2
        }
        checkActive()
        val decoded = BitmapFactory.decodeFile(file.absolutePath, sample) ?: return false
        decoded.recycle()
        checkActive()
        return true
    }

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("原图读取已取消")
    }

    private class ImageTooLargeException : IOException("引用原图超过20MB")
}
