package t.mma.hooks.items.quoteai

import t.mma.hooks.api.model.WeChatMessage

/** Pure matching policy shared by the database observer and regression fixtures. */
internal object QuoteAiTrigger {
    data class Command(val question: String, val editImage: Boolean, val generateImage: Boolean = false)

    fun match(message: WeChatMessage, keyword: String): Command? {
        if (!message.isOutgoing() || !message.isQuote()) return null
        val title = message.getQuoteMsg()?.title ?: return null
        val token = keyword.trim()
        val trimmed = title.trimStart()
        if (token.isBlank() || !trimmed.startsWith(token)) return null
        val suffix = trimmed.substring(token.length)
        if (suffix.isNotEmpty() && !suffix.first().isWhitespace() && suffix.first() !in "：:，,") return null
        val question = suffix.trimStart()
            .trimStart('：', ':', '，', ',').trim()
        return Command(question, wantsImageEdit(question), wantsFreshImage(question))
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

    /** Natural editing requests work without a second command or UI selection. */
    private fun wantsImageEdit(question: String): Boolean {
        val explicit = question.trimStart().lowercase()
        if (explicit.startsWith("/edit ") || explicit == "/edit") return true
        // Identification questions stay on the multimodal conversation protocol.
        if (Regex("怎么|如何|怎样|为什么|是什么|什么风格|什么颜色|哪里|有没有|是否").containsMatchIn(question)) return false
        return Regex(
            "改图|修图|编辑.{0,4}(图|照片)|重绘|重新画|重画|扩图|扩画|抠图|扣图|上色|" +
                "去水印|去掉|去除|移除|删掉|擦掉|替换|换成|改成|变成|换个|换一[个种]|戴上|穿上|换上|" +
                "背景.{0,3}(换|改)|[换改].{0,4}背景|美化|美颜|磨皮|调色|变清晰|高清化|" +
                "卡通|动漫|风格|生成.{0,6}(图|照片)|添加|加上|加个|加一[个只条]|" +
                "\\b(edit|redraw|repaint|inpaint|outpaint|remove|replace|transform|add|change)\\b",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(question)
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
