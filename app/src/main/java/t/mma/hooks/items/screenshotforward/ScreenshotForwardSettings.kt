package t.mma.hooks.items.screenshotforward

import android.content.Context
import t.mma.preferences.HchatStorage

object ScreenshotForwardSettings {
    const val PREFS_NAME = "Hchat_hide_screenshot_forward_config"
    const val KEY_ENABLE = "enable"
    const val DEFAULT_ENABLE = false

    fun isEnabled(context: Context): Boolean =
        HchatStorage.preferences(context, PREFS_NAME)
            .getBoolean(KEY_ENABLE, DEFAULT_ENABLE)
}
