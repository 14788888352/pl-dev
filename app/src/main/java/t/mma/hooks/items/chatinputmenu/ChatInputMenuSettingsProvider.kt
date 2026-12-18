package t.mma.hooks.items.chatinputmenu

import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

class ChatInputMenuSettingsProvider : SimpleFeatureSettingsProvider(
    ChatInputMenuSettings.ID,
    "输入栏长按菜单",
    "长按输入栏的发送或加号按钮，发送联系人名片或本地语音文件",
    FeatureSettingsProvider.CATEGORY_PRACTICAL
)
