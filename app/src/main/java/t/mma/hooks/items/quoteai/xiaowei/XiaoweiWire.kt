package t.mma.hooks.items.quoteai.xiaowei

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URI
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/** Ordinary protobuf encoding only. This object never loads or invokes host classes. */
internal object XiaoweiWire {
    private const val CARD_LIMIT = 65_536
    private const val START_LIMIT = 4_096
    private const val RECEIPT_LIMIT = 262_144
    private const val REQUEST_LIMIT = 65_536
    private const val MAX_DEPTH = 8

    @Throws(IOException::class)
    fun textRequest(business: String, reuse: String, input: XiaoweiInput): ByteArray {
        identity(business)
        identity(reuse)
        if (input.image != null) invalid("text input type")
        content(input.quotedText, 8_192, "quoted text")
        val prompt = prompt(input)
        val text = "引用原文：\n${input.quotedText}\n\n我的指令：\n$prompt"
        val item = Writer().message(10, Writer().text(1, text).bytes()).bytes()
        return Writer().text(1, business).text(2, reuse).number(3, 6)
            .number(4, 2).message(8, Writer().message(1, item).bytes())
            .number(13, 1).bytes()
    }

    @Throws(IOException::class)
    fun pictureRequest(business: String, input: XiaoweiInput): ByteArray {
        identity(business)
        val file = input.image ?: invalid("picture input type")
        val path = file.absolutePath
        if (!hasContent(path) || '\u0000' in path) invalid("image path")
        utf8(path, 4_096)
        val prompt = prompt(input)
        val md5 = imageMd5(file)
        // md5 is a lowercase hexadecimal digest, so JSON interpolation needs no escaping.
        val imageJson = "{\"image_edit_ask_msg\":{\"image_msg\":{\"md5\":\"$md5\"}}}"
        val image = Writer().text(2, imageJson)
            .message(11, Writer().text(1, path).bytes()).bytes()
        val question = Writer().message(10, Writer().text(1, prompt).bytes()).bytes()
        val initial = Writer().message(1, image).message(1, question).number(2, 2).bytes()
        return Writer().number(1, 1).text(2, business).text(3, md5)
            .number(4, 22).message(5, initial).text(8, "{}").bytes()
    }

