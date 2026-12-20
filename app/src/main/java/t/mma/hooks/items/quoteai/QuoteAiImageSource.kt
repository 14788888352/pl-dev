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

/** Prefer verified HD; explicit normal-only receives retain their full bytes and honest quality label. */
internal object QuoteAiImageSource {
    private const val LIMIT = 20L * 1024 * 1024
    private const val MAX_ADMISSION_ATTEMPTS = 3
    private val ADMISSION_RETRY_NANOS = TimeUnit.MILLISECONDS.toNanos(400)
    private val MESSAGE_REFRESH_NANOS = TimeUnit.MILLISECONDS.toNanos(200)

    fun prepare(
        message: WeChatMessage,
        directory: File,
        onProgress: (String) -> Unit = {},
        quotedImageContent: String = "",
        timeoutMillis: Long = 45_000,
        expectedAccount: String = message.selfWxId,
        isActive: () -> Boolean = { true }
    ): File {
        fun checkTaskActive() {
            checkInterrupted()
            if (!isActive()) throw InterruptedIOException("原图读取已取消")
            checkInterrupted()
        }
        checkTaskActive()
        if (expectedAccount.isNotBlank() && message.selfWxId.isNotBlank() && message.selfWxId != expectedAccount) {
            throw IOException("引用图片账号不匹配")
        }
        return if (message.isIncoming()) prepareReceived(message, directory, onProgress, quotedImageContent,
            timeoutMillis, expectedAccount, ::checkTaskActive)
        else preparePrimary(message, directory, onProgress, quotedImageContent, ::checkTaskActive)
    }

    private data class Variant(val url: String, val key: String, val type: Int, val length: Long, val md5: String, val probe: Boolean = false)
    private class Download(val variant: Variant, val target: File) {
        val completed = CountDownLatch(1)
        val succeeded = AtomicBoolean(false)
        val error = java.util.concurrent.atomic.AtomicReference("")
        var checked = false
    }
    private data class Ready(val file: File, val original: Boolean, val width: Int, val height: Int, val label: String = if (original) "高清原图" else "完整接收图")

