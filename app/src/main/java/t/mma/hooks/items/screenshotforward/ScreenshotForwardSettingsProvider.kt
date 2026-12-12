package t.mma.hooks.items.screenshotforward

import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

class ScreenshotForwardSettingsProvider : SimpleFeatureSettingsProvider(
    ScreenshotForwardFeature.ID,
    "去掉转发截图",
    "隐藏微信截图后右下角的「转发截图」快捷入口，保留正常截图和消息转发",
    FeatureSettingsProvider.CATEGORY_ENHANCE,
    true
)
