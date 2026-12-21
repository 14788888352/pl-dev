package t.mma.hooks.items.quoteai

import android.graphics.BitmapFactory
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.model.WeChatMessage
import t.mma.utils.HLog
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException

/** Local, selected-reference-only adapter. It never requests ImgInfo2 downloads for type 47. */
internal object QuoteAiEmojiSource {
    private const val LIMIT = 20L * 1024 * 1024
    private val MD5 = Regex("[0-9a-fA-F]{32}")
    private val PREVIEW = Regex("(?:^|[-_.])(?:thumb(?:nail)?|cover|preview)(?:$|[-_.])", RegexOption.IGNORE_CASE)

    // A transient imgpath is reference metadata, not a trusted local path, even when its
    // basename is the selected MD5. Only a stored sticker row owns a native path.
    private fun storedPath(message: WeChatMessage) = if (message.msgId > 0) message.imagePath.trim() else ""

    /** Menu identity checks and preparation must select exactly the same sticker, without reading a file. */
    fun identity(message: WeChatMessage): String {
        if (!message.isEmoji()) return ""
        val path = storedPath(message)
        if (MD5.matches(path)) return path.lowercase()
        WeChatMessage.currentEmojiMd5(message.bodyContent())?.let { return it }
        if (!readableToken(path)) return ""
        return pathMd5(path) ?: path
    }

    fun prepare(
        message: WeChatMessage,
        directory: File,
        onProgress: (String) -> Unit = {},
        timeoutMillis: Long = 45_000,
        isActive: () -> Boolean = { true }
    ): File {
        require(timeoutMillis in 1L..45_000L) { "表情读取预算无效" }
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        fun guard() {
            active()
            if (!isActive()) throw InterruptedIOException("表情读取已取消")
            if (deadline - System.nanoTime() <= 0L) {
                throw java.net.SocketTimeoutException("原表情下载超时，请重试")
            }
        }
        guard()
        require(message.isEmoji()) { "引用消息不是微信表情" }
        check(directory.isDirectory || directory.mkdirs()) { "表情缓存目录创建失败" }
        val identity = identity(message).ifBlank { throw IOException("引用表情缺少原文件标识，请重新引用表情") }
        val media = WeChatApis.media()
        val api = media?.emojis()
        val selectedName = File(identity).name.substringBefore('.')
        fun sameOriginal(path: String): Boolean {
            if (!readableToken(path)) return false
            // A file named <other-md5>.gif is just as unambiguous as a bare <other-md5>.
            val name = File(path).name.substringBefore('.')
            return !MD5.matches(name) || name.equals(selectedName, true)
        }
        fun checkSize(source: String) {
            val file = File(source)
            if (file.isAbsolute && file.isFile && file.length() > LIMIT) oversized()
        }
        fun decode(source: String): ByteArray? {
            active()
            checkSize(source)
            val bytes = try { api?.decodeData(source) } catch (error: Exception) {
                if (error is InterruptedIOException) throw error
                if (error is InterruptedException) Thread.currentThread().interrupt()
                active()
                HLog.e("[Hchat:QuoteAi] 原表情读取失败，尝试同源图片路径", error)
                null
            }
            active()
            if (bytes != null && bytes.size.toLong() > LIMIT) oversized()
            // WXAM conversion legitimately changes the encoded bytes and therefore their MD5.
            return bytes?.takeIf(::valid)
        }
        fun saveChecked(bytes: ByteArray, label: String): File {
            guard()
            val result = save(bytes, directory, label, onProgress)
            return try {
                guard()
                result
            } catch (error: Throwable) {
                result.delete()
                throw error
            }
        }
        onProgress("正在读取原表情格式")
        guard()
        val resolved = api?.resolvePath(identity).orEmpty()
        guard()
        // decodeData may read either the direct file or resolvePath's result itself.
        if (resolved.isBlank() || sameOriginal(resolved)) {
            if (resolved != identity) checkSize(resolved)
            decode(identity)?.let { return saveChecked(it, "原表情") }
        }

        // A quoted sticker can exist in EmojiInfo while its bytes are still absent.
        // Ask the host's verified EmojiFeatureService helper once, then poll only this
        // MD5 until the same bounded task deadline; no cover/thumb or other sticker is used.
        if (api?.requestDownload(identity) == true) {
            onProgress("正在下载原表情")
            while (true) {
                guard()
                val downloaded = api.resolvePath(identity).orEmpty()
                if (downloaded.isNotBlank() && sameOriginal(downloaded)) {
                    checkSize(downloaded)
                    decode(identity)?.let { return saveChecked(it, "原表情") }
                }
                // Some host builds expose the completed bytes through EmojiInfo's decoder
                // before resolvePath publishes the final filesystem path.
                decode(identity)?.let { return saveChecked(it, "原表情") }
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0L) break
                try {
                    Thread.sleep(minOf(200L, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(remaining).coerceAtLeast(1L)))
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("表情读取已取消")
                }
            }
        }