    /** Separate verified HD from complete normal-only receives; thumbnails never certify either. */
    private fun prepareReceived(
        message: WeChatMessage,
        directory: File,
        onProgress: (String) -> Unit,
        quotedImageContent: String,
        timeoutMillis: Long,
        expectedAccount: String,
        checkTaskActive: () -> Unit
    ): File {
        checkTaskActive()
        require(timeoutMillis in 1..45_000) { "图片读取预算无效" }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        fun expired() = deadline - System.nanoTime() <= 0
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("图片缓存目录创建失败")
        val api = WeChatApis.media()?.images() ?: throw IOException("图片接口未就绪，请稍后重试")
        // Each document owns its URL/AES/length tuple. Field-wise fallback can pair a stored
        // URL with an unrelated quote AES key, even though both documents belong to this message.
        val primary = message.getImageMsg()
        var currentMessage = message
        // Unknown snapshots must never erase a known account. Initially unknown standalone
        // callers may bind once; Runtime supplies its immutable task account from the start.
        var boundAccount = expectedAccount.ifBlank { message.selfWxId }
        var latestImage = primary
        var lastMessageRefresh: Long? = null
        var info: WeChatImageApi.ImageDownloadInfo? = null
        var records: WeChatImageApi.ImageSourceInfo? = null
        val downloads = ArrayList<Download>()
        val submitted = HashMap<Variant, Int>()
        val rejectedUntil = HashMap<Variant, Long>()
        val checkedCache = HashSet<String>()
        val knownOriginalPaths = LinkedHashSet<String>()
        val knownThumbPaths = LinkedHashSet<String>()
        val quotedPathTokens = LinkedHashSet<String>().apply {
            addImagePathTokens(this, message.bodyContent())
            addImagePathTokens(this, quotedImageContent)
        }
        val closed = AtomicBoolean(false)
        val pause = CountDownLatch(1)
        var nativeHdStarted = false
        var hdAttemptKey = emptyList<Long>()
        var hdAttempts = 0
        var nextHdAttempt = 0L
        var nativeNormalStarted = false
        var normalAttemptKey = emptyList<Long>()
        var normalAttempts = 0
        var nextNormalAttempt = 0L
        var hdRequired = false
        var requireOriginal = true
        var tooLarge = false
        var readinessNoticeShown = false
        var failure = "尚未取得引用原图，原图下载信息未就绪，请重试"
        fun eligible(variant: Variant): Boolean = (!requireOriginal || variant.type == 1) &&
            !(hdRequired && variant.probe && variant.length <= 0)
        fun downloadFailures(): String = downloads.filter { it.checked && eligible(it.variant) }
            .map { it.error.get() }.filter { it.isNotBlank() }.distinct().take(2).joinToString("；")
        fun timeoutReason(): String {
            val failures = downloadFailures()
            val nativePending = nativeHdStarted || (!requireOriginal && nativeNormalStarted)
            return when {
                failures.isNotBlank() -> "$failures；${if (nativePending) "微信图片缓存仍未完成" else "其余图片请求等待超时"}"
                nativePending && downloads.any { !it.checked && eligible(it.variant) } -> "微信图片与CDN下载超时，均未取得完整图片，请重试"
                nativePending -> "微信图片下载已提交，缓存仍未完成，等待超时，请重试"
                downloads.any { !it.checked } -> "图片CDN下载超时，未收到完成回调，请重试"
                else -> "引用原图获取超时，请重试"
            }
        }
        fun checkBudget() {
            checkInterrupted()
            if (expired()) throw java.net.SocketTimeoutException(timeoutReason())
        }
        fun checkActive() {
            checkTaskActive()
            checkBudget()
        }
        fun parsed(xml: String): t.mma.hooks.api.model.WeChatImageMsg? = if (xml.isBlank()) null else
            WeChatMessage.fromTransient(message.talker, message.sendTalker(), xml, message.createTime, false, 3, message.msgSvrId).getImageMsg()
        fun hasThirdPartyHd(xml: String): Boolean {
            val decoded = xml.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replace("&apos;", "'").replace("&amp;", "&")
            fun value(name: String) = WeChatMessage.xmlAttr(decoded, name)
                .ifBlank { WeChatMessage.xmlTag(decoded, name) }.trim()
            val length = value("tphdlength")
            return value("tphdurl").isNotBlank() || (length.toLongOrNull()?.let { it > 0 }
                ?: (length.isNotEmpty() && length.all(Char::isDigit) && length.any { it != '0' }))
        }
        val quoted = parsed(quotedImageContent)
        var metadata = listOfNotNull(primary, quoted).distinct()
        fun refresh() {
            checkActive()
            // A received message/ImgInfo row can be published before its CDN XML. Re-read only
            // the selected message, at most once per polling interval, never the current chat.
            val now = System.nanoTime()
            if (message.msgSvrId > 0 && (lastMessageRefresh?.let { now - it >= MESSAGE_REFRESH_NANOS } != false)) {
                lastMessageRefresh = now
                val latest = try {
                    WeChatApis.message().store()?.getMessageBySvrId(message.talker, message.msgSvrId)
                } catch (error: Exception) {
                    if (error is InterruptedIOException) throw error
                    null
                }
                checkActive()
                if (latest != null && latest.isImage() && latest.isIncoming() && latest.msgId > 0 &&
                    latest.talker == message.talker && latest.msgSvrId == message.msgSvrId &&
                    (currentMessage.msgId <= 0 || latest.msgId == currentMessage.msgId) &&
                    (boundAccount.isBlank() || latest.selfWxId == boundAccount)) {
                    if (boundAccount.isBlank()) boundAccount = latest.selfWxId
                    currentMessage = latest
                    latestImage = latest.getImageMsg()
                    quotedPathTokens.clear()
                    addImagePathTokens(quotedPathTokens, message.bodyContent())
                    addImagePathTokens(quotedPathTokens, latest.bodyContent())
                    addImagePathTokens(quotedPathTokens, quotedImageContent)
                }
            }
            if (currentMessage.msgId > 0) {
                checkActive()
                info = api.imageDownloadInfoForMessage(currentMessage)
                checkActive()
                records = api.imageSourceInfoForMessage(currentMessage)
                checkActive()
            }
            metadata = listOfNotNull(primary, latestImage, quoted, parsed(records?.originalMetadata.orEmpty()), parsed(records?.normalMetadata.orEmpty())).distinct()
            hdRequired = hdRequired || metadata.any { it.bigLength > 0 || it.bigImgUrl.isNotBlank() } ||
                (info?.originalId ?: 0L) > 0 || !records?.originalPath.isNullOrBlank() ||
                listOf(message.bodyContent(), currentMessage.bodyContent(), quotedImageContent,
                    records?.originalMetadata.orEmpty(), records?.normalMetadata.orEmpty())
                    .any(::hasThirdPartyHd)
            // Newly discovered HD evidence upgrades this task permanently; an older normal
            // callback can no longer win. Missing/unknown metadata never opts in to normal mode.
            requireOriginal = hdRequired || metadata.none { it.midLength > 0 } && (info?.normalLength ?: 0L) <= 0
            checkActive()
        }
        fun handOff(ready: Ready): File {
            val label = ready.label
            try {
                checkActive()
                onProgress("源图：$label · ${ready.width}×${ready.height} · ${(ready.file.length() + 1023) / 1024}KB")
                checkActive()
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
                val signature = "$original:$path:$length:${source.length()}:${source.lastModified()}"
                if (!checkedCache.add(signature)) return null
            }
            return try {
                // The local byte loop needs interruption/deadline checks, not a userinfo DB
                // lookup per 8 KiB. Validate the task owner immediately before and after it.
                val file = snapshot(source, directory, length, ::checkBudget) ?: return null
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
            fun addReadable(path: String, target: MutableSet<String>, storagePath: Boolean = true) {
                if (path.isBlank()) return
                checkActive()
                val direct = File(path)
                if (direct.isAbsolute && direct.isFile) target.add(direct.absolutePath)
                api.resolveReadableImagePath(path).takeIf { it.isNotBlank() }?.let(target::add)
                checkActive()
                // ImgInfo2 bigImgPath may be a bare image2 key, not a path or thumbnail token.
                if (storagePath) api.resolveImageStoragePath(path).takeIf { it.isNotBlank() }?.let(target::add)
            }
            knownOriginalPaths.clear()
            knownThumbPaths.clear()
            addReadable(records?.originalPath.orEmpty(), knownOriginalPaths)
            originalPaths.addAll(knownOriginalPaths)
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
            // A completed parent certifies only its own original path, never a generic cache.
            for (length in hdLengths) {
                for (path in originalPaths) {
                    copy(path, length, true, cache = true)?.let { return it }
                }
            }
            if (requireOriginal && xmlHdLengths.isEmpty()) return null
            fun thumbnailToken(value: String): Boolean = value.startsWith("THUMBNAIL", ignoreCase = true) ||
                value == records?.thumbPath
            val candidates = LinkedHashSet<String>()
            for (path in listOf(records?.normalPath.orEmpty(), records?.secondaryPath.orEmpty())) {
                if (!thumbnailToken(path)) addReadable(path, candidates)
            }
            for (token in (listOf(currentMessage.imagePath, message.imagePath) + quotedPathTokens).filter { it.isNotBlank() }.distinct()) {
                if (thumbnailToken(token)) continue
                addReadable(token, candidates, storagePath = false)
                checkActive()
                // The branch alone does not certify quality. HD still requires independent
                // hdlength; normal still requires this message's completed row and exact length.
                val path = if (requireOriginal) api.resolveOriginalPathToken(token)
                    else api.resolveImagePathToken(token, false)
                path.takeIf { it.isNotBlank() }?.let(candidates::add)
                checkActive()
            }
            val thumbLengths = (metadata.map { it.thumbLength.toLong() } +
                knownThumbPaths.map { File(it).length() }).filter { it > 0 }.toSet()
            // Some received originals remain on the message's own row before/without reserved1.
            // Normal completion/length is not used to certify HD: independent hdlength is required.
            val completeNormalLength = info?.completeLength(false) ?: 0L
            val lengths = if (requireOriginal) xmlHdLengths else if (completeNormalLength > 0)
                metadata.map { it.midLength.toLong() }.filter { it > 0 }.distinct()
                    .ifEmpty { listOf(completeNormalLength) }.filter { it == completeNormalLength } else emptyList()
            for (length in lengths) {
                if (length in thumbLengths) continue
                for (path in candidates) {
                    copy(path, length, requireOriginal, cache = true)?.let { ready ->
                        if (ready.original) return ready
                        var accepted = false
                        try {
                            refresh()
                            if (!requireOriginal) {
                                accepted = true
                                return ready.copy(label = "完整接收图（当前无独立高清版本）")
                            }
                            return null
                        } finally { if (!accepted) ready.file.delete() }
                    }
                }
            }
            return null
        }
        fun submitNative(original: Boolean): Boolean {
            checkActive()
            return try {
                val value = if (original) api.downloadForMessage(currentMessage, true) else api.downloadNormalForMessage(currentMessage)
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
                if (download.checked) continue
                // A probe submitted before HD metadata appeared is permanently stale.
                // Consume it without accepting its unknown-length payload or keeping it pending.
                if (!eligible(download.variant)) {
                    download.checked = true
                    continue
                }
                if (download.completed.count != 0L) continue
                download.checked = true
                if (requireOriginal && download.variant.type != 1) continue
                if (download.succeeded.get()) {
                    var ready = copy(download.target.absolutePath, download.variant.length, download.variant.type == 1, cache = false)
                    if (ready != null && download.variant.probe && download.variant.length <= 0) {
                        ready = ready.copy(label = "完整尺寸图")
                    }
                    if (ready != null) {
                        var accepted = false
                        try {
                            // Metadata may have changed while the callback/file was decoded.
                            // Revalidate both normal results and unknown-length probes before handoff.
                            if (!ready.original || download.variant.probe && download.variant.length <= 0) refresh()
                            if (eligible(download.variant)) {
                                accepted = true
                                return if (ready.original) ready else
                                    ready.copy(label = "完整接收图（当前无独立高清版本）")
                            }
                        } finally { if (!accepted) ready.file.delete() }
                        continue
                    }
                }
                if (download.error.get().isBlank()) download.error.set("引用图片长度/内容校验失败，请重试")
                failure = download.error.get()
            }
            return null
        }
        fun startCdn() {
            checkActive()
            if (!api.canDownloadCdn()) return
            val explicitHd = metadata.any { it.bigImgUrl.isNotBlank() }
            val variants = metadata.flatMap { image -> buildList {
                if (requireOriginal) {
                    add(Variant(image.bigImgUrl, image.key, 1, image.bigLength.coerceAtLeast(0).toLong(), image.md5))
                    // A fullsize probe is not an ordinary-image fallback. Keep its URL/AES/HD
                    // length within the same document and never invent an original fileid.
                    if (!explicitHd && image.bigImgUrl.isBlank() && image.midImgUrl.isNotBlank() &&
                        (image.bigLength > 0 || !hdRequired)) {
                        add(Variant(image.midImgUrl, image.key, 1, image.bigLength.coerceAtLeast(0).toLong(), image.md5, probe = true))
                    }
                } else if (image.midLength > 0) {
                    add(Variant(image.midImgUrl, image.key, 2, image.midLength.toLong(), image.md5))
                }
            } }.distinct().sortedWith(compareBy<Variant> { it.type }.thenBy { it.probe })
            for (variant in variants) {
                checkActive()
                if (variant.url.isBlank() || variant.key.isBlank()) continue
                val attempts = submitted[variant] ?: 0
                if (attempts >= MAX_ADMISSION_ATTEMPTS || attempts > 0 && variant !in rejectedUntil) continue
                if (rejectedUntil[variant]?.let { it - System.nanoTime() > 0 } == true) continue
                if (variant.length > LIMIT) { tooLarge = true; continue }
                // Bound distinct metadata families, not rejected attempts: each of the eight
                // families retains its own three-attempt admission budget (at most 24 targets).
                if (variant !in submitted && submitted.size >= 8) continue
                onProgress(when {
                    variant.type == 2 -> "正在下载发送者的完整接收图"
                    variant.probe -> "正在通过原图通道获取完整尺寸资源"
                    else -> "正在下载引用高清原图"
                })
                checkActive()
                val download = Download(variant, File.createTempFile("quoted-download-", ".bin", directory))
                downloads.add(download)
                submitted[variant] = attempts + 1
                rejectedUntil.remove(variant)
                checkActive()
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
                if (!accepted && !download.succeeded.get()) {
                    // A missing manager/queue can reject admission before any transfer exists.
                    // Retry only that rejection; accepted errors or invalid payloads are terminal.
                    rejectedUntil[variant] = System.nanoTime() + ADMISSION_RETRY_NANOS
                    if (download.completed.count != 0L) {
                        download.error.set("图片CDN任务提交失败，请重试")
                        download.completed.countDown()
                    }
                }
            }
        }
        try {
            refresh()
            cached()?.let { return handOff(it) }
            while (true) {
                checkActive()
                val cycleOriginal = requireOriginal
                if (currentMessage.msgId > 0 && currentMessage.msgSvrId > 0 && api.canDownloadForMessage()) {
                    val currentId = info?.imageId ?: 0L
                    if (requireOriginal) {
                        val parentId = info?.originalId ?: 0L
                        val key = listOf(currentMessage.msgId, currentId, parentId,
                            if (info?.originalRecordAvailable == true) 1L else 0L)
                        if (!nativeHdStarted && key != hdAttemptKey) {
                            hdAttemptKey = key; hdAttempts = 0; nextHdAttempt = 0L
                        }
                        if (!nativeHdStarted && hdAttempts < MAX_ADMISSION_ATTEMPTS &&
                            (hdAttempts == 0 || nextHdAttempt - System.nanoTime() <= 0)) {
                            hdAttempts++
                            nextHdAttempt = System.nanoTime() + ADMISSION_RETRY_NANOS
                            if (metadata.none { it.bigLength.toLong() > LIMIT }) nativeHdStarted = submitNative(true)
                        }
                    } else {
                        val key = listOf(currentMessage.msgId, currentId)
                        if (!nativeNormalStarted && key != normalAttemptKey) {
                            normalAttemptKey = key; normalAttempts = 0; nextNormalAttempt = 0L
                        }
                        if (!nativeNormalStarted && normalAttempts < MAX_ADMISSION_ATTEMPTS &&
                            (normalAttempts == 0 || nextNormalAttempt - System.nanoTime() <= 0)) {
                            normalAttempts++
                            nextNormalAttempt = System.nanoTime() + ADMISSION_RETRY_NANOS
                            if (metadata.none { it.midLength.toLong() > LIMIT } && (info?.normalLength ?: 0L) <= LIMIT) {
                                onProgress("正在读取发送者的完整接收图")
                                nativeNormalStarted = submitNative(false)
                            }
                        }
                    }
                }
                refresh()
                cached()?.let { return handOff(it) }
                startCdn()
                collect()?.let { return handOff(it) }
                // A native download may have created a new HD parent/path/XML in this round.
                refresh()
                cached()?.let { return handOff(it) }
                if (!cycleOriginal && requireOriginal) continue
                val pending = nativeHdStarted || (!requireOriginal && nativeNormalStarted) ||
                    downloads.any { !it.checked && eligible(it.variant) } ||
                    rejectedUntil.keys.any { eligible(it) && (submitted[it] ?: 0) < MAX_ADMISSION_ATTEMPTS }
                // No queued transfer does not mean a selected received image is unavailable:
                // its row/XML/cache or installer may still be catching up. Keep read-only
                // refreshes within the same deadline, but never hide an actual terminal result.
                val awaitingMetadata = downloads.isEmpty() && !tooLarge && message.msgSvrId > 0
                if (!pending && !awaitingMetadata) {
                    if (tooLarge) throw ImageTooLargeException()
                    throw IOException(failure)
                }
                if (!pending && awaitingMetadata && !readinessNoticeShown) {
                    readinessNoticeShown = true
                    onProgress("等待微信原图信息和缓存就绪")
                }
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) break
                await(pause, minOf(remaining, TimeUnit.MILLISECONDS.toNanos(200)), TimeUnit.NANOSECONDS)
                if (expired()) break
                refresh()
                collect()?.let { return handOff(it) }
            }
            throw IOException(timeoutReason())
        } finally {
            closed.set(true)
            downloads.forEach { it.target.delete() }
        }
    }

