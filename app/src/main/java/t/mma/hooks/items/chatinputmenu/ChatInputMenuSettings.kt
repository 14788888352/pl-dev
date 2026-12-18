package t.mma.hooks.items.chatinputmenu

import android.content.Context
import android.content.SharedPreferences
import t.mma.preferences.HchatStorage

object ChatInputMenuSettings {
    const val ID = "chat_input_long_press_menu"
    const val PREFS_NAME = "Hchat_chat_input_menu_config"
    const val KEY_ENABLE = "enable"
    const val DEFAULT_ENABLE = false

    fun preferences(context: Context): SharedPreferences =
        HchatStorage.preferences(context, PREFS_NAME)
}
