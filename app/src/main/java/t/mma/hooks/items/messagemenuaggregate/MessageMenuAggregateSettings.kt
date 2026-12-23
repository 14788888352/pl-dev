package t.mma.hooks.items.messagemenuaggregate

import android.content.Context
import t.mma.preferences.HchatStorage
import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

object MessageMenuAggregateSettings {
    const val ID = "message_menu_aggregate"
    const val PREFS_NAME = "Hchat_message_menu_aggregate_config"
    const val KEY_ENABLE = "message_menu_aggregate_enable"
    const val DEFAULT_ENABLE = true

    fun preferences(context: Context) = HchatStorage.preferences(context, PREFS_NAME)

    /** UI state is updated only after the synchronous write has succeeded. */
    fun setEnabled(context: Context, enabled: Boolean): Boolean = preferences(context).edit()
        .putBoolean(KEY_ENABLE, enabled).commit()

    /** Keep the previous explicit-save interaction on other host builds. */
    fun savesImmediately(context: Context): Boolean = runCatching {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo("com.tencent.mm", 0)
        @Suppress("DEPRECATION")
        info.versionName == "8.0.80" && info.versionCode == 3220
    }.getOrDefault(false)
}

class MessageMenuAggregateSettingsProvider : SimpleFeatureSettingsProvider(
    MessageMenuAggregateSettings.ID,
    "消息长按菜单项合并展示",
    "长按消息后，点“${t.mma.hooks.api.message.SingleMessageMenuAggregateApi.GROUP_TITLE}”查看这条消息可用的模块操作",
    FeatureSettingsProvider.CATEGORY_ENHANCE,
    true
)
