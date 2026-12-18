package t.mma.hooks.items.globalprioritypin

import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

class GlobalPriorityPinSettingsProvider : SimpleFeatureSettingsProvider(
    GlobalPriorityPinSettings.ID,
    "全局会话优先级置顶",
    "跨聊天分组和列表筛选优先显示指定会话，并管理置顶顺序",
    FeatureSettingsProvider.CATEGORY_ENHANCE,
    true
)