    private fun preparePrimary(
        message: WeChatMessage,
        directory: File,
        onProgress: (String) -> Unit,
        quotedImageContent: String,
        checkActive: () -> Unit
    ): File {
        checkActive()
        val api = WeChatApis.media()?.images() ?: throw IOException("原图接口未就绪，请稍后重试")
        val image = message.getImageMsg(quotedImageContent)
        val declaredHd = image?.bigLength?.coerceAtLeast(0)?.toLong() ?: 0L
        val declaredNormal = image?.midLength?.coerceAtLeast(0)?.toLong() ?: 0L
        checkActive()
        var info = if (message.msgId > 0) api.imageDownloadInfoForMessage(message) else null
        checkActive()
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
        checkActive()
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
        fun localSnapshot(source: File, length: Long): File? {
            checkActive()
            val result = snapshot(source, directory, length) ?: return null
            try { checkActive() } catch (error: Throwable) { result.delete(); throw error }
            return result
        }
        fun nativeSnapshot(): File? {
            checkActive()
            info = if (message.msgId > 0) api.imageDownloadInfoForMessage(message) else null
            checkActive()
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
            if (!path.isNullOrBlank()) localSnapshot(File(path), length)?.let {
                reportNormal(); return it
            }
            // Both best-path and token materialization refresh VFS copies. Exact independent
            // length plus decoding rejects thumbs; the generic thumb/medium resolver stays out.
            if (length > 0) for (token in (listOf(message.imagePath) + quotedPathTokens).filter { it.isNotBlank() }.distinct()) {
                checkActive()
                val direct = File(token)
                if (direct.isAbsolute) localSnapshot(direct, length)?.let {
                    reportNormal(); return it
                }
                val resolved = if (requireOriginal) api.resolveOriginalPathToken(token)
                    else api.resolveImagePathToken(token, false)
                if (!resolved.isNullOrBlank()) localSnapshot(File(resolved), length)?.let {
                    reportNormal(); return it
                }
            }
            return null
        }
        nativeSnapshot()?.let { return it }
        if (message.isOutgoing() && message.imagePath.isNotBlank()) {
            val source = File(message.imagePath.trim())
            if (source.isAbsolute) localSnapshot(source, declaredHd)?.let { return it }
        }

        checkActive()
        // Native cache and the independent CDN share one budget. Normal fileType=2 is used
        // only for the explicitly normal-only receive case; declared HD always uses type=1.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
        reportNormal()
        onProgress(if (requireOriginal) "正在自动下载引用原图" else "正在自动下载完整接收图片")
        checkActive()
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
            checkActive()
            if (cdnUrl.isNotBlank() && !image?.key.isNullOrBlank()) {
                failure = if (cdnOriginal) "原图下载接口未就绪，请稍后重试" else "完整图片下载接口未就绪，请稍后重试"
                if (api.canDownloadCdn()) {
                    checkActive()
                    val target = File.createTempFile("quoted-download-", ".bin", directory)
                    downloaded = target
                    checkActive()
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
                checkActive()
                if (nativeStarted) nativeSnapshot()?.let { return it }
                if (cdnStarted && !cdnChecked && completed.count == 0L) {
                    cdnChecked = true
                    if (succeeded.get() && cdnOriginal == requireOriginal) {
                        localSnapshot(downloaded!!, cdnLength)?.let { return it }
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
