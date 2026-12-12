package t.mma.hooks.items.mentionretaliation

/** A detached snapshot: an in-flight AI result is discarded after any setting changes. */
internal data class MentionRetaliationConfig(
    val enabled: Boolean = false,
    val replyText: String = "收到，请直接说事。",
    val aiEnabled: Boolean = false,
    val aiBaseUrl: String = "",
    val aiApiKey: String = "",
    val aiModel: String = "",
    val aiPrompt: String = "根据对方的消息生成一句简短、直接的中文回复，只输出回复正文。",
    val hiddenAt: Boolean = false,
    val excludedGroups: Set<String> = emptySet(),
    val excludedFriends: Set<String> = emptySet()
)
