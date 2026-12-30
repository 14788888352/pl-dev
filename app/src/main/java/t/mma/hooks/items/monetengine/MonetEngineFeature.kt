/*
 * Adapted from Ujhhgtg/WeKit commit e09e52aabbfbf8370c1b149371821c76258c6c5d.
 * Licensed under GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
 */
package t.mma.hooks.items.monetengine

import android.app.Application
import android.content.Context
import android.os.Build
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.FeatureContext
import t.mma.preferences.TermsGate
import t.mma.utils.HLog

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

    companion object {
        const val ID = "monet_engine"

        /** Only the verified build gets a synchronous, cache-only startup barrier. */
        @JvmStatic
        fun installEarly8080(context: Context, loader: ClassLoader) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
            try {
                val app = (context.applicationContext ?: context) as? Application ?: return
                if (app.packageName != "com.tencent.mm" || Application.getProcessName() != app.packageName) return
                val info = app.packageManager.getPackageInfo(app.packageName, 0)
                if (info.versionName != "8.0.80" || info.longVersionCode != 3220L || !TermsGate.isAccepted(app)) return
                MonetRuntime.installEarly(app, loader)
            } catch (error: Throwable) {
                HLog.e("[Hchat:monet_engine] 早期缓存恢复失败", error)
            }
        }
    }
}
