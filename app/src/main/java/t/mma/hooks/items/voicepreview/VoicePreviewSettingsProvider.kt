package t.mma.hooks.items.voicepreview

import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

class VoicePreviewSettingsProvider : SimpleFeatureSettingsProvider(
    VoicePreviewFeature.ID,
    "语音面板接管",
    "独立播放面板、真实时长检测与语音接管",
    FeatureSettingsProvider.CATEGORY_ENHANCE
)
