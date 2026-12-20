package t.mma.hooks.items.quoteai

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

/**
 * Only fields verified against the 8.0.80 plaintext protobuf descriptors.
 * This is a decoder, not an installed WeChat adapter or a generation-complete
 * detector. In particular, textOutputSource and negative sequence values remain
 * uninterpreted. Unknown image-card fields are retained as opaque bytes.
 */
internal object QuoteAiNativeWire {
    const val MAX_MESSAGE_BYTES = 1024 * 1024
    private const val MAX_FIELDS = 4096
    private const val MAX_TEXT_BYTES = 256 * 1024
    private const val MAX_ID_BYTES = 1024
    private const val MAX_WRAPS = 32
    private const val MAX_DEPTH = 8

    data class SubmitWrap(
        val wrapId: Long?, val clientMessageId: String?,
        val isText: Boolean?, val displayOnScreen: Boolean?
    )
    data class LaunchResult(
        val instanceKey: String?, val launchRevision: Long?,
        val reuseAction: Int?, val errorCode: Int?, val errorMessage: String?,
        val wraps: List<SubmitWrap>
    )
    data class QueryInfo(
        val clientMessageId: String?, val queryMessageId: Long?,
        val userQaSequence: Long?, val createdMillis: Long?
    )
    data class AnswerInfo(
        val queryMessageId: Long?, val answerMessageId: Long?,
        val timestamp: Long?, val clientMessageId: String?, val userQaSequence: Long?
    )
    data class StorageInfo(
        val localId: Int?, val serverId: Long?, val dialogueId: Long?,
        val createTime: Long?, val clientMessageId: String?,
        val traceMessageId: String?, val userQaSequence: Long?
    )
    data class TtsExtraInfo(val messageId: String?, val finishReason: Int?)
    data class Downlink(
        val textOutput: String?, val textOutputSequence: Int?,
        val textOutputSource: Long?, val textOutputId: String?,
        val traceMessageId: String?, val appTraceMessageId: String?, val metaTraceMessageId: String?,
        val errorCode: Long?, val query: QueryInfo?, val answer: AnswerInfo?,
        val opaqueAssistantCard: ByteArray?
    )

    class Malformed internal constructor(message: String) : IllegalArgumentException(message)

    fun launchResult(bytes: ByteArray): LaunchResult = parse(bytes) { launch(it) }
    fun downlink(bytes: ByteArray): Downlink = parse(bytes) { down(it) }
    fun storageInfo(bytes: ByteArray): StorageInfo = parse(bytes) { storage(it) }
    fun ttsExtraInfo(bytes: ByteArray): TtsExtraInfo = parse(bytes) { tts(it) }

    /**
     * Admission for an actual SubmitTurn receipt, never for a launch notification.
     * The adapter must already own the expected instance/revision. A successful
     * receipt only establishes submitted message identity; it is not an answer.
     */
    fun submittedClientIds(bytes: ByteArray, expectedInstanceKey: String, expectedRevision: Long): Set<String>? {
        if (expectedInstanceKey.isBlank() || expectedRevision < 0) return null
        val result = launchResult(bytes)
        if (result.instanceKey != expectedInstanceKey || result.launchRevision != expectedRevision ||
            result.errorCode != 0 || result.wraps.isEmpty()) return null
        val clients = LinkedHashSet<String>()
        val wraps = HashSet<Long>()
        for (wrap in result.wraps) {
            val client = wrap.clientMessageId ?: return null
            val id = wrap.wrapId ?: return null
            if (client.isBlank() || !clients.add(client) || !wraps.add(id)) return null
        }
        return clients.toSet()
    }

    private fun <T> parse(bytes: ByteArray, action: (Reader) -> T): T {
        checkWire(bytes.size <= MAX_MESSAGE_BYTES, "native message too large")
        // Own the snapshot; caller mutation must not change identity during parsing.
        return action(Reader(bytes.copyOf(), 0, bytes.size, Budget(), 0))
    }

    private fun launch(reader: Reader): LaunchResult {
        var key: String? = null
        var revision: Long? = null
        var reuse: Int? = null
        var error: Int? = null
        var message: String? = null
        val wraps = ArrayList<SubmitWrap>()
        reader.fields { tag ->
            when (tag) {
                1 -> key = reader.id()
                2 -> revision = reader.unsignedLong()
                3 -> reuse = reader.int32()
                4 -> error = reader.int32()
                5 -> message = reader.text()
                6 -> {
                    reader.allowRepeated()
                    checkWire(wraps.size < MAX_WRAPS, "too many submitted wraps")
                    wraps += wrap(reader.child())
                }
                else -> reader.skip()
            }
        }
        return LaunchResult(key, revision, reuse, error, message, wraps.toList())
    }

    private fun wrap(reader: Reader): SubmitWrap {
        var id: Long? = null
        var client: String? = null
        var text: Boolean? = null
        var display: Boolean? = null
        reader.fields { tag ->
            when (tag) {
                1 -> id = reader.uint32()
                2 -> client = reader.id()
                3 -> text = reader.bool()
                4 -> display = reader.bool()
                else -> reader.skip()
            }
        }
        return SubmitWrap(id, client, text, display)
    }

