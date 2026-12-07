package t.mma.hooks.items.mentionhighlight

import t.mma.hooks.api.model.WeChatMessage

/** Decisions live for one native binding only; no message or account cache. */
internal object MentionBindingLookup {
    fun needsStored(type: Int, talker: String, content: String, msgSource: String): Boolean =
        type <= 0 || talker.isBlank() || content.isBlank() ||
            WeChatMessage.parseAtUserList(msgSource).isEmpty()

    /** Native ranges already select the member by wire order; names are fallback only. */
    fun <T> fallbackNames(ids: List<String>, hasNativeRanges: Boolean, load: (String) -> T): Map<String, T> {
        if (hasNativeRanges) return emptyMap()
        val result = LinkedHashMap<String, T>()
        for (id in ids) if (!result.containsKey(id)) result[id] = load(id)
        return result
    }
}
