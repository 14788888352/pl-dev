package t.mma.hooks.items.mentionhighlight

import android.content.Context
import t.mma.preferences.HchatStorage

object MentionHighlightSettings {
    const val PREFS_NAME = "Hchat_mention_highlight_config"
    const val KEY_ENABLE = "mention_highlight_enable"
    const val KEY_COLOR = "mention_highlight_color"
    const val KEY_CAPSULE_COLOR = "mention_highlight_capsule_color"
    const val DEFAULT_COLOR = "#FFFF0000,#FFFF0000"
    const val DEFAULT_CAPSULE_COLOR = "#22FF0000"

    fun parseColors(value: String?): Pair<Int, Int> {
        val parts = value.orEmpty().split(',').map { cleanColor(it) }.filter { it.isNotEmpty() }
        val start = parts.firstOrNull() ?: "#FFFF0000"
        val end = parts.getOrNull(1) ?: start
        return runCatching { android.graphics.Color.parseColor(start) to android.graphics.Color.parseColor(end) }
            .getOrDefault(android.graphics.Color.RED to android.graphics.Color.RED)
    }

    fun cleanColorSpec(value: String?): String {
        val parts = value.orEmpty().split(',').map { cleanColor(it) }.filter { it.isNotEmpty() }.take(2)
        if (parts.isEmpty()) return ""
        return if (parts.size == 1) "${parts[0]},${parts[0]}" else "${parts[0]},${parts[1]}"
    }

    fun cleanColor(value: String?): String {
        val raw = value.orEmpty().trim()
        if (raw.isEmpty()) return ""
        val normalized = if (raw.startsWith("#")) raw else "#$raw"
        val hex = normalized.substring(1)
        if (hex.length != 6 && hex.length != 8) return ""
        if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return ""
        return "#${hex.uppercase()}"
    }

    fun cleanCapsuleColor(value: String?): String {
        val cleaned = cleanColor(value)
        if (cleaned.isEmpty()) return ""
        return if (cleaned.length == 7) "#FF${cleaned.substring(1)}" else cleaned
    }

    fun withCapsuleOpacity(value: String?, percent: Int): String {
        val cleaned = cleanCapsuleColor(value).ifEmpty { DEFAULT_CAPSULE_COLOR }
        val alpha = ((percent.coerceIn(0, 100) * 255 + 50) / 100)
            .toString(16).padStart(2, '0').uppercase()
        return "#$alpha${cleaned.takeLast(6)}"
    }

    fun capsuleOpacityPercent(value: String?): Int {
        val color = parseCapsuleColor(value)
        return (android.graphics.Color.alpha(color) * 100 + 127) / 255
    }

    fun parseCapsuleColor(value: String?): Int {
        val normalized = cleanCapsuleColor(value).ifEmpty { DEFAULT_CAPSULE_COLOR }
        return runCatching { android.graphics.Color.parseColor(normalized) }
            .getOrDefault(android.graphics.Color.parseColor(DEFAULT_CAPSULE_COLOR))
    }

    fun preferences(context: Context) = HchatStorage.preferences(context, PREFS_NAME)
}
