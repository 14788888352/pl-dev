package t.mma.hooks.items.encryptedbadge

import android.net.Uri
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.core.FeatureContext
import t.mma.utils.KavaReflector
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile

/** Existing current-message caches only. No download, database write, or directory search. */
internal class ZdyMediaSource(private val feature: FeatureContext) {
    data class Message(
        val account: String,
        val id: Long,
        val serverId: Long,
        val talker: String,
        val type: Int,
        val content: String,
        val path: String,
        val outgoing: Boolean,
        val native: Any?
    )

    data class Inspection(
        val current: Boolean = false,
        val quoted: Boolean = false,
        val quote: ZdyMessageProtocol.Quote? = null
    )

    fun inspect(message: Message): Inspection {
        if (message.id <= 0 || message.talker.isBlank() ||
            message.account != WeChatApis.account()?.selfWxId().orEmpty() || !ownsNative(message)) return Inspection()
        val quote = if (message.type and 0xFFFF == 49) ZdyMessageProtocol.quoted(message.content) else null
        return Inspection(inspectCurrent(message), quote?.let { inspectQuote(message, it) } == true, quote)
    }

    private fun inspectCurrent(message: Message): Boolean = when (message.type and 0xFFFF) {
        1 -> ZdyMessageProtocol.text(body(message))
        49 -> {
            var metadata = ZdyMessageProtocol.attachment(message.content)
            // A just-sent SDK file can have its messageExt only in the persisted record.
            if (metadata.file && metadata.token == null) {
                val stored = WeChatApis.message()?.store()?.getMessageById(message.id)
                if (stored != null && stored.talker == message.talker && stored.type == message.type &&
                    (message.serverId <= 0 || stored.msgSvrId == message.serverId)) {
                    val persisted = ZdyMessageProtocol.attachment(stored.content)
                    if (persisted.file && persisted.title == metadata.title &&
                        (metadata.attachId.isBlank() || persisted.attachId == metadata.attachId)) metadata = persisted
                }
            }
            when {
                !metadata.file -> false
                metadata.token != null -> true
                else -> attachmentPath(message, metadata)?.let { path ->
                    bytes(path, metadata.size)?.use { ZdyMessageProtocol.file(it) }
                } == true
            }
        }
        34 -> voicePath(message)?.let { path -> bytes(path)?.use { ZdyMessageProtocol.voice(it) } } == true
        3, 43, 62 -> mediaPath(message)?.let { path -> bytes(path)?.use { ZdyMessageProtocol.file(it) } } == true
        else -> false
    }

    private fun inspectQuote(message: Message, quote: ZdyMessageProtocol.Quote): Boolean {
        val type = quote.type and 0xFFFF
        if (type == 1 && ZdyMessageProtocol.text(quote.content)) return true
        if ((type == 49 || type == 6) && ZdyMessageProtocol.attachment(quote.content).token != null) return true
        if (quote.serverId <= 0) return false
        val stored = WeChatApis.message()?.store()?.getMessageBySvrId(message.talker, quote.serverId) ?: return false
        if (stored.talker != message.talker || stored.msgSvrId != quote.serverId || stored.msgId == message.id) return false
        val storedType = stored.type and 0xFFFF
        if (storedType != type && !(type == 6 && storedType == 49)) return false
        val native = WeChatApis.database()?.nativeMessageById(stored.msgId)
        val original = Message(message.account, stored.msgId, stored.msgSvrId, stored.talker, stored.type,
            stored.content, stored.imagePath, stored.isOutgoing(), native)
        if (!ownsNative(original)) return false
        // Inspect only the original body; a nested quote never decorates this preview.
        return inspectCurrent(original)
    }

    private fun body(message: Message): String {
        if (message.outgoing || (!message.talker.endsWith("@chatroom") && !message.talker.endsWith("@im.chatroom"))) return message.content
        val separator = message.content.indexOf(":\n")
        return if (separator in 1..128) message.content.substring(separator + 2) else message.content
    }

    private fun ownsNative(message: Message): Boolean {
        val native = message.native ?: return true // A quoted record was read by talker + server ID.
        return number(native, "field_msgId") == message.id &&
            KavaReflector.readField(native, "field_talker") == message.talker &&
            KavaReflector.readField(native, "field_content") == message.content
    }

    private fun voicePath(message: Message): String? {
        if (!ownsNative(message)) return null
        val native = message.native
        val name = message.path.ifBlank {
            native?.let { KavaReflector.invokeMethod(it, "x0") as? String }.orEmpty()
        }
        if (name.isBlank()) return null
        val api = WeChatApis.media()?.voices() ?: return null
        return (if (native != null) api.resolvePath(native, name) else api.resolvePath(name))?.takeIf { it.isNotBlank() }
    }

