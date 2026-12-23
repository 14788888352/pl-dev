package t.mma.hooks.items.quoteai

import t.mma.hooks.api.model.WeChatMessage

/** The trigger token selects the connection; user prose cannot switch a chat to an image task. */
internal object QuoteAiTrigger {
    data class Command(val question: String, val editImage: Boolean, val generateImage: Boolean = false)

    /** Only the native trigger claims a quote; ordinary quoted conversation stays untouched. */
    fun nativeCommand(message: WeChatMessage, keyword: String = "#小微"): Command? {
        if (!message.isOutgoing() || !message.isQuote()) return null
        val quote = message.getQuoteMsg() ?: return null
        val token = keyword.trim()
        if (token.isBlank() || token.length > 40 || token.any(Char::isWhitespace)) return null
        val title = quote.title.trimStart()
        if (!title.startsWith(token)) return null
        // Native commands also accept '#小微问题' and '#小微+问题'. Do not apply
        // the external-model keyword parser, which requires a word separator.
        val question = title.substring(token.length).trimStart()
            .trimStart('：', ':', '，', ',', '+', '＋').trim()
        if (question.isBlank()) return null
        val hasImage = (quote.type and 0xffff) in setOf(3, 47)
        // Native owns interpretation and output modality. A phrase such as
        // “生成图片” must not make Runtime discard the selected quote's context.
        return Command(question, editImage = hasImage)
    }

    fun match(
        message: WeChatMessage,
        keyword: String,
        imageKeyword: String = QuoteAiSettings.DEFAULT_IMAGE_KEYWORD
    ): Command? {
        if (!message.isOutgoing() || !message.isQuote()) return null
        if (QuoteAiSettings.keywordsValidationError(keyword, imageKeyword) != null) return null
        val quote = message.getQuoteMsg() ?: return null
        val title = quote.title.trimStart()
        questionAfter(title, keyword.trim())?.let { return Command(it, editImage = false, generateImage = false) }
        val question = questionAfter(title, imageKeyword.trim()) ?: return null
        val hasImage = (quote.type and 0xffff) in setOf(3, 47)
        val generate = !hasImage || wantsFreshImage(question)
        return Command(question, editImage = !generate, generateImage = generate)
    }

    private fun questionAfter(title: String, token: String): String? {
        if (token.isBlank() || !title.startsWith(token)) return null
        val suffix = title.substring(token.length)
        if (suffix.isNotEmpty() && !suffix.first().isWhitespace() && suffix.first() !in "：:，,") return null
        return suffix.trimStart().trimStart('：', ':', '，', ',').trim()
    }

    fun isFresh(createTime: Long, startedAt: Long, now: Long): Boolean {
        val millis = if (createTime in 1..99_999_999_999L) createTime * 1000L else createTime
        return millis > 0L && millis >= startedAt - 1_000L &&
            millis >= now - 60_000L && millis <= now + 30_000L
    }

    private fun wantsFreshImage(question: String): Boolean {
        val text = question.trimStart()
        if (text.startsWith("/generate ", true) || text.equals("/generate", true)) return true
        return Regex("^(请|帮我|麻烦)?\\s*(生图|生新图|生成新图|全新生成|从零生成|重新生成一张|画一张|画个|生成一张|生成图片|生成图像)")
            .containsMatchIn(text)
    }
}

/** Stable, bounded, process-wide identities survive toggling the feature. */
internal object QuoteAiClaims {
    private val claimed = LinkedHashMap<String, Long>()

    @Synchronized
    fun claim(account: String, talker: String, msgId: Long, now: Long): Boolean {
        if (account.isBlank() || talker.isBlank() || msgId <= 0L) return false
        val iterator = claimed.entries.iterator()
        while (iterator.hasNext()) if (now - iterator.next().value > 24 * 60 * 60_000L) iterator.remove()
        val key = "$account\n$talker\n$msgId"
        if (claimed.containsKey(key)) return false
        claimed[key] = now
        while (claimed.size > 1024) claimed.remove(claimed.keys.first())
        return true
    }
}
