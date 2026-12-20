package t.mma.hooks.items.quoteai

import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

class QuoteAiSettingsProvider : SimpleFeatureSettingsProvider(
    QuoteAiFeature.ID,
    "引用问 AI",
    "引用后用 #豆包 聊天或识图、#豆饱 生图或改图，也可开启长按问豆包",
    FeatureSettingsProvider.CATEGORY_ENHANCE,
    true
)
