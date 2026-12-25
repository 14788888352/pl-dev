package t.mma.hooks.items.chatinputmenu

import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

class ChatInputMenuSettingsProvider : SimpleFeatureSettingsProvider(
    ChatInputMenuSettings.ID,
    "聊天输入栏菜单",
    "长按加号或发送按钮，发送卡片、语音文件或使用天天动听处理本地音频",
    FeatureSettingsProvider.CATEGORY_PRACTICAL
)