    private fun query(reader: Reader): QueryInfo {
        var client: String? = null
        var query: Long? = null
        var sequence: Long? = null
        var created: Long? = null
        reader.fields { tag ->
            when (tag) {
                1 -> client = reader.id()
                2 -> query = reader.long()
                3 -> sequence = reader.long()
                4 -> created = reader.long()
                else -> reader.skip()
            }
        }
        return QueryInfo(client, query, sequence, created)
    }

    private fun answer(reader: Reader): AnswerInfo {
        var query: Long? = null
        var answer: Long? = null
        var timestamp: Long? = null
        var client: String? = null
        var sequence: Long? = null
        reader.fields { tag ->
            when (tag) {
                1 -> query = reader.long()
                2 -> answer = reader.long()
                3 -> timestamp = reader.unsignedLong()
                4 -> client = reader.id()
                5 -> sequence = reader.long()
                else -> reader.skip()
            }
        }
        return AnswerInfo(query, answer, timestamp, client, sequence)
    }

    private fun storage(reader: Reader): StorageInfo {
        var local: Int? = null
        var server: Long? = null
        var dialogue: Long? = null
        var created: Long? = null
        var client: String? = null
        var trace: String? = null
        var sequence: Long? = null
        reader.fields { tag ->
            when (tag) {
                1 -> local = reader.int32()
                2 -> server = reader.long()
                3 -> dialogue = reader.long()
                4 -> created = reader.unsignedLong()
                5 -> client = reader.id()
                6 -> trace = reader.id()
                7 -> sequence = reader.long()
                else -> reader.skip()
            }
        }
        return StorageInfo(local, server, dialogue, created, client, trace, sequence)
    }

    private fun tts(reader: Reader): TtsExtraInfo {
        var id: String? = null
        var reason: Int? = null
        reader.fields { tag ->
            when (tag) {
                1 -> id = reader.id()
                2 -> reason = reader.int32()
                else -> reader.skip()
            }
        }
        return TtsExtraInfo(id, reason)
    }

    private fun down(reader: Reader): Downlink {
        var text: String? = null
        var sequence: Int? = null
        var source: Long? = null
        var textId: String? = null
        var trace: String? = null
        var appTrace: String? = null
        var metaTrace: String? = null
        var error: Long? = null
        var query: QueryInfo? = null
        var answer: AnswerInfo? = null
        var card: ByteArray? = null
        reader.fields { tag ->
            when (tag) {
                6 -> text = reader.text()
                7 -> {
                    val child = reader.child()
                    child.fields { if (it == 1) metaTrace = child.id() else child.skip() }
                }
                17 -> sequence = reader.int32()
                18 -> source = reader.uint32()
                20 -> card = reader.bytes(MAX_TEXT_BYTES)
                21 -> textId = reader.id()
                22 -> trace = reader.id()
                24 -> appTrace = reader.id()
                28 -> {
                    val child = reader.child()
                    child.fields { if (it == 1) error = child.long() else child.skip() }
                }
                29 -> query = query(reader.child())
                30 -> answer = answer(reader.child())
                else -> reader.skip()
            }
        }
        return Downlink(text, sequence, source, textId, trace, appTrace, metaTrace, error, query, answer, card)
    }

    private class Budget { var fields = 0 }

