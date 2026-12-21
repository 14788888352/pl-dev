// Adapted from Ujhhgtg/WeKit commit e09e52aabbfbf8370c1b149371821c76258c6c5d.
// Licensed under GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
package t.mma.hooks.items.globalbackground

import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.PreferenceRuntimeOwner
import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

class GlobalBackgroundSettingsProvider : SimpleFeatureSettingsProvider(
    GlobalBackgroundFeature.ID, "应用全局背景", "将微信背景全局替换为图片", FeatureSettingsProvider.CATEGORY_PRACTICAL, true
)

class GlobalBackgroundFeature : BaseFeature() {
    companion object { const val ID = "global_background" }
    override fun featureId() = ID
    override fun name() = "应用全局背景"
    override fun isEnabled(context: FeatureContext) = true

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(GlobalBackgroundSettingsProvider())
    }

    override fun onFeatureInstall(context: FeatureContext) {
        if (context.loadPackageParam().processName != context.loadPackageParam().packageName) return
        val settings = GlobalBackgroundSettings
        val prefs = settings.preferences(context.hostContext())
        val owner = PreferenceRuntimeOwner(
            prefs = prefs,
            keys = setOf(settings.KEY_ENABLE, settings.KEY_STATUS, settings.KEY_IMAGE, settings.KEY_REVISION),
            enabled = {
                prefs.getBoolean(settings.KEY_ENABLE, false) &&
                    (settings.configured(prefs) || prefs.getBoolean(settings.KEY_STATUS, false))
            },
            create = { scope ->
                val runtime = GlobalBackgroundRuntime(context)
                scope.register { runtime.close() }
                runtime.start()
            },
            onError = { logError("全局背景启停失败", it) }
        )
        trackResource { owner.close() }
        owner.start()
    }
}