    private fun mediaPath(message: Message): String? {
        if (!ownsNative(message)) return null
        if (message.path.startsWith('/') && File(message.path).isFile) return message.path
        val native = message.native ?: return null
        return if (message.type and 0xFFFF == 3) {
            WeChatApis.media()?.images()?.resolveBestAvailablePath(native)?.takeIf { it.isNotBlank() }
        } else {
            WeChatApis.media()?.videos()?.resolvePathToken(message.path)?.takeIf { it.isNotBlank() }
        }
    }

    private fun attachmentPath(message: Message, metadata: ZdyMessageProtocol.Attachment): String? {
        val loader = feature.hostClassLoader()
        // These are the account-aware storage accessors used by the supplied 1.0.46 plugin.
        val services = KavaReflector.loadClass("ph5.n0", loader) ?: return null
        val apiType = KavaReflector.loadClass("xt.q0", loader) ?: return null
        val service = KavaReflector.invokeStaticMethod(services, "c", apiType) ?: return null
        val storage = KavaReflector.invokeMethod(service, "bj") ?: return null
        val selected = KavaReflector.invokeMethod(storage, "x1", message.id, message.talker)
        if (ownsAttachment(selected, message)) return path(selected!!)
        if (metadata.attachId.isBlank()) return null
        val byAttachId = KavaReflector.invokeMethod(storage, "u1", metadata.attachId)
        return if (ownsAttachment(byAttachId, message)) path(byAttachId!!) else null
    }

    private fun ownsAttachment(row: Any?, message: Message): Boolean {
        if (row == null || number(row, "field_msgInfoId") != message.id) return false
        val talker = (KavaReflector.readField(row, "field_msgInfoTalker") as? String).orEmpty()
        return talker.isEmpty() || talker == message.talker
    }
    private fun path(row: Any): String? =
        (KavaReflector.readField(row, "field_fileFullPath") as? String)?.takeIf { it.isNotBlank() }

    private fun bytes(path: String, expected: Long = 0): ZdyMessageProtocol.Bytes? {
        val file = File(path)
        if (file.isFile) {
            val length = file.length()
            if (length <= 0 || length > ZdyMessageProtocol.LIMIT || expected > 0 && length != expected) return null
            val input = RandomAccessFile(file, "r")
            return object : ZdyMessageProtocol.Bytes {
                override fun length(): Long = length
                override fun read(offset: Long, count: Int): ByteArray {
                    require(offset >= 0 && count in 0..4096 && offset <= length - count)
                    input.seek(offset)
                    return ByteArray(count).also(input::readFully)
                }
                override fun close() = input.close()
            }
        }
        val vfs = KavaReflector.loadClass("com.tencent.mm.vfs.z6", feature.hostClassLoader()) ?: return null
        var length = 0L
        for (method in arrayOf("k", "l")) {
            val value = KavaReflector.invokeStaticMethod(vfs, method, path) as? Number ?: continue
            val actual = value.toLong()
            if (actual > 0 && (expected <= 0 || expected == actual)) { length = actual; break }
        }
        if (length <= 0 || length > ZdyMessageProtocol.LIMIT || expected > 0 && length != expected) return null
        val size = length
        return object : ZdyMessageProtocol.Bytes {
            override fun length(): Long = size
            override fun read(offset: Long, count: Int): ByteArray {
                require(offset >= 0 && count in 0..4096 && offset <= size - count)
                val stream = if (path.startsWith("content://")) {
                    feature.hostContext().contentResolver.openInputStream(Uri.parse(path))
                } else KavaReflector.invokeStaticMethod(vfs, "E", path) as? InputStream
                return (stream ?: throw java.io.IOException("Media unavailable")).use { input ->
                    var remaining = offset
                    while (remaining > 0) {
                        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                        val skipped = input.skip(remaining)
                        if (skipped > 0) remaining -= skipped
                        else if (input.read() < 0) throw java.io.EOFException() else remaining--
                    }
                    val result = ByteArray(count)
                    var filled = 0
                    while (filled < count) {
                        val n = input.read(result, filled, count - filled)
                        if (n <= 0) throw java.io.EOFException()
                        filled += n
                    }
                    result
                }
            }
            override fun close() = Unit
        }
    }

    private fun number(source: Any, field: String): Long =
        (KavaReflector.readField(source, field) as? Number)?.toLong() ?: 0L
}
