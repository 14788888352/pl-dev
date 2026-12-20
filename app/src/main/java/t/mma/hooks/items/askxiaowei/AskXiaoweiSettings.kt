package t.mma.hooks.items.askxiaowei

import android.content.Context
import t.mma.preferences.HchatStorage
import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

object AskXiaoweiSettings {
    const val ID = "ask_xiaowei"
    const val PREFS_NAME = "Hchat_ask_xiaowei_config"
    const val KEY_ENABLE = "ask_xiaowei_enable"
    const val DEFAULT_ENABLE = false

    fun preferences(context: Context) = HchatStorage.preferences(context, PREFS_NAME)

    fun isEnabled(context: Context): Boolean = preferences(context).getBoolean(KEY_ENABLE, DEFAULT_ENABLE)

    fun setEnabled(context: Context, enabled: Boolean): Boolean =
        preferences(context).edit().putBoolean(KEY_ENABLE, enabled).commit()
}

class AskXiaoweiSettingsProvider : SimpleFeatureSettingsProvider(
    AskXiaoweiSettings.ID,
    "长按问小微",
    "长按文字消息，点“问小微＋”提问或按文字描述生图",
    FeatureSettingsProvider.CATEGORY_ENHANCE,
    true
)
