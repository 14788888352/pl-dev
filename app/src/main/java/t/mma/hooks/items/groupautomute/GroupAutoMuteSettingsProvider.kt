package t.mma.hooks.items.groupautomute

import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

class GroupAutoMuteSettingsProvider : SimpleFeatureSettingsProvider(
    GroupAutoMuteFeature.ID,
    "加入群聊自动免打扰",
    "仅对启用后新加入的群聊开启微信原生免打扰",
    FeatureSettingsProvider.CATEGORY_ENHANCE,
    true
)
