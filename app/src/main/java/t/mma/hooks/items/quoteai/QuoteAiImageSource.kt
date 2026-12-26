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

/** Prefer verified HD; label complete normal-only images without claiming they are HD. */
internal object QuoteAiImageSource {
    private const val LIMIT = 20L * 1024 * 1024
    private const val MAX_ADMISSION_ATTEMPTS = 3
    private const val MAX_NATIVE_ADMISSION_ATTEMPTS_TOTAL = 8
    private val ADMISSION_RETRY_NANOS = TimeUnit.MILLISECONDS.toNanos(400)
    private val MESSAGE_REFRESH_NANOS = TimeUnit.MILLISECONDS.toNanos(200)

    fun prepare(
        message: WeChatMessage,
        directory: File,
        onProgress: (String) -> Unit = {},
        quotedImageContent: String = "",
        timeoutMillis: Long = 45_000,
        expectedAccount: String = message.selfWxId,
        allow8080OutgoingStoredPath: Boolean = false,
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
        return prepareImage(message, directory, onProgress, quotedImageContent,
            timeoutMillis, expectedAccount, allow8080OutgoingStoredPath, ::checkTaskActive)
    }

    private data class Variant(val url: String, val key: String, val type: Int, val length: Long, val md5: String, val probe: Boolean = false)
    private class Download(val variant: Variant, val target: File) {
        val completed = CountDownLatch(1)
        val succeeded = AtomicBoolean(false)
        val error = java.util.concurrent.atomic.AtomicReference("")
        var checked = false
    }
    private data class Ready(val file: File, val original: Boolean, val width: Int, val height: Int, val label: String = if (original) "高清原图" else "完整接收图")

