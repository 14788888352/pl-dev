package t.mma.hooks.items.monetengine

import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

class MonetEngineSettingsProvider : SimpleFeatureSettingsProvider(
    MonetEngineFeature.ID,
    "莫奈引擎",
    "跟随主题色实时调整微信界面、聊天气泡和圆角，需要 Android 11 或更高版本",
    FeatureSettingsProvider.CATEGORY_PRACTICAL
)
