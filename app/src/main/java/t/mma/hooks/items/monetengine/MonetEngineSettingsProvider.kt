package t.mma.hooks.items.monetengine

import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

class MonetEngineSettingsProvider : SimpleFeatureSettingsProvider(
    MonetEngineFeature.ID,
    "莫奈引擎",
    "从壁纸或种子颜色生成调色板，可同时为微信原生控件着色",
    FeatureSettingsProvider.CATEGORY_PRACTICAL
)
