package t.mma.hooks.items.sendcardvoice

import android.content.Context
import t.mma.preferences.HchatStorage

/** Settings owned by the chat card/voice sender. */
object SendCardVoiceSettings {
    const val ID = "send_card_voice"
    const val PREFS_NAME = "Hchat_send_card_voice_config"
    const val KEY_ENABLE = "enable"
    const val DEFAULT_ENABLE = true

    fun preferences(context: Context) = HchatStorage.preferences(context, PREFS_NAME)

    fun isEnabled(context: Context): Boolean =
        preferences(context).getBoolean(KEY_ENABLE, DEFAULT_ENABLE)
}
