/*
 * Adapted from Ujhhgtg/WeKit commit e09e52aabbfbf8370c1b149371821c76258c6c5d.
 * Licensed under GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
 */
package t.mma.hooks.items.monetengine

import android.app.Application
import android.os.Build
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.FeatureContext

class MonetEngineFeature : BaseFeature() {
    override fun featureId() = ID
    override fun name() = "莫奈引擎"

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(MonetEngineSettingsProvider()) {
            MonetEngineSettings.isEnabled(context.hostContext())
        }
    }

    override fun onFeatureInstall(context: FeatureContext) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        if (context.loadPackageParam().processName != context.loadPackageParam().packageName) return
        val app = (context.hostContext().applicationContext ?: context.hostContext()) as? Application ?: return
        val runtime = MonetRuntime(app, context)
        trackResource { runtime.close() }
        runtime.start()
    }

    companion object { const val ID = "monet_engine" }
}
