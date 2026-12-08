package t.mma.hooks.items.quoteai

import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

class QuoteAiSettingsProvider : SimpleFeatureSettingsProvider(
    QuoteAiFeature.ID,
    "引用问 AI",
    "引用消息后发送 #豆包 问题/改图要求，支持文字、识图与图片编辑",
    FeatureSettingsProvider.CATEGORY_ENHANCE,
    true
)
