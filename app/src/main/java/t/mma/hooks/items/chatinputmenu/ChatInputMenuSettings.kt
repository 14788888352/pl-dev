package t.mma.hooks.items.chatinputmenu

import android.content.Context
import android.content.SharedPreferences
import t.mma.preferences.HchatStorage

internal enum class ChatInputAction(val key: String, val title: String) {
    CARD(ChatInputMenuSettings.KEY_CARD, "发送卡片消息"),
    VOICE(ChatInputMenuSettings.KEY_VOICE, "发送语音文件")
}

object ChatInputMenuSettings {
    const val ID = "chat_input_long_press_menu"
    const val PREFS_NAME = "Hchat_chat_input_menu_config"
    const val KEY_ENABLE = "enable"
    const val DEFAULT_ENABLE = false
    const val KEY_CARD = "send_card_message"
    const val KEY_VOICE = "send_voice_file"

    // Existing installations only had a master switch. Preserve their two menu slots;
    // a newly configured menu starts with both providers off, like WeKit.
    fun itemEnabled(preferences: SharedPreferences, key: String): Boolean =
        preferences.getBoolean(key, preferences.getBoolean(KEY_ENABLE, DEFAULT_ENABLE))

    internal fun actions(preferences: SharedPreferences): List<ChatInputAction> =
        ChatInputAction.entries.filter { itemEnabled(preferences, it.key) }

    fun preferences(context: Context): SharedPreferences =
        HchatStorage.preferences(context, PREFS_NAME)
}
