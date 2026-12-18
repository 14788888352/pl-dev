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
}

class MessageMenuAggregateSettingsProvider : SimpleFeatureSettingsProvider(
    MessageMenuAggregateSettings.ID,
    "消息长按菜单聚合",
    "把 Hchat 添加的消息长按操作收纳到“${t.mma.hooks.api.message.SingleMessageMenuAggregateApi.GROUP_TITLE}”分组",
    FeatureSettingsProvider.CATEGORY_ENHANCE,
    true
)
