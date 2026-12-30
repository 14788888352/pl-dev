package t.mma.hooks.core

import android.app.Application
import android.content.Context

class LoadParam(val processName: String = "com.tencent.mm", val packageName: String = "com.tencent.mm")
class FeatureContext(val app: Application = Application(), val loader: ClassLoader = FeatureContext::class.java.classLoader) {
    fun hostClassLoader() = loader
    fun hostContext(): Context = app
    fun loadPackageParam() = LoadParam()
    fun dexKitManager() = DexKitManager()
}
class DexKitManager { fun <T> withCurrentBridge(block: (Any?) -> T): T = block(null) }
open class BaseFeature {
    open fun featureId() = ""
    open fun name() = ""
    open fun onFeatureInit(context: FeatureContext) {}
    open fun onFeatureInstall(context: FeatureContext) {}
    fun registerSettingsProvider(provider: Any, enabled: () -> Boolean) {}
    fun trackResource(close: () -> Unit) {}
}