    private fun prepareImage(
        message: WeChatMessage,
        directory: File,
        onProgress: (String) -> Unit,
        quotedImageContent: String,
        timeoutMillis: Long,
        expectedAccount: String,
        allow8080OutgoingStoredPath: Boolean,
        checkTaskActive: () -> Unit
    ): File {
        checkTaskActive()
        require(timeoutMillis in 1..45_000) { "图片读取预算无效" }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        fun expired() = deadline - System.nanoTime() <= 0
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("图片缓存目录创建失败")
        val api = WeChatApis.media()?.images() ?: throw IOException("原图接口未就绪，请稍后重试")
        val incoming = message.isIncoming()
        val outgoing = message.isOutgoing()
        // An outgoing quote is only a lookup key, not a local file/URL/AES credential.
        // Even after the real sent message arrives, never merge in paths or XML from the quote.
        val trustedQuote = if (incoming) quotedImageContent else ""
        val trustedInitial = incoming || message.msgId > 0
        // Each document owns its URL/AES/length tuple. Field-wise fallback can pair a stored
        // URL with an unrelated quote AES key, even though both documents belong to this message.
        val primary = if (trustedInitial) message.getImageMsg() else null
        var currentMessage = message
        // Unknown snapshots must never erase a known account. Initially unknown standalone
        // callers may bind once; Runtime supplies its immutable task account from the start.
        var boundAccount = expectedAccount.ifBlank { message.selfWxId }
        var latestImage = primary
        var lastMessageRefresh: Long? = null
        var forcedMessageRefreshMatched = false
        var info: WeChatImageApi.ImageDownloadInfo? = null
        var records: WeChatImageApi.ImageSourceInfo? = null
        val downloads = ArrayList<Download>()
        val submitted = HashMap<Variant, Int>()
        val rejectedUntil = HashMap<Variant, Long>()
        val checkedCache = HashSet<String>()
        val knownOriginalPaths = LinkedHashSet<String>()
        val knownThumbPaths = LinkedHashSet<String>()
        val quotedPathTokens = LinkedHashSet<String>()
        fun refreshReceivedTokens(latest: WeChatMessage? = null) {
            if (!incoming) return
            quotedPathTokens.clear()
            addImagePathTokens(quotedPathTokens, message.bodyContent())
            if (latest != null) addImagePathTokens(quotedPathTokens, latest.bodyContent())
            addImagePathTokens(quotedPathTokens, trustedQuote)
        }
        refreshReceivedTokens()
        val closed = AtomicBoolean(false)
        val pause = CountDownLatch(1)
        var nativeHdStarted = false
        var nativeHdStartedKey: List<Long>? = null
        var hdAttemptKey = emptyList<Long>()
        var hdAttempts = 0
        var nextHdAttempt = 0L
        var nativeNormalStarted = false
        var nativeNormalStartedKey: List<Long>? = null
        var normalAttemptKey = emptyList<Long>()
        var normalAttempts = 0
        var nextNormalAttempt = 0L
        var nativeAdmissionAttemptsTotal = 0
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
        val quoted = parsed(trustedQuote)
        var metadata = listOfNotNull(primary, quoted).distinct()
        fun refresh(forceMessage: Boolean = false) {
            checkActive()
            // A message/ImgInfo row can be published before its CDN XML. Re-read only
            // the selected message, at most once per polling interval, never the current chat.
            val now = System.nanoTime()
            if ((message.msgId > 0 || message.msgSvrId > 0) &&
                (forceMessage || lastMessageRefresh?.let { now - it >= MESSAGE_REFRESH_NANOS } != false)) {
                lastMessageRefresh = now
                val store = try { WeChatApis.message().store() } catch (error: Exception) {
                    if (error is InterruptedIOException) throw error
                    null
                }
                checkActive()
                fun sameSelectedMessage(latest: WeChatMessage?, byLocalId: Boolean): Boolean =
                    latest != null && latest.isImage() && latest.isSend == message.isSend && latest.msgId > 0 &&
                        latest.talker == message.talker &&
                        (if (byLocalId) latest.msgId == message.msgId
                            else currentMessage.msgId <= 0 || latest.msgId == currentMessage.msgId) &&
                        (message.msgSvrId <= 0 || latest.msgSvrId == message.msgSvrId) &&
                        (boundAccount.isBlank() || latest.selfWxId == boundAccount)
                var latest = if (message.msgId > 0) try {
                    store?.getMessageById(message.msgId)
                } catch (error: Exception) {
                    if (error is InterruptedIOException) throw error
                    null
                } else null
                var matchedByLocalId = sameSelectedMessage(latest, byLocalId = true)
                checkActive()
                if (!matchedByLocalId && message.msgSvrId > 0) {
                    latest = try {
                        store?.getMessageBySvrId(message.talker, message.msgSvrId)
                    } catch (error: Exception) {
                        if (error is InterruptedIOException) throw error
                        null
                    }
                    matchedByLocalId = false
                }
                checkActive()
                val selected = latest?.takeIf { sameSelectedMessage(it, byLocalId = matchedByLocalId) }
                if (forceMessage) forcedMessageRefreshMatched = selected != null
                if (selected != null) {
                    if (boundAccount.isBlank()) boundAccount = selected.selfWxId
                    currentMessage = selected
                    latestImage = selected.getImageMsg()
                    refreshReceivedTokens(selected)
                }
            }
            if (currentMessage.msgId > 0) {
                checkActive()
                info = api.imageDownloadInfoForMessage(currentMessage)
                checkActive()
                records = api.imageSourceInfoForMessage(currentMessage)
                checkActive()
                if (allow8080OutgoingStoredPath && outgoing) {
                    // These public APIs read independently. A sent ImgInfo row can be
                    // replaced between them, so don't pair an old totalLen with a new
                    // path. Re-read both snapshots before using local-upload lengths.
                    val firstInfo = info
                    val firstRecords = records
                    val nextInfo = api.imageDownloadInfoForMessage(currentMessage)
                    checkActive()
                    val nextRecords = api.imageSourceInfoForMessage(currentMessage)
                    checkActive()
                    // Even a racing snapshot can reveal an HD version. Losing the
                    // stable path/length pair must never turn that into normal-only.
                    hdRequired = hdRequired || listOf(firstInfo, nextInfo).any { (it?.originalId ?: 0L) > 0 } ||
                        listOfNotNull(firstRecords, nextRecords).any { source ->
                            source.originalPath.isNotBlank() || listOf(source.originalMetadata, source.normalMetadata).any { xml ->
                                parsed(xml)?.let { it.bigLength > 0 || it.bigImgUrl.isNotBlank() } == true || hasThirdPartyHd(xml)
                            }
                        }
                    val sameInfo = firstInfo == null && nextInfo == null ||
                        firstInfo != null && nextInfo != null && firstInfo.imageId == nextInfo.imageId &&
                        firstInfo.originalId == nextInfo.originalId && firstInfo.normalLength == nextInfo.normalLength &&
                        firstInfo.originalLength == nextInfo.originalLength &&
                        firstInfo.originalRecordAvailable == nextInfo.originalRecordAvailable
                    val sameSources = firstRecords == null && nextRecords == null ||
                        firstRecords != null && nextRecords != null && firstRecords.originalPath == nextRecords.originalPath &&
                        firstRecords.normalPath == nextRecords.normalPath && firstRecords.secondaryPath == nextRecords.secondaryPath &&
                        firstRecords.thumbPath == nextRecords.thumbPath && firstRecords.originalMetadata == nextRecords.originalMetadata &&
                        firstRecords.normalMetadata == nextRecords.normalMetadata
                    info = if (sameInfo && sameSources) nextInfo else null
                    records = if (sameInfo && sameSources) nextRecords else null
                }
            }
            metadata = listOfNotNull(primary, latestImage, quoted, parsed(records?.originalMetadata.orEmpty()), parsed(records?.normalMetadata.orEmpty())).distinct()
            hdRequired = hdRequired || metadata.any { it.bigLength > 0 || it.bigImgUrl.isNotBlank() } ||
                (info?.originalId ?: 0L) > 0 || !records?.originalPath.isNullOrBlank() ||
                listOf(if (trustedInitial) message.bodyContent() else "",
                    if (incoming || currentMessage.msgId > 0) currentMessage.bodyContent() else "", trustedQuote,
                    records?.originalMetadata.orEmpty(), records?.normalMetadata.orEmpty())
                    .any(::hasThirdPartyHd)
            // Newly discovered HD evidence upgrades this task permanently; an older normal
            // callback can no longer win. Missing/unknown metadata never opts in to normal mode.
            requireOriginal = hdRequired || (!incoming && !outgoing) ||
                metadata.none { it.midLength > 0 } && (info?.normalLength ?: 0L) <= 0
            if (outgoing && (metadata.any { it.bigLength.toLong() > LIMIT } ||
                    (info?.originalLength ?: 0L) > LIMIT ||
                    !requireOriginal && (info?.normalLength ?: 0L) > LIMIT)) throw ImageTooLargeException()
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
        fun normalSourceLength(): Long {
            val row = info ?: return 0L
            // 8.0.80 db0.u.g writes the complete local file's totalLen before upload,
            // leaving offset at zero. For this sent row, offset tracks transport;
            // exact local bytes and decode below establish local-file completeness.
            // Received images and other profiles still require completed download state.
            if (allow8080OutgoingStoredPath && outgoing && row.imageId > 0 &&
                row.normalLength > 0 && row.normalOffset in 0..row.normalLength) return row.normalLength
            return row.completeLength(false)
        }
        fun cached(): Ready? {
            checkActive()
            if (!incoming && currentMessage.msgId <= 0) return null
            val sharedNormalPath = allow8080OutgoingStoredPath && outgoing && !requireOriginal &&
                !records?.normalPath.isNullOrBlank() && records?.normalPath == records?.secondaryPath
            fun preview(value: String): Boolean = value.startsWith("THUMBNAIL", ignoreCase = true) ||
                value == records?.thumbPath || outgoing && !sharedNormalPath && value == records?.secondaryPath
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
            var nativeRead = false
            var nativeMessage: Any? = null
            fun selectedNativeMessage(): Any? {
                if (!nativeRead) {
                    nativeRead = true
                    checkActive()
                    val database = WeChatApis.database()
                    nativeMessage = if (allow8080OutgoingStoredPath) {
                        database?.nativeMessageById(currentMessage.talker, currentMessage.msgId)
                    } else database?.nativeMessageById(currentMessage.msgId)
                    checkActive()
                }
                return nativeMessage
            }
            knownOriginalPaths.clear()
            knownThumbPaths.clear()
            val parentPath = records?.originalPath?.takeUnless(::preview).orEmpty()
            addReadable(parentPath, knownOriginalPaths)
            addReadable(records?.thumbPath.orEmpty(), knownThumbPaths)
            if (allow8080OutgoingStoredPath && outgoing && !sharedNormalPath) {
                addReadable(records?.secondaryPath.orEmpty(), knownThumbPaths)
            }
            records?.thumbPath?.takeIf { incoming && it.isNotBlank() }?.let { thumb ->
                checkActive()
                api.resolveOriginalPathToken(thumb).takeIf { it.isNotBlank() }?.let(knownThumbPaths::add)
                checkActive()
                api.resolveImagePathToken(thumb, false).takeIf { it.isNotBlank() }?.let(knownThumbPaths::add)
            }
            val completeParentLength = info?.completeLength(true) ?: 0L
            val xmlHdLengths = metadata.map { it.bigLength.toLong() }.filter { it > 0 }.distinct()
            val hdLengths = (listOf(completeParentLength) + xmlHdLengths).filter { it > 0 }.distinct()
            val thumbLengths = (metadata.map { it.thumbLength.toLong() } +
                knownThumbPaths.map { File(it).length() }).filter { it > 0 }.toSet()
            // A completed parent certifies only its own original path, never a generic cache.
            for (length in hdLengths) {
                if (outgoing && length in thumbLengths) continue
                for (path in knownOriginalPaths) {
                    copy(path, length, true, cache = true)?.let { return it }
                }
            }
            // A bare parent key cannot address 8.0.80's new resource directory. Only after
            // existing parent paths fail validation, retain its identity while explicitly
            // selecting ORIGIN_IMAGE (M2 can fall back to normal). Never invent a length.
            if (allow8080OutgoingStoredPath && outgoing && parentPath.isNotBlank() && hdLengths.isNotEmpty()) {
                val originalInfo = info
                val originalRecords = records
                val owner = currentMessage
                val path = selectedNativeMessage()?.let { api.resolveOriginalImageStoragePath(it, parentPath) }.orEmpty()
                checkActive()
                if (path.isNotBlank() && !preview(path)) for (length in hdLengths) {
                    if (length in thumbLengths) continue
                    copy(path, length, true, cache = true)?.let { ready ->
                        var accepted = false
                        try {
                            // Resolving/materializing/decoding can cross an ImgInfo replacement.
                            // Re-read both public snapshots before handing off a new-directory file.
                            refresh(forceMessage = true)
                            val stableInfo = originalInfo != null && info?.imageId == originalInfo.imageId &&
                                info?.originalId == originalInfo.originalId && info?.normalLength == originalInfo.normalLength &&
                                info?.originalLength == originalInfo.originalLength &&
                                info?.originalRecordAvailable == originalInfo.originalRecordAvailable
                            val stableRecords = originalRecords != null && records?.originalPath == originalRecords.originalPath &&
                                records?.normalPath == originalRecords.normalPath && records?.secondaryPath == originalRecords.secondaryPath &&
                                records?.thumbPath == originalRecords.thumbPath && records?.originalMetadata == originalRecords.originalMetadata &&
                                records?.normalMetadata == originalRecords.normalMetadata
                            val stableOwner = currentMessage.msgId == owner.msgId && currentMessage.msgSvrId == owner.msgSvrId &&
                                currentMessage.talker == owner.talker && currentMessage.selfWxId == owner.selfWxId &&
                                currentMessage.type == owner.type && currentMessage.isSend == owner.isSend &&
                                currentMessage.createTime == owner.createTime && currentMessage.imagePath == owner.imagePath &&
                                forcedMessageRefreshMatched &&
                                currentMessage.bodyContent() == owner.bodyContent()
                            val stillCertified = info?.completeLength(true) == length || metadata.any { it.bigLength.toLong() == length }
                            if (stableInfo && stableRecords && stableOwner && stillCertified) {
                                accepted = true
                                return ready
                            }
                            checkedCache.clear()
                            return null
                        } finally { if (!accepted) ready.file.delete() }
                    }
                }
            }
            // 8.0.80's M2 may fall back from a missing original to this message's normal
            // image. Parent completion/length certifies only knownOriginalPaths above,
            // never a generic native or message path, even if encoded lengths coincide.
            if (requireOriginal && xmlHdLengths.isEmpty() && (!outgoing ||
                    allow8080OutgoingStoredPath || completeParentLength <= 0 ||
                    !records?.originalPath.isNullOrBlank())) return null
            val completeNormalLength = normalSourceLength()
            if (outgoing && !requireOriginal && (completeNormalLength <= 0 || completeNormalLength in thumbLengths ||
                    metadata.any { it.midLength > 0 && it.midLength.toLong() != completeNormalLength })) return null
            val candidates = LinkedHashSet<String>()
            // 8.0.80 send preparation can write the exact same filename to bigImgPath
            // and midImgPath. Only that same-row equality removes preview exclusion
            // in normal mode; an independent secondary path is still not a candidate.
            for (path in listOfNotNull(records?.normalPath, records?.secondaryPath?.takeIf { incoming })) {
                if (!preview(path)) addReadable(path, candidates)
            }
            if (outgoing) {
                // getBigPicPath may legitimately return the sent normal image. It is a path
                // candidate only; independent exact HD or normal-row length is required below.
                checkActive()
                val native = selectedNativeMessage()
                checkActive()
                val best = native?.let(api::resolveBestAvailablePath).orEmpty()
                if (best.isNotBlank() && !preview(best)) {
                    // Preserve the legacy-profile native parent fallback. The exact 8080
                    // profile requires parent-specific path identity or independent XML.
                    if (!allow8080OutgoingStoredPath && requireOriginal && xmlHdLengths.isEmpty() && best !in candidates &&
                        completeParentLength !in thumbLengths) {
                        return copy(best, completeParentLength, true, cache = true)
                    }
                    candidates.add(best)
                }
                if (requireOriginal && xmlHdLengths.isEmpty()) return null
            }
            val messagePaths = when {
                incoming -> listOf(currentMessage.imagePath, message.imagePath) + quotedPathTokens
                // A real sent row may retain its only readable normal file here, while
                // legacy image2 resolution and getBigPicPath both miss it. It remains a
                // candidate: use the bound normal-row length below, never its own size.
                outgoing && (requireOriginal || allow8080OutgoingStoredPath) -> listOf(currentMessage.imagePath)
                else -> emptyList()
            }
            val messageCandidates = LinkedHashSet<String>()
            for (token in messagePaths.filter { it.isNotBlank() }.distinct()) {
                if (preview(token)) continue
                addReadable(token, messageCandidates, storagePath = false)
                checkActive()
                // The branch alone does not certify quality. HD still requires independent
                // hdlength; normal still requires this message's independently stored length.
                val path = if (requireOriginal) api.resolveOriginalPathToken(token)
                    else api.resolveImagePathToken(token, false)
                path.takeIf { it.isNotBlank() && !preview(it) }?.let(messageCandidates::add)
                checkActive()
            }
            candidates.addAll(messageCandidates)
            // Some received originals remain on the message's own row before/without reserved1.
            // Normal completion/length is not used to certify HD: independent hdlength is required.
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
                            val rowId = info?.imageId
                            val rowPath = records?.normalPath
                            val thumbPath = records?.thumbPath
                            val secondaryPath = records?.secondaryPath
                            val messagePath = currentMessage.imagePath
                            refresh()
                            val stable = !outgoing || (info?.imageId == rowId && normalSourceLength() == length &&
                                records?.normalPath == rowPath && records?.thumbPath == thumbPath &&
                                (!allow8080OutgoingStoredPath || records?.secondaryPath == secondaryPath &&
                                    currentMessage.imagePath == messagePath) &&
                                metadata.none { it.thumbLength.toLong() == length || it.midLength > 0 && it.midLength.toLong() != length })
                            if (!requireOriginal && stable) {
                                accepted = true
                                return ready.copy(label = if (outgoing) "完整发送图（当前无独立高清版本）"
                                    else "完整接收图（当前无独立高清版本）")
                            }
                            if (!requireOriginal) checkedCache.clear()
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
                val thumbnail = outgoing && metadata.any { it.thumbUrl == download.variant.url ||
                    it.thumbLength > 0 && it.thumbLength.toLong() == download.target.length() }
                if (download.succeeded.get() && !thumbnail) {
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
            if (!incoming && (currentMessage.msgId <= 0 || !requireOriginal)) return
            if (!api.canDownloadCdn()) return
            val explicitHd = metadata.any { it.bigImgUrl.isNotBlank() }
            val variants = metadata.flatMap { image -> buildList {
                if (requireOriginal) {
                    add(Variant(image.bigImgUrl, image.key, 1, image.bigLength.coerceAtLeast(0).toLong(), image.md5))
                    // A fullsize probe is not an ordinary-image fallback. Keep its URL/AES/HD
                    // length within the same document and never invent an original fileid.
                    if (incoming && !explicitHd && image.bigImgUrl.isBlank() && image.midImgUrl.isNotBlank() &&
                        (image.bigLength > 0 || !hdRequired)) {
                        add(Variant(image.midImgUrl, image.key, 1, image.bigLength.coerceAtLeast(0).toLong(), image.md5, probe = true))
                    }
                } else if (image.midLength > 0) {
                    add(Variant(image.midImgUrl, image.key, 2, image.midLength.toLong(), image.md5))
                }
            } }.distinct().sortedWith(compareBy<Variant> { it.type }.thenBy { it.probe })
            // The same sent HD transfer may be described by message and ImgInfo XML with
            // different or late MD5/length fields. Prefer a complete tuple, never splice
            // documents, and keep the original admission budget for that URL/key pair.
            val candidates = if (outgoing) variants.sortedBy { it.length <= 0 }.distinctBy { it.url to it.key } else variants
            for (candidate in candidates) {
                checkActive()
                if (candidate.url.isBlank() || candidate.key.isBlank()) continue
                if (outgoing && metadata.any { it.thumbUrl == candidate.url }) continue
                val variant = if (outgoing) submitted.keys.firstOrNull { it.url == candidate.url && it.key == candidate.key }
                    ?: candidate else candidate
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
                val currentHdKey = listOf(currentMessage.msgId, info?.imageId ?: 0L, info?.originalId ?: 0L,
                    if (info?.originalRecordAvailable == true) 1L else 0L)
                if (nativeHdStarted && nativeHdStartedKey != currentHdKey) nativeHdStarted = false
                val nativeWasStarted = nativeHdStarted
                if (currentMessage.msgId > 0 && (outgoing || currentMessage.msgSvrId > 0) &&
                    (incoming || requireOriginal && info?.originalRecordAvailable == true) && api.canDownloadForMessage()) {
                    val currentId = info?.imageId ?: 0L
                    if (requireOriginal) {
                        val parentId = info?.originalId ?: 0L
                        val key = listOf(currentMessage.msgId, currentId, parentId,
                            if (info?.originalRecordAvailable == true) 1L else 0L)
                        // A native admission only belongs to the exact ImgInfo2 row tuple it was
                        // submitted for. WeChat may replace/link the reserved1 parent after the
                        // first accepted scene; keep waiting on that scene only while its key is
                        // still current, otherwise admit the newly selected original row.
                        if (nativeHdStarted && nativeHdStartedKey != key) nativeHdStarted = false
                        if (!nativeHdStarted && key != hdAttemptKey) {
                            hdAttemptKey = key; hdAttempts = 0; nextHdAttempt = 0L
                        }
                        if (!nativeHdStarted && hdAttempts < MAX_ADMISSION_ATTEMPTS &&
                            nativeAdmissionAttemptsTotal < MAX_NATIVE_ADMISSION_ATTEMPTS_TOTAL &&
                            (hdAttempts == 0 || nextHdAttempt - System.nanoTime() <= 0)) {
                            hdAttempts++
                            nextHdAttempt = System.nanoTime() + ADMISSION_RETRY_NANOS
                            if (metadata.none { it.bigLength.toLong() > LIMIT }) {
                                if (outgoing) onProgress("正在自动下载引用原图")
                                nativeAdmissionAttemptsTotal++
                                nativeHdStarted = submitNative(true)
                                if (nativeHdStarted) nativeHdStartedKey = key
                            }
                        }
                    } else if (incoming) {
                        val key = listOf(currentMessage.msgId, currentId)
                        if (nativeNormalStarted && nativeNormalStartedKey != key) nativeNormalStarted = false
                        if (!nativeNormalStarted && key != normalAttemptKey) {
                            normalAttemptKey = key; normalAttempts = 0; nextNormalAttempt = 0L
                        }
                        if (!nativeNormalStarted && normalAttempts < MAX_ADMISSION_ATTEMPTS &&
                            nativeAdmissionAttemptsTotal < MAX_NATIVE_ADMISSION_ATTEMPTS_TOTAL &&
                            (normalAttempts == 0 || nextNormalAttempt - System.nanoTime() <= 0)) {
                            normalAttempts++
                            nextNormalAttempt = System.nanoTime() + ADMISSION_RETRY_NANOS
                            if (metadata.none { it.midLength.toLong() > LIMIT } && (info?.normalLength ?: 0L) <= LIMIT) {
                                onProgress("正在读取发送者的完整接收图")
                                nativeAdmissionAttemptsTotal++
                                nativeNormalStarted = submitNative(false)
                                if (nativeNormalStarted) nativeNormalStartedKey = key
                            }
                        }
                    }
                }
                if (incoming || nativeHdStarted && !nativeWasStarted) {
                    refresh()
                    cached()?.let { return handOff(it) }
                }
                val previousDownloads = downloads.size
                startCdn()
                collect()?.let { return handOff(it) }
                // Check for a synchronous local winner on admission. In subsequent sent-image
                // polls one cache/row read per interval is enough, even with a pending transfer.
                if (incoming || downloads.size != previousDownloads) {
                    refresh()
                    cached()?.let { return handOff(it) }
                }
                if (!cycleOriginal && requireOriginal) continue
                val pending = nativeHdStarted || (!requireOriginal && nativeNormalStarted) ||
                    downloads.any { !it.checked && eligible(it.variant) } ||
                    rejectedUntil.keys.any { eligible(it) && (submitted[it] ?: 0) < MAX_ADMISSION_ATTEMPTS }
                // No queued transfer does not mean a selected image is unavailable:
                // its row/XML/cache or installer may still be catching up. Keep read-only
                // refreshes within the same deadline, but never hide an actual terminal result.
                val awaitingMetadata = downloads.isEmpty() && !tooLarge &&
                    (currentMessage.msgSvrId > 0 || outgoing && currentMessage.msgId > 0)
                if (!pending && !awaitingMetadata) {
                    if (tooLarge) throw ImageTooLargeException()
                    throw IOException(if (!incoming && !failure.contains("原图")) "原图：$failure" else failure)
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
                if (!incoming) cached()?.let { return handOff(it) }
                collect()?.let { return handOff(it) }
            }
            throw IOException(timeoutReason())
        } finally {
            closed.set(true)
            downloads.forEach { it.target.delete() }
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
