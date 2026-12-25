package t.mma.hooks.items.chatinputmenu

import android.content.Context
import android.content.SharedPreferences
import t.mma.preferences.HchatStorage

internal enum class ChatInputAction(val key: String, val title: String) {
    CARD(ChatInputMenuSettings.KEY_CARD, "发送卡片消息"),
    VOICE(ChatInputMenuSettings.KEY_VOICE, "发送语音文件"),
    MUSIC(ChatInputMenuSettings.KEY_MUSIC, "天天动听")
}

object ChatInputMenuSettings {
    const val ID = "chat_input_long_press_menu"
    const val PREFS_NAME = "Hchat_chat_input_menu_config"
    const val KEY_ENABLE = "enable"
    const val DEFAULT_ENABLE = false
    const val KEY_CARD = "send_card_message"
    const val KEY_VOICE = "send_voice_file"
    const val KEY_MUSIC = "tiantian_music"
    const val KEY_BUBBLE_TRANSPARENCY = "bubble_transparency"
    const val KEY_BUBBLE_BACKGROUND = "bubble_background"
    const val KEY_BUBBLE_CAPSULE = "bubble_capsule"
    const val KEY_BUBBLE_FOREGROUND = "bubble_foreground"
    const val DEFAULT_BUBBLE_TRANSPARENCY = 10

    internal data class Appearance(
        val transparency: Int = DEFAULT_BUBBLE_TRANSPARENCY,
        val background: String = "",
        val capsule: String = "",
        val foreground: String = ""
    ) {
        fun colors(dark: Boolean): Colors {
            val alpha = (255 * (100 - transparency.coerceIn(0, 100)) + 50) / 100
            fun color(value: String, fallback: Int, opacity: Int): Int {
                val rgb = normalizeColor(value).takeIf { it.isNotEmpty() }
                    ?.drop(1)?.toIntOrNull(16) ?: fallback
                return (opacity shl 24) or (rgb and 0xffffff)
            }
            return Colors(
                color(background, if (dark) 0x27302a else 0xeef6ef, alpha),
                color(capsule, if (dark) 0x445249 else 0xffffff, alpha),
                color(foreground, if (dark) 0xeef5f0 else 0x1d3025, 255)
            )
        }
    }

    internal data class Colors(val background: Int, val capsule: Int, val foreground: Int)

    // One opacity control owns both surfaces; an imported ARGB value contributes RGB only.
    fun normalizeColor(value: String): String {
        val text = value.trim()
        if (!Regex("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?").matches(text)) return ""
        return "#" + text.takeLast(6).uppercase()
    }

    internal fun appearance(preferences: SharedPreferences): Appearance = Appearance(
        runCatching { preferences.getInt(KEY_BUBBLE_TRANSPARENCY, DEFAULT_BUBBLE_TRANSPARENCY) }
            .getOrDefault(DEFAULT_BUBBLE_TRANSPARENCY).coerceIn(0, 100),
        readColor(preferences, KEY_BUBBLE_BACKGROUND),
        readColor(preferences, KEY_BUBBLE_CAPSULE),
        readColor(preferences, KEY_BUBBLE_FOREGROUND)
    )

    private fun readColor(preferences: SharedPreferences, key: String): String =
        normalizeColor(runCatching { preferences.getString(key, "") }.getOrNull().orEmpty())

    // Existing installations only had a master switch. Preserve their two menu slots;
    // a newly configured menu starts with both providers off, like WeKit.
    fun itemEnabled(preferences: SharedPreferences, key: String): Boolean =
        preferences.getBoolean(key, preferences.getBoolean(KEY_ENABLE, DEFAULT_ENABLE))

    internal fun actions(preferences: SharedPreferences, includeMusic: Boolean = true): List<ChatInputAction> =
        ChatInputAction.entries.filter { action ->
            if (action == ChatInputAction.MUSIC) {
                includeMusic && runCatching { preferences.getBoolean(KEY_MUSIC, false) }.getOrDefault(false)
            } else {
                itemEnabled(preferences, action.key)
            }
        }

    fun preferences(context: Context): SharedPreferences =
        HchatStorage.preferences(context, PREFS_NAME)
}