        // Reuse the existing absolute/VFS image materializer only for the same emoji asset.
        // Never use message covers, thumburl, image2 tokens, guessed CDN/AES, or a different md5.
        onProgress("原表情读取未就绪，尝试同源图片链路")
        guard()
        val candidates = linkedSetOf<String>()
        if (sameOriginal(resolved)) candidates += resolved
        if (readableToken(identity)) candidates += identity
        val path = storedPath(message)
        if (readableToken(path) && pathMd5(path)?.equals(identity, true) == true) candidates += path
        for (candidate in candidates) {
            guard()
            val readable = media?.images()?.resolveReadableImagePath(candidate).orEmpty()
            guard()
            for (token in linkedSetOf(readable, candidate).filter(::sameOriginal)) {
                val file = File(token)
                if (!file.isAbsolute || !file.isFile || !file.canRead()) continue
                val bytes = read(file) ?: continue
                if (valid(bytes)) return saveChecked(bytes, "表情同源图片")
                // A VFS copy or a same-MD5 file outside the native cache may still be WXAM.
                if (token != identity) decode(token)?.let { return saveChecked(it, "原表情") }
            }
        }
        throw IOException("原表情下载未完成，请重试")
    }

    private fun readableToken(path: String): Boolean = path.isNotBlank() &&
        (File(path).isAbsolute || path.startsWith("vfs://", true)) &&
        !File(path).name.contains("thumb", true) &&
        path.split('/', '\\').none { it == ".." || PREVIEW.containsMatchIn(it) }

    /** Trust only a selected stored path whose final basename is exactly one MD5 plus an optional extension. */
    private fun pathMd5(path: String): String? {
        if (!readableToken(path)) return null
        val basename = File(path).name
        val stem = basename.substringBeforeLast('.', basename)
        return stem.takeIf(MD5::matches)?.lowercase()
    }

    private fun read(file: File): ByteArray? {
        active()
        val size = file.length()
        val modified = file.lastModified()
        if (size <= 0) return null
        if (size > LIMIT) oversized()
        return try {
            val bytes = ByteArray(size.toInt())
            file.inputStream().use { input ->
                var offset = 0
                while (offset < bytes.size) {
                    active()
                    val count = input.read(bytes, offset, minOf(8192, bytes.size - offset))
                    if (count <= 0) return null
                    offset += count
                }
                if (input.read() != -1) return null
            }
            active()
            bytes.takeIf { file.length() == size && file.lastModified() == modified }
        } catch (error: IOException) {
            if (error is InterruptedIOException) throw error
            null
        }
    }

    private fun valid(bytes: ByteArray): Boolean {
        active()
        if (bytes.isEmpty()) return false
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..16384 || bounds.outHeight !in 1..16384 ||
            bounds.outWidth.toLong() * bounds.outHeight > 80_000_000L ||
            bounds.outMimeType !in setOf("image/gif", "image/png", "image/jpeg", "image/webp")) return false
        val sample = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (bounds.outWidth / inSampleSize > 512 || bounds.outHeight / inSampleSize > 512) inSampleSize *= 2
        }
        active()
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, sample) ?: return false
        bitmap.recycle()
        active()
        return true
    }

    private fun save(bytes: ByteArray, directory: File, label: String, onProgress: (String) -> Unit): File {
        active()
        val target = File.createTempFile("quoted-emoji-", ".bin", directory)
        var complete = false
        try {
            target.outputStream().use { output ->
                var offset = 0
                while (offset < bytes.size) {
                    active()
                    val count = minOf(8192, bytes.size - offset)
                    output.write(bytes, offset, count)
                    offset += count
                }
            }
            active()
            check(target.length() == bytes.size.toLong()) { "表情缓存写入失败" }
            onProgress("源图：$label · ${(bytes.size + 1023) / 1024}KB")
            active()
            complete = true
            return target
        } finally { if (!complete) target.delete() }
    }

    private fun active() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("表情读取已取消")
    }
    private fun oversized(): Nothing = throw IOException("引用表情超过20MB")
}
