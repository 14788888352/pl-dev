package t.mma.hooks.items.encryptedbadge

import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

class EncryptedMessageBadgeProvider : SimpleFeatureSettingsProvider(
    EncryptedMessageBadgeFeature.ID,
    "加密消息标记",
    "在加密文本、语音、图片和伪装附件右上角显示锁标记",
    FeatureSettingsProvider.CATEGORY_PRACTICAL
)
