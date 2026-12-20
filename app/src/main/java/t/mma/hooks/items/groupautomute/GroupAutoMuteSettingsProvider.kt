package t.mma.hooks.items.groupautomute

import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

class GroupAutoMuteSettingsProvider : SimpleFeatureSettingsProvider(
    GroupAutoMuteFeature.ID,
    "加入群聊自动免打扰",
    "加入新的群聊后自动开启消息免打扰",
    FeatureSettingsProvider.CATEGORY_ENHANCE,
    true
)