    private class Reader(
        private val data: ByteArray, private var cursor: Int, private val end: Int,
        private val budget: Budget, private val depth: Int
    ) {
        private var wire = -1
        private var tag = -1
        private var repeated = false
        private var previous = false
        private val seen = HashSet<Int>()

        fun fields(action: (Int) -> Unit) {
            while (cursor < end) {
                checkWire(++budget.fields <= MAX_FIELDS, "too many native fields")
                val key = varint()
                checkWire(key > 0 && key ushr 32 == 0L, "invalid native field key")
                tag = (key ushr 3).toInt()
                wire = (key and 7).toInt()
                checkWire(tag in 1..0x1fffffff && wire in setOf(0, 1, 2, 5), "unsupported native wire field")
                repeated = false
                previous = !seen.add(tag)
                action(tag)
            }
            checkWire(cursor == end, "truncated native message")
        }

        fun allowRepeated() { repeated = true }
        private fun expect(expected: Int) {
            checkWire(wire == expected, "native field wire mismatch")
            checkWire(!previous || repeated, "duplicate native identity field")
        }
        fun long(): Long { expect(0); return varint() }
        fun unsignedLong(): Long = long().also { checkWire(it >= 0, "native uint64 out of supported range") }
        fun uint32(): Long = long().also { checkWire(it in 0..0xffffffffL, "native uint32 overflow") }
        fun int32(): Int = long().let {
            checkWire(it in Int.MIN_VALUE.toLong()..0xffffffffL, "native int32 overflow")
            it.toInt()
        }
        fun bool(): Boolean = long().let {
            checkWire(it == 0L || it == 1L, "invalid native boolean")
            it == 1L
        }
        fun text(): String = string(MAX_TEXT_BYTES)
        fun id(): String = string(MAX_ID_BYTES).also {
            checkWire(it.none { char -> char.code < 0x20 || char.code == 0x7f }, "control character in native identity")
        }
        private fun string(limit: Int): String {
            val content = bytes(limit)
            return try {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(content)).toString()
            } catch (_: java.nio.charset.CharacterCodingException) {
                throw Malformed("invalid native UTF-8")
            }
        }
        fun bytes(limit: Int): ByteArray {
            expect(2)
            val size = length(limit)
            return data.copyOfRange(cursor, cursor + size).also { cursor += size }
        }
        fun child(): Reader {
            expect(2)
            val size = length(MAX_MESSAGE_BYTES)
            checkWire(depth < MAX_DEPTH, "native message nesting too deep")
            return Reader(data, cursor, cursor + size, budget, depth + 1).also { cursor += size }
        }
        fun skip() {
            when (wire) {
                0 -> varint()
                1 -> advance(8)
                2 -> advance(length(MAX_MESSAGE_BYTES))
                5 -> advance(4)
                else -> throw Malformed("unsupported native wire type")
            }
        }
        private fun length(limit: Int): Int {
            val value = varint()
            checkWire(value >= 0 && value <= limit && value <= end - cursor, "native length out of bounds")
            return value.toInt()
        }
        private fun advance(size: Int) {
            checkWire(size >= 0 && size <= end - cursor, "truncated native field")
            cursor += size
        }
        private fun varint(): Long {
            var value = 0L
            for (index in 0..9) {
                checkWire(cursor < end, "truncated native varint")
                val byte = data[cursor++].toInt() and 255
                checkWire(index != 9 || byte <= 1, "native varint overflow")
                value = value or ((byte and 127).toLong() shl (index * 7))
                if (byte and 128 == 0) return value
            }
            throw Malformed("native varint too long")
        }
    }

    private fun checkWire(value: Boolean, message: String) {
        if (!value) throw Malformed(message)
    }
}

/**
 * Strict metadata ownership only. It neither labels text as assistant output,
 * concatenates chunks nor emits completion. The actual host adapter must prove
 * those semantics, along with its own round/session/instance ownership.
 */
internal class QuoteAiNativeIdentity(clientMessageIds: Set<String>) {
    private val clients = clientMessageIds.also { ids ->
        // Validate before copying; direct Kotlin/Java callers need the same
        // identity invariants as strings decoded from native UTF-8 bytes.
        require(ids.isNotEmpty() && ids.size <= 32 && ids.all(::validClientId))
    }.toSet()
    private data class QueryBinding(val client: String, val qaSequence: Long?)
    private val queries = HashMap<Long, QueryBinding>()
    private val answers = HashMap<Long, Long>()
    @Volatile private var closed = false

    data class Match(val queryMessageId: Long, val clientMessageId: String, val answerMessageId: Long?)

    @Synchronized fun observe(event: QuoteAiNativeWire.Downlink): Match? {
        if (closed) return null
        val query = event.query
        val answer = event.answer
        // Validate the entire event before changing the identity map.
        val queryId = query?.queryMessageId
        val answerQueryId = answer?.queryMessageId
        val queryClient = query?.clientMessageId
        val answerClient = answer?.clientMessageId
        if (query != null && (queryClient !in clients || queryId == null || queryId <= 0)) return null
        if (answer != null && (answerQueryId == null || answerQueryId <= 0 ||
                answerClient != null && answerClient !in clients)) return null
        if (queryId != null && answerQueryId != null && queryId != answerQueryId) return null
        if (queryClient != null && answerClient != null && queryClient != answerClient) return null
        val id = queryId ?: answerQueryId ?: return null
        val binding = queries[id]
        val knownClient = binding?.client
        val client = queryClient ?: answerClient ?: knownClient ?: return null
        if (knownClient != null && knownClient != client) return null
        if (answer != null && answerClient == null && knownClient == null && query == null) return null
        if (query?.userQaSequence != null && answer?.userQaSequence != null &&
            query.userQaSequence != answer.userQaSequence) return null
        val qaSequence = query?.userQaSequence ?: answer?.userQaSequence
        if (binding?.qaSequence != null && qaSequence != null && binding.qaSequence != qaSequence) return null
        val answerId = answer?.answerMessageId
        if (answerId != null && answerId <= 0) return null
        if (answerId != null && answers[answerId]?.let { it != id } == true) return null
        if (knownClient == null && queries.size >= 32) return null
        if (answerId != null && answerId !in answers && answers.size >= 64) return null
        queries[id] = QueryBinding(client, qaSequence ?: binding?.qaSequence)
        if (answerId != null) answers[answerId] = id
        return Match(id, client, answerId)
    }

    @Synchronized fun close() {
        closed = true
        queries.clear()
        answers.clear()
    }

    private fun validClientId(id: String): Boolean {
        if (id.length !in 1..1024 || id.isBlank() ||
            id.any { it.code < 0x20 || it.code == 0x7f }) return false
        return try {
            Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .encode(CharBuffer.wrap(id)).remaining() <= 1024
        } catch (_: java.nio.charset.CharacterCodingException) {
            false
        }
    }
}
