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
        val native: Any
    )

    fun inspect(message: Message): Boolean {
        if (message.id <= 0 || message.talker.isBlank() ||
            message.account != WeChatApis.account()?.selfWxId().orEmpty()) return false
        return when (message.type and 0xFFFF) {
            1 -> ZdyMessageProtocol.text(body(message))
            49 -> {
                val metadata = ZdyMessageProtocol.attachment(message.content)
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
    }

    private fun body(message: Message): String {
        if (!message.talker.endsWith("@chatroom") && !message.talker.endsWith("@im.chatroom")) return message.content
        val separator = message.content.indexOf(":\n")
        return if (separator in 1..128) message.content.substring(separator + 2) else message.content
    }

    private fun ownsNative(message: Message): Boolean =
        number(message.native, "field_msgId") == message.id &&
            KavaReflector.readField(message.native, "field_talker") == message.talker &&
            KavaReflector.readField(message.native, "field_content") == message.content

    private fun voicePath(message: Message): String? {
        if (!ownsNative(message)) return null
        val name = message.path.ifBlank {
            (KavaReflector.invokeMethod(message.native, "x0") as? String).orEmpty()
        }
        if (name.isBlank()) return null
        val api = WeChatApis.media()?.voices() ?: return null
        return api.resolvePath(message.native, name)?.takeIf { it.isNotBlank() }
    }

    private fun mediaPath(message: Message): String? {
        if (!ownsNative(message)) return null
        if (message.path.startsWith('/') && File(message.path).isFile) return message.path
        return if (message.type and 0xFFFF == 3) {
            WeChatApis.media()?.images()?.resolveBestAvailablePath(message.native)?.takeIf { it.isNotBlank() }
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
