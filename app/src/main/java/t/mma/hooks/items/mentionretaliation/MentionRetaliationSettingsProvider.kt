package t.mma.hooks.items.mentionretaliation

import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

class MentionRetaliationSettingsProvider : SimpleFeatureSettingsProvider(
    MentionRetaliationFeature.ID,
    "恶意艾特反击",
    "群聊艾特自动回复，支持固定内容、独立 AI、隐藏艾特及排除群聊/好友",
    FeatureSettingsProvider.CATEGORY_ENHANCE,
    true
)
