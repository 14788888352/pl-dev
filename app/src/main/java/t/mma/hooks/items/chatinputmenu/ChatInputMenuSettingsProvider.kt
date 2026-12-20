package t.mma.hooks.items.chatinputmenu

import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

class ChatInputMenuSettingsProvider : SimpleFeatureSettingsProvider(
    ChatInputMenuSettings.ID,
    "聊天输入栏菜单",
    "长按加号或发送按钮，发送卡片消息或语音文件",
    FeatureSettingsProvider.CATEGORY_PRACTICAL
)
