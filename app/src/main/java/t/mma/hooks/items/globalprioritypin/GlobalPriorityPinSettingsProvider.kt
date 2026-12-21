package t.mma.hooks.items.globalprioritypin

import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

class GlobalPriorityPinSettingsProvider : SimpleFeatureSettingsProvider(
    GlobalPriorityPinSettings.ID,
    "超级对话置顶",
    "长按首页对话设置优先级，置顶和非置顶对话分别排序",
    FeatureSettingsProvider.CATEGORY_ENHANCE,
    true
)
