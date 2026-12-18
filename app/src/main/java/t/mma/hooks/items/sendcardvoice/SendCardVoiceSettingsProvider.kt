package t.mma.hooks.items.sendcardvoice

import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

class SendCardVoiceSettingsProvider : SimpleFeatureSettingsProvider(
    SendCardVoiceSettings.ID,
    "发送名片和语音文件",
    "在聊天工具栏选择联系人名片或本地语音文件发送",
    FeatureSettingsProvider.CATEGORY_ENHANCE,
    true
)
