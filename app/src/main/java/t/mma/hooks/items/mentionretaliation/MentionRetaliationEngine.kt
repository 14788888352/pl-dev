package t.mma.hooks.items.mentionretaliation

import t.mma.hooks.api.model.WeChatMessage

/** No polling or replay: one fresh incoming personal mention can submit one reply. */
internal class MentionRetaliationEngine(private val ports: Ports, private val startedAt: Long) {
    interface Ports {
        fun now(): Long
        fun selfId(): String
        fun config(): MentionRetaliationConfig
        fun seen(key: String): Boolean
        /** Persist before the send boundary, including uncertain/failed delivery. */
        fun reserve(key: String, at: Long): Boolean
        fun generate(config: MentionRetaliationConfig, content: String): String
        fun send(group: String, sender: String, text: String, hidden: Boolean): Boolean
        fun report(stage: String, error: Throwable?)
    }

    @Volatile private var closed = false
    private val pending = HashSet<String>()
    private val lastReplies = object : LinkedHashMap<String, Long>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 512
    }

    @Synchronized fun handle(message: WeChatMessage) {
        if (closed) return
        try { process(message) } catch (error: Throwable) { report("处理消息失败", error) }
    }

    private fun process(message: WeChatMessage) {
        val config = ports.config()
        if (!config.enabled || !message.isIncoming() || !message.isGroupChat() ||
            message.isSystem() || message.msgSvrId <= 0) return
        val self = ports.selfId()
        if (self.isBlank() || (message.selfWxId.isNotBlank() && message.selfWxId != self)) return
        val group = message.talker
        val sender = message.getSendTalker()
        if (!validSender(sender) || sender == self || sender == group || excluded(config, group, sender)) return
        if (!fresh(message.createTime, ports.now())) return
        // The shared PB parser can promote inline XML into msgSource. In ordinary text,
        // reject that ambiguous carrier rather than mistaking hand-typed XML for an @.
        if (message.isText() && INLINE_SOURCE.containsMatchIn(message.bodyContent())) return
        // Require metadata, never the model's content-only getMsgSource() fallback.
        if (message.msgSource.isBlank() ||
            WeChatMessage.classifyAtMention(message.msgSource, message.bodyContent(), self) !=
            WeChatMessage.AtMentionType.AT_ME) return
        val key = "$self|$group|${message.msgSvrId}"
        val lane = "$self|$group|$sender"
        if (ports.seen(key) || !pending.add(key)) return
        try {
            val now = ports.now()
            val last = lastReplies[lane]
            // First response is immediate. A burst from the same person cannot form a rapid ping loop.
            if (last != null && now - last < MIN_INTERVAL_MS) {
                ports.reserve(key, now)
                return
            }
            val fallback = config.replyText.ifBlank { DEFAULT_REPLY }.take(MAX_REPLY_CHARS)
            val text = if (config.aiEnabled) {
                try { ports.generate(config, message.bodyContent().take(MAX_INPUT_CHARS)).trim().ifBlank { fallback } }
                catch (error: Throwable) { report("AI生成失败，使用固定回复", error); fallback }
            } else fallback
            // A result belongs to this exact enabled interval, account and configuration only.
            if (closed || ports.selfId() != self || ports.config() != config ||
                !fresh(message.createTime, ports.now()) || ports.seen(key)) return
            if (!ports.reserve(key, ports.now())) return
            if (closed || ports.selfId() != self || ports.config() != config) return
            lastReplies[lane] = ports.now()
            if (!ports.send(group, sender, text.replace("\u0000", "").take(MAX_REPLY_CHARS).ifBlank { fallback }, config.hiddenAt)) {
                report("消息提交失败，本条消息保留去重记录", null)
            }
        } finally { pending.remove(key) }
    }

    private fun fresh(value: Long, now: Long): Boolean {
        if (value <= 0 || startedAt <= 0 || now <= 0) return false
        val time = if (value < 100_000_000_000L) value * 1000L else value
        return time >= startedAt - 1_000L && time >= now - FRESHNESS_MS && time <= now + FRESHNESS_MS
    }

    private fun excluded(config: MentionRetaliationConfig, group: String, sender: String) =
        group in config.excludedGroups || sender in config.excludedFriends

    private fun validSender(sender: String): Boolean = sender.isNotBlank() &&
        !sender.endsWith("@chatroom") && !sender.endsWith("@im.chatroom") &&
        sender != "notify@all" && sender != "announcement@all" &&
        sender.none { it.isWhitespace() || it.isISOControl() || it in "<>,;|" }

    private fun report(stage: String, error: Throwable?) {
        try { ports.report(stage, error) } catch (_: Throwable) { /* Diagnostics cannot trigger another reply. */ }
    }

    fun close() { closed = true }

    companion object {
        const val MIN_INTERVAL_MS = 3_000L
        private const val FRESHNESS_MS = 300_000L
        private const val MAX_REPLY_CHARS = 2_000
        private const val MAX_INPUT_CHARS = 8_000
        private const val DEFAULT_REPLY = "收到，请直接说事。"
        private val INLINE_SOURCE = Regex("(?:<|&lt;)\\s*msgsource\\b", RegexOption.IGNORE_CASE)
    }
}
