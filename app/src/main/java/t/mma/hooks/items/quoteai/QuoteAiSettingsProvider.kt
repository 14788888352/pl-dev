package t.mma.hooks.items.quoteai

import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

class QuoteAiSettingsProvider : SimpleFeatureSettingsProvider(
    QuoteAiFeature.ID,
    "引用问 AI",
    "引用后 #豆包 聊天/识图，#豆饱 生图/改图；两组关键词可独立设置",
    FeatureSettingsProvider.CATEGORY_ENHANCE,
    true
)