    /** File identity is checked around a bounded streaming digest; no full image is retained. */
    @Throws(IOException::class)
    fun imageMd5(file: File): String {
        val size = file.length()
        val modified = file.lastModified()
        if (!file.isFile || !file.canRead() || size <= 0) invalid("image capacity")
        val digest = MessageDigest.getInstance("MD5")
        var read = 0L
        file.inputStream().use { stream ->
            val buffer = ByteArray(8_192)
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedIOException("小微图片读取已中断")
                val count = stream.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                if (count.toLong() > size - read) invalid("image changed")
                read += count
                digest.update(buffer, 0, count)
            }
        }
        if (read != size || !file.isFile || file.length() != size || file.lastModified() != modified) {
            invalid("image changed")
        }
        val hex = "0123456789abcdef"
        return buildString(32) {
            for (byte in digest.digest()) {
                val value = byte.toInt() and 255
                append(hex[value ushr 4])
                append(hex[value and 15])
            }
        }
    }

    @Throws(IOException::class)
    fun readStart(bytes: ByteArray): XiaoweiStart {
        val reader = Reader.root(bytes, START_LIMIT)
        var round = 0L
        var error = 0L
        var seen = 0
        while (reader.hasNext()) {
            val tag = reader.tag()
            when (tag ushr 3) {
                1 -> { seen = unique(seen, 1); round = reader.number(tag) }
                2 -> { seen = unique(seen, 2); error = reader.number(tag) }
                else -> reader.skip(tag)
            }
        }
        return XiaoweiStart(round, error)
    }

    /** claim has pending/tag1 and SID/tag5; normal receipts have instance/tag1 and error/tag4. */
    @Throws(IOException::class)
    fun readReceipt(bytes: ByteArray, claim: Boolean): XiaoweiReceipt {
        val reader = Reader.root(bytes, RECEIPT_LIMIT)
        var key = ""
        var revision = -1L
        var error = 0L
        var pending = false
        var seen = 0
        while (reader.hasNext()) {
            val tag = reader.tag()
            when (tag ushr 3) {
                1 -> {
                    seen = unique(seen, 1)
                    if (claim) {
                        val value = reader.number(tag)
                        if (value != 0L && value != 1L) invalid("pending value")
                        pending = value == 1L
                    } else key = reader.text(tag, 512)
                }
                2 -> { seen = unique(seen, 2); revision = reader.number(tag) }
                4 -> if (claim) reader.skip(tag) else {
                    seen = unique(seen, 4)
                    error = reader.number(tag)
                }
                5 -> if (claim) {
                    seen = unique(seen, 8)
                    key = reader.text(tag, 512)
                } else reader.skip(tag)
                else -> reader.skip(tag)
            }
        }
        return XiaoweiReceipt(key, revision, error, pending)
    }

    /**
     * dialogueId is supplied by the marker-bound database row, never by a report query ID.
     * Both metadata IDs must match before a card contributes output.
     */
    @Throws(IOException::class)
    fun card(bytes: ByteArray, dialogueId: Long, serverId: Long): XiaoweiCard? {
        if (dialogueId <= 0 || serverId <= 0) invalid("card identity")
        val reader = Reader.root(bytes, CARD_LIMIT)
        val answerText = StringBuilder()
        var matchedText = false
        var image: XiaoweiImage? = null
        while (reader.hasNext()) {
            val tag = reader.tag()
            if (tag ushr 3 != 1) {
                reader.skip(tag)
                continue
            }
            val wrap = reader.message(tag)
            var type = 0L
            var ids: Pair<Long, Long>? = null
            var body: String? = null
            var descriptor: ImageDescriptor? = null
            var seen = 0
            while (wrap.hasNext()) {
                val child = wrap.tag()
                when (child ushr 3) {
                    1 -> { seen = unique(seen, 1); type = wrap.number(child) }
                    3 -> { seen = unique(seen, 2); descriptor = image(wrap.message(child)) }
                    12 -> { seen = unique(seen, 4); ids = metadata(wrap.message(child)) }
                    16 -> { seen = unique(seen, 8); body = text(wrap.message(child)) }
                    else -> wrap.skip(child)
                }
            }
            if (ids == null || ids.first != dialogueId || ids.second != serverId) continue
            if (type == 30L && body != null) {
                matchedText = true
                if (body.length > CARD_LIMIT - answerText.length) invalid("answer capacity")
                answerText.append(body)
            }
            if (type == 1L && descriptor != null) {
                val candidate = XiaoweiImage(descriptor.url, descriptor.fileId, descriptor.key,
                    descriptor.fileType, dialogueId, serverId)
                if (image != null && image != candidate) invalid("ambiguous image card")
                image = candidate
            }
        }
        // A present, matching text body is a full snapshot, including an explicit clear.
        // Only absent text is null; collapsing an empty body would resurrect prior text.
        var answer = if (matchedText) answerText.toString() else null
        if (answer != null) {
            // Some generated/edit results arrive as a type30 Markdown image rather
            // than a type1 resource card. Interpret only the observed host result
            // endpoint, AFTER the same card metadata identity checks above. This
            // feeds the existing downloader and shared image review, not a WebView
            // or an unvalidated remote URL in the result editor.
            val result = generatedImage(answer)
            result.second?.let { descriptor ->
                val generated = XiaoweiImage(descriptor.url, null, null, "2", dialogueId, serverId, fromMarkdown = true)
                image = image?.let { it.mergeDescriptor(generated) ?: invalid("ambiguous image card") } ?: generated
                answer = result.first
            }
        }
        return if (answer == null && image == null) null else XiaoweiCard(serverId, answer, image)
    }

    private data class ImageDescriptor(val url: String, val fileId: String?, val key: String?, val fileType: String)

    /** Bounded single-image Markdown adapter; ordinary links and code stay text. */
    private fun generatedImage(text: String): Pair<String, ImageDescriptor?> {
        val output = StringBuilder(text.length)
        var image: ImageDescriptor? = null
        var index = 0
        var code = '\u0000'
        var codeWidth = 0
        var fenced = false
        var lineStart = 0
        var lineEnd = text.indexOf('\n').let { if (it < 0) text.length else it }
        fun nextLine() {
            lineEnd = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
        }
        while (index < text.length) {
            val char = text[index]
            if (code == '\u0000' && char == '\\' && index + 1 < text.length) {
                output.append(char).append(text[index + 1])
                if (text[index + 1] == '\n' || text[index + 1] == '\r') { lineStart = index + 2; nextLine() }
                index += 2
                continue
            }
            if (char == '`' || char == '~') {
                var end = index + 1
                while (end < text.length && text[end] == char) end++
                val width = end - index
                val linePrefix = index - lineStart <= 3 && (lineStart until index).all { text[it] == ' ' }
                if (code == '\u0000' && width >= 3 && linePrefix &&
                    (char == '~' || (end until lineEnd).none { text[it] == '`' })) {
                    code = char
                    codeWidth = width
                    fenced = true
                } else if (code == '\u0000' && char == '`') {
                    code = char
                    codeWidth = width
                    fenced = false
                } else if (code == char && if (fenced) width >= codeWidth && linePrefix &&
                    (end until lineEnd).all { text[it] == ' ' || text[it] == '\t' || text[it] == '\r' }
                    else width == codeWidth) {
                    code = '\u0000'
                    codeWidth = 0
                    fenced = false
                }
                output.append(text, index, end)
                index = end
                continue
            }
            val indentedCode = char == '!' && index > lineStart &&
                (lineStart until index).all { text[it] == ' ' || text[it] == '\t' } &&
                (index - lineStart >= 4 || (lineStart until index).any { text[it] == '\t' })
            if (code == '\u0000' && !indentedCode && char == '!' && text.getOrNull(index + 1) == '[') {
                val labelEnd = findWithin(text, ']', index + 2, 257)
                if (labelEnd in index + 2..minOf(index + 258, text.lastIndex) &&
                    text.getOrNull(labelEnd + 1) == '(' &&
                    text.substring(index + 2, labelEnd).none { it == '\n' || it == '\r' }) {
                    val end = findWithin(text, ')', labelEnd + 2, 4099)
                    if (end in labelEnd + 3..minOf(labelEnd + 4100, text.lastIndex)) {
                        val raw = text.substring(labelEnd + 2, end)
                        val url = if (raw.startsWith('<') && raw.endsWith('>')) raw.substring(1, raw.length - 1) else raw
                        val descriptor = generatedDescriptor(url)
                        if (descriptor != null) {
                            if (image != null && image != descriptor) invalid("ambiguous image card")
                            image = descriptor
                            index = end + 1
                            continue
                        }
                    }
                }
            }
            output.append(char)
            if (char == '\n' || char == '\r') { lineStart = index + 1; nextLine() }
            index++
        }
        return (if (image == null) text else output.toString().trim()) to image
    }

    private fun findWithin(text: String, char: Char, start: Int, limit: Int): Int {
        for (index in start until minOf(start + limit, text.length)) if (text[index] == char) return index
        return -1
    }

    private fun generatedDescriptor(url: String): ImageDescriptor? {
        if (url.length !in 1..4_096 || url.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return null
        val uri = try { URI(url) } catch (_: Exception) { return null }
        if (uri.scheme !in setOf("http", "https") || !uri.host.equals("wxapp.tc.qq.com", ignoreCase = true) ||
            uri.rawUserInfo != null || uri.rawFragment != null || uri.port != -1 ||
            !Regex("/[0-9]+/[0-9]+/stodownload").matches(uri.rawPath.orEmpty())) return null
        // Keep the original signed query intact. Do not decode credentials or
        // manufacture a URL from a bare link, file ID, quoted prompt or alt text.
        val query = uri.rawQuery?.split('&') ?: return null
        val generated = query.filter { it.substringBefore('=') == "is_aigc" }
        val key = query.filter { it.substringBefore('=') == "filekey" }
        if (generated != listOf("is_aigc=1") || key.size != 1 || key.single().substringAfter('=', "").isBlank()) return null
        return ImageDescriptor(url, null, null, "2")
    }

    private fun metadata(reader: Reader): Pair<Long, Long> {
        var query = 0L
        var server = 0L
        var seen = 0
        while (reader.hasNext()) {
            val tag = reader.tag()
            when (tag ushr 3) {
                5 -> { seen = unique(seen, 1); query = reader.number(tag) }
                6 -> { seen = unique(seen, 2); server = reader.number(tag) }
                else -> reader.skip(tag)
            }
        }
        return query to server
    }

    private fun text(reader: Reader): String {
        val result = StringBuilder()
        while (reader.hasNext()) {
            val tag = reader.tag()
            if (tag ushr 3 == 2) {
                val part = reader.text(tag, CARD_LIMIT)
                if (part.length > CARD_LIMIT - result.length) invalid("answer capacity")
                result.append(part)
            } else reader.skip(tag)
        }
        return result.toString()
    }

    private fun image(reader: Reader): ImageDescriptor? {
        var url = ""
        var fileId = ""
        var key = ""
        var fileType = ""
        var seen = 0
        while (reader.hasNext()) {
            val tag = reader.tag()
            when (tag ushr 3) {
                1 -> { seen = unique(seen, 1); url = reader.text(tag, 4_096) }
                2 -> { seen = unique(seen, 2); fileId = reader.text(tag, 4_096) }
                3 -> { seen = unique(seen, 4); key = reader.text(tag, 128) }
                4 -> { seen = unique(seen, 8); fileType = reader.text(tag, 32) }
                else -> reader.skip(tag)
            }
        }
        if (!hasContent(url) && (!hasContent(fileId) || !hasContent(key))) return null
        return ImageDescriptor(url, fileId.takeIf(::hasContent), key.takeIf(::hasContent),
            fileType.takeIf(::hasContent) ?: "2")
    }

    private fun prompt(input: XiaoweiInput): String {
        content(input.question, 2_048, "question")
        content(input.marker, 128, "request marker")
        if (input.marker.any { it == '\n' || it == '\r' || it == '\u0000' }) invalid("request marker")
        val result = input.question + "\n\n" + input.marker
        if (result.length > 2_304) invalid("prompt capacity")
        return result
    }

    private fun content(value: String, limit: Int, kind: String) {
        if (value.length > limit || !hasContent(value)) invalid("$kind capacity")
    }

    private fun identity(value: String) {
        if (!hasContent(value) || value.any { it == '\u0000' || it == '\r' || it == '\n' }) invalid("request identity")
        utf8(value, 512)
    }

    private fun hasContent(value: String): Boolean {
        var index = 0
        while (index < value.length) {
            val codePoint = value.codePointAt(index)
            if (!Character.isWhitespace(codePoint)) return true
            index += Character.charCount(codePoint)
        }
        return false
    }

    private fun unique(seen: Int, bit: Int): Int {
        if (seen and bit != 0) invalid("duplicate field")
        return seen or bit
    }

    private fun utf8(value: String, limit: Int): ByteArray {
        // Reject large inputs before allocating the encoded buffer; then check actual byte size.
        if (value.length > limit) invalid("string capacity")
        val encoded = try {
            Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(value))
        } catch (error: CharacterCodingException) {
            throw IOException("小微协议字符串编码损坏", error)
        }
        if (encoded.remaining() > limit) invalid("string capacity")
        return ByteArray(encoded.remaining()).also { encoded.get(it) }
    }

    private class Writer {
        private val output = ByteArrayOutputStream()

        fun number(field: Int, value: Long): Writer {
            if (field <= 0 || field > 0x1fffffff || value < 0) invalid("writer field")
            varint(field.toLong() shl 3)
            varint(value)
            return this
        }

        fun text(field: Int, value: String): Writer = message(field, utf8(value, REQUEST_LIMIT))

        fun message(field: Int, bytes: ByteArray): Writer {
            if (field <= 0 || field > 0x1fffffff || bytes.size > REQUEST_LIMIT) invalid("writer field")
            varint((field.toLong() shl 3) or 2L)
            varint(bytes.size.toLong())
            if (bytes.size > REQUEST_LIMIT - output.size()) invalid("request capacity")
            output.write(bytes)
            return this
        }

        private fun varint(value: Long) {
            var remaining = value
            do {
                if (output.size() >= REQUEST_LIMIT) invalid("request capacity")
                val next = (remaining and 127L).toInt()
                remaining = remaining ushr 7
                output.write(if (remaining == 0L) next else next or 128)
            } while (remaining != 0L)
        }

        fun bytes(): ByteArray = output.toByteArray()
    }

    private class Reader(private val bytes: ByteArray, private var position: Int, private val end: Int,
                         private val depth: Int) {
        companion object {
            fun root(bytes: ByteArray, limit: Int): Reader {
                if (bytes.isEmpty() || bytes.size > limit) invalid("message capacity")
                return Reader(bytes, 0, bytes.size, 1)
            }
        }

        fun hasNext(): Boolean = position < end

        fun tag(): Int {
            val value = varint()
            if (value <= 0 || value > 0xffffffffL || value ushr 3 == 0L) invalid("field number")
            val tag = value.toInt()
            when (tag and 7) {
                0, 1, 2, 5 -> Unit
                else -> invalid("wire type")
            }
            return tag
        }

        fun number(tag: Int): Long {
            wire(tag, 0)
            return varint()
        }

        fun message(tag: Int): Reader {
            wire(tag, 2)
            val size = length()
            if (depth >= MAX_DEPTH) invalid("message depth")
            val result = Reader(bytes, position, position + size, depth + 1)
            position += size
            return result
        }

        fun text(tag: Int, limit: Int): String {
            wire(tag, 2)
            val size = length()
            if (size > limit) invalid("string capacity")
            val value = try {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, position, size)).toString()
            } catch (error: CharacterCodingException) {
                throw IOException("小微协议字符串编码损坏", error)
            }
            position += size
            return value
        }

        fun skip(tag: Int) {
            when (tag and 7) {
                0 -> varint()
                1 -> advance(8)
                2 -> advance(length())
                5 -> advance(4)
                else -> invalid("wire type")
            }
        }

        private fun wire(tag: Int, expected: Int) {
            if (tag and 7 != expected) invalid("field wire type")
        }

        private fun length(): Int {
            val value = varint()
            if (value < 0 || value > end - position) invalid("message length")
            return value.toInt()
        }

        private fun advance(size: Int) {
            if (size < 0 || size > end - position) invalid("message truncated")
            position += size
        }

        private fun varint(): Long {
            var value = 0L
            for (index in 0..9) {
                if (position >= end) invalid("varint truncated")
                val next = bytes[position++].toInt() and 255
                if (index == 9 && next and 254 != 0) invalid("varint overflow")
                value = value or ((next and 127).toLong() shl (index * 7))
                if (next and 128 == 0) return value
            }
            invalid("varint overflow")
        }
    }

    private fun invalid(reason: String): Nothing = throw IOException("小微协议数据异常：$reason")
}
