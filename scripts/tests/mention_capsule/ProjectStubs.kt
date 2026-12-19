package t.mma.hooks.core

import android.content.Context
import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Method

open class BaseFeature {
    open fun featureId() = ""
    open fun name() = ""
    open fun onFeatureInit(context: FeatureContext) {}
    open fun onFeatureInstall(context: FeatureContext) {}
    fun registerSettingsProvider(value: Any, enabledCheck: () -> Boolean) {}
}
class FeatureContext(private val host: Context) {
    fun hostContext() = host
    fun hostClassLoader(): ClassLoader = javaClass.classLoader
    fun dexKitManager() = DexManager()
}
class DexManager { fun <T> withCurrentBridge(block: (Bridge) -> T): T = block(Bridge()) }
class Bridge { fun findMethod(query: org.luckypray.dexkit.query.FindMethod) = emptyList<MethodData>() }
class MethodData { fun getMethodInstance(loader: ClassLoader): Method = error("unused") }
object DexInstallScheduler { fun schedule(id: String, name: String, work: () -> Boolean) {} }
class HookRegistry {
    fun hook(method: Method, callback: XC_MethodHook): Any? = null
    companion object { fun get() = HookRegistry() }
}
