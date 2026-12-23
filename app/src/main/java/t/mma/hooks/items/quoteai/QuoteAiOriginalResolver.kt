package t.mma.hooks.items.quoteai

import t.mma.hooks.api.model.WeChatMessage
import t.mma.hooks.api.model.WeChatQuoteMsg
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Narrow identity recovery, not a path or "latest image" fallback. Caller gates 8.0.80/3220. */
internal object QuoteAiOriginalResolver {
    private const val MAX_CANDIDATES = 32
    private const val MAX_READS = 3
    private const val MAX_SECONDS = 99_999_999_999L
    private val digest = Regex("[a-fA-F0-9]{32}")
    private val token = Regex("<!--[\\s\\S]*?-->|<!\\[CDATA\\[[\\s\\S]*?]]>|<\\?[\\s\\S]*?\\?>|</?([A-Za-z_][A-Za-z0-9_:.-]*)(?:\\s+[^<>]*?)?/?>")
    private val attribute = Regex("([A-Za-z_][A-Za-z0-9_:.-]*)\\s*=\\s*(?:\"([^\"<]*)\"|'([^'<]*)')")

    /**
     * Only the selected reference's image digest, exact timestamp precision and unique
     * stored outgoing row may recover a missing local/server ID. No quote path, cover,
     * URL, key, placeholder text or nearest-time guess participates in identity.
     *
     * At most three bounded reads allow a just-sent row to become visible. A saturated
     * query or ambiguous match fails immediately; cancellation interrupts the wait.
     */
    fun resolveMissingOutgoingImage(
        enabled: Boolean,
        account: String,
        talker: String,
        commandMsgId: Long,
        commandCreateTime: Long,
        quote: WeChatQuoteMsg,
        query: (String, Long, Long, Int) -> List<WeChatMessage>,
        isActive: () -> Boolean = { true },
        awaitNext: () -> Unit = { awaitNextRead() }
    ): WeChatMessage? {
        if (!enabled || account.isBlank() || talker.isBlank() || commandMsgId <= 0L ||
            quote.type and 0xffff != 3 || quote.sendTalker != account || quote.talker != talker ||
            quote.svrId > 0L || quote.strId.trim().toLongOrNull()?.let { it > 0L } == true) return null
        val stamp = timeRange(quote.createTime) ?: return null
        val commandRange = timeRange(commandCreateTime) ?: return null
        if (stamp.first > commandRange.last) return null
        val expectedDigest = imageDigest(quote.imageMetadata) ?: return null

        repeat(MAX_READS) { attempt ->
            checkActive(isActive)
            val rows = query(talker, stamp.first, stamp.last, MAX_CANDIDATES)
            checkActive(isActive)
            // A limit-sized result cannot prove uniqueness beyond that limit.
            if (rows.size >= MAX_CANDIDATES) return null
            val matches = rows.filter { row ->
                row.msgId > 0L && row.msgId != commandMsgId && row.talker == talker &&
                    row.selfWxId == account && row.isOutgoing() && row.isImage() &&
                    sameTime(quote.createTime, row.createTime) && (timeRange(row.createTime)?.first ?: Long.MAX_VALUE) <= commandRange.last &&
                    imageDigest(row.bodyContent(), storedBody = true) == expectedDigest
            }
            if (matches.size > 1) return null
            matches.singleOrNull()?.let { checkActive(isActive); return it }
            if (attempt + 1 < MAX_READS) {
                checkActive(isActive)
                awaitNext()
            }
        }
        return null
    }

    private fun timeRange(value: Long): LongRange? = when {
        value <= 0L -> null
        value <= MAX_SECONDS -> value * 1000L..value * 1000L + 999L
        else -> value..value
    }

    private fun sameTime(reference: Long, stored: Long): Boolean {
        if (stored <= 0L) return false
        return if (reference <= MAX_SECONDS || stored <= MAX_SECONDS) {
            val a = if (reference <= MAX_SECONDS) reference else reference / 1000L
            val b = if (stored <= MAX_SECONDS) stored else stored / 1000L
            a == b
        } else reference == stored
    }

    /** Read one real img element; never take a generic md5 from a cover/forward/comment. */
    private fun imageDigest(xml: String, storedBody: Boolean = false): String? {
        if (xml.isBlank() || xml.length > 256_000) return null
        val parents = ArrayList<String>()
        var found: String? = null
        var offset = 0
        var roots = 0
        for (match in token.findAll(xml)) {
            val between = xml.substring(offset, match.range.first)
            if (between.contains('<') || storedBody && between.any { !it.isWhitespace() }) return null
            offset = match.range.last + 1
            val value = match.value
            if (value.startsWith("<!--") || value.startsWith("<![CDATA[")) {
                if (storedBody) return null
                continue
            }
            if (value.startsWith("<?")) {
                if (storedBody && (roots != 0 || !value.startsWith("<?xml ", true))) return null
                continue
            }
            val name = match.groupValues[1].lowercase()
            val closing = value.startsWith("</")
            val empty = value.endsWith("/>")
            if (closing) {
                if (empty || parents.isEmpty() || parents.removeAt(parents.lastIndex) != name) return null
                continue
            }
            if (parents.isEmpty()) roots++
            if (storedBody && (roots > 1 || name !in setOf("msg", "img") ||
                    name == "msg" && parents.isNotEmpty() || name == "img" && parents.isNotEmpty() && parents != listOf("msg"))) return null
            val image = name == "img" && (parents.isEmpty() || parents == listOf("msg") ||
                parents == listOf("content") || parents == listOf("content", "msg"))
            if (image) {
                if (found != null) return null
                val raw = value.substring(1 + match.groupValues[1].length, value.length - if (empty) 2 else 1)
                var at = 0
                var selected: String? = null
                while (at < raw.length) {
                    val start = at
                    while (at < raw.length && raw[at].isWhitespace()) at++
                    if (at == raw.length) break
                    if (at == start) return null
                    val attr = attribute.matchAt(raw, at) ?: return null
                    if (attr.groupValues[1].equals("md5", true)) {
                        if (selected != null) return null
                        selected = (attr.groups[2] ?: attr.groups[3])?.value?.trim()
                    }
                    at = attr.range.last + 1
                }
                found = selected?.takeIf(digest::matches)?.lowercase() ?: return null
            }
            if (!empty) {
                if (parents.size >= 32) return null
                parents.add(name)
            }
        }
        val trailing = xml.substring(offset)
        if (parents.isNotEmpty() || trailing.contains('<') || storedBody && trailing.any { !it.isWhitespace() }) return null
        return found
    }

    private fun checkActive(isActive: () -> Boolean) {
        if (Thread.currentThread().isInterrupted || !isActive()) throw InterruptedIOException("引用原图身份解析已取消")
    }

    private fun awaitNextRead() {
        try {
            CountDownLatch(1).await(150L, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("引用原图身份解析已取消")
        }
    }
}
