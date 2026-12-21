package t.mma.hooks.items.conversationlistbeauty

import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

class ConversationListBeautySettingsProvider : SimpleFeatureSettingsProvider(
    ConversationListBeautySettings.ID,
    "美化对话列表",
    "为会话列表提供岛式布局、未读突出和分隔线设置",
    FeatureSettingsProvider.CATEGORY_ENHANCE,
    true
)
