package t.mma.hooks.items.quoteai

import android.graphics.BitmapFactory
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.model.WeChatMessage
import t.mma.utils.HLog
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException

/** Local, selected-reference-only adapter. It never requests ImgInfo2 downloads for type 47. */
internal object QuoteAiEmojiSource {
    private const val LIMIT = 20L * 1024 * 1024
    private val MD5 = Regex("[0-9a-fA-F]{32}")

    /** Menu identity checks and preparation must select exactly the same sticker, without reading a file. */
    fun identity(message: WeChatMessage): String {
        if (!message.isEmoji()) return ""
        val path = message.imagePath.trim()
        // Lock the native message's identity. A failed native decode must not switch to another
        // quote/cover md5, URL, or thumbnail. WXAM-decoded bytes legitimately have a different md5.
        val selectedContent = WeChatMessage.currentMessageXml(message.bodyContent())
            .replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
        val emojiTag = Regex("<emoji\\b[^>]*>", RegexOption.IGNORE_CASE)
            .find(selectedContent)?.value.orEmpty()
        val contentMd5 = WeChatMessage.xmlAttr(emojiTag, "md5").trim().takeIf(MD5::matches).orEmpty()
        return when {
            message.msgId > 0 && MD5.matches(path) -> path
            contentMd5.isNotBlank() -> contentMd5
            message.msgId > 0 && readableToken(path) -> path
            else -> ""
        }
    }

    fun prepare(message: WeChatMessage, directory: File, onProgress: (String) -> Unit = {}): File {
        active()
        require(message.isEmoji()) { "引用消息不是微信表情" }
        check(directory.isDirectory || directory.mkdirs()) { "表情缓存目录创建失败" }
        val path = message.imagePath.trim()
        val identity = identity(message).ifBlank { throw IOException("引用表情缺少原文件标识，请在微信加载原表情后重试") }
        val api = WeChatApis.media()?.emojis()
        val resolved = api?.resolvePath(identity).orEmpty()
        active()
        val nativeFile = resolved.takeIf(::readableToken)?.let(::File)
        if (nativeFile != null && nativeFile.isFile && nativeFile.length() > LIMIT) oversized()
        onProgress("正在读取原表情格式")
        active()
        val decoded = try { api?.decodeData(identity) } catch (error: Exception) {
            if (error is InterruptedIOException) throw error
            active()
            HLog.e("[Hchat:QuoteAi] 原表情读取失败，尝试同源图片路径", error)
            null
        }
        active()
        if (decoded != null && decoded.size.toLong() > LIMIT) oversized()
        if (decoded != null && valid(decoded)) return save(decoded, directory, "原表情", onProgress)

        // Reuse the existing absolute/VFS image materializer only for the same emoji asset.
        // Never use message covers, thumburl, image2 tokens, guessed CDN/AES, or a different md5.
        onProgress("原表情读取未就绪，尝试同源图片链路")
        val candidates = linkedSetOf<String>()
        if (readableToken(resolved)) candidates += resolved
        if (readableToken(identity)) candidates += identity
        if (readableToken(path) && (!MD5.matches(identity) || File(path).name.equals(identity, true))) candidates += path
        for (candidate in candidates) {
            active()
            val readable = WeChatApis.media()?.images()?.resolveReadableImagePath(candidate).orEmpty()
            active()
            for (token in linkedSetOf(readable, candidate).filter(::readableToken)) {
                val file = File(token)
                if (!file.isAbsolute || !file.isFile || !file.canRead()) continue
                val bytes = read(file) ?: continue
                if (valid(bytes)) return save(bytes, directory, "表情同源图片", onProgress)
            }
        }
        throw IOException("原表情及同源图片暂不可读，请在微信加载原表情后重试")
    }

    private fun readableToken(path: String): Boolean = path.isNotBlank() &&
        !File(path).name.contains("thumb", true) &&
        path.split('/', '\\').none { it.equals("thumb", true) || it.equals("thumbnail", true) ||
            it.startsWith("thumb-", true) || it.startsWith("thumbnail-", true) } &&
        (File(path).isAbsolute || path.startsWith("vfs://", true))

    private fun read(file: File): ByteArray? {
        active()
        val size = file.length()
        val modified = file.lastModified()
        if (size <= 0) return null
        if (size > LIMIT) oversized()
        return try {
            val output = ByteArrayOutputStream()
            file.inputStream().use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    active()
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size().toLong() + count > LIMIT) oversized()
                    output.write(buffer, 0, count)
                }
            }
            active()
            output.toByteArray().takeIf { it.size.toLong() == size && file.length() == size && file.lastModified() == modified }
        } catch (error: IOException) {
            if (error is InterruptedIOException || error is EmojiTooLargeException) throw error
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
    private fun oversized(): Nothing = throw EmojiTooLargeException()
    private class EmojiTooLargeException : IOException("引用表情超过20MB")
}
