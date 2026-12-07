package t.mma.hooks.items.encryptedbadge

import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

class EncryptedMessageBadgeProvider : SimpleFeatureSettingsProvider(
    EncryptedMessageBadgeFeature.ID,
    "加密消息标记",
    "在加密消息和引用预览的对称上角显示锁标记",
    FeatureSettingsProvider.CATEGORY_PRACTICAL
)
