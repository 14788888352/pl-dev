package t.mma.hooks.core

import android.content.Context
import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Method
import org.luckypray.dexkit.DexKitBridge

abstract class BaseFeature {
    private val releases = mutableListOf<() -> Unit>()
    abstract fun featureId(): String
    abstract fun name(): String
    protected open fun onFeatureInit(context: FeatureContext) {}
    protected abstract fun onFeatureInstall(context: FeatureContext)
    protected open fun onFeatureDestroy(context: FeatureContext) {}
    protected fun registerSettingsProvider(provider: Any?) {}
    protected fun trackResource(release: () -> Unit) { releases += release }
    fun onInit(context: FeatureContext) { onFeatureInit(context) }
    fun install(context: FeatureContext) { onFeatureInstall(context) }
    fun onDestroy(context: FeatureContext) {
        onFeatureDestroy(context)
        releases.asReversed().forEach { it() }
        releases.clear()
    }
}

class FeatureContext(private val host: Context, private val loader: ClassLoader,
                     private val bridge: DexKitBridge? = DexKitBridge(),
                     private val process: String = host.packageName) {
    private val manager = t.mma.dexkit.DexKitBridgeManager(bridge)
    fun hostContext() = host
    fun hostClassLoader() = loader
    fun dexKitManager() = manager
    fun loadPackageParam() = de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam(host.packageName, process)
}

object HookRegistry {
    val handles = mutableListOf<XC_MethodHook.Unhook>()
    val attempts = mutableMapOf<Method, Int>()
    val failures = mutableMapOf<Method, Int>()
    val unhookFailures = mutableMapOf<Method, Int>()
    fun get() = this
    fun hook(method: Method, callback: XC_MethodHook): XC_MethodHook.Unhook {
        attempts[method] = (attempts[method] ?: 0) + 1
        if ((failures[method] ?: 0) > 0) {
            failures[method] = failures.getValue(method) - 1
            error("Injected hook failure: $method")
        }
        return XC_MethodHook.Unhook(method, callback).also { handles += it }
    }
    fun unhook(handle: XC_MethodHook.Unhook) {
        if ((unhookFailures[handle.method] ?: 0) > 0) {
            unhookFailures[handle.method] = unhookFailures.getValue(handle.method) - 1
            error("Injected unhook failure: ${handle.method}")
        }
        handle.unhook()
    }
    fun active(method: Method? = null) = handles.count { it.active && (method == null || it.method == method) }
    fun fire(method: Method, receiver: Any?, vararg args: Any?, original: () -> Any?): Any? {
        val param = XC_MethodHook.MethodHookParam(receiver, method, arrayOf(*args))
        val selected = handles.filter { it.active && it.method == method }
        for (handle in selected) {
            handle.callback.beforeHookedMethod(param)
            if (param.hasResult) break
        }
        if (!param.hasResult) param.result = original()
        selected.asReversed().forEach { it.callback.afterHookedMethod(param) }
        return param.result
    }
}

object DexInstallScheduler {
    enum class Stage { EARLY, BRIDGE, WARMUP }
    var inQuery = 0
    val tickets = mutableListOf<Installation>()
    fun <T> queryDexKit(task: () -> T): T {
        inQuery++
        try { return task() } finally { inQuery-- }
    }
    class Installation(val key: String, val label: String, val stage: Stage, val priority: Int) : AutoCloseable {
        var closed = false
        var installed = false
        var attempts = 0
        var installer: (() -> Boolean)? = null
        fun schedule(installer: () -> Boolean) { if (!closed && !installed) this.installer = installer }
        fun pump() {
            if (!closed && !installed && attempts < 7) {
                val action = installer ?: return
                attempts++
                installed = queryDexKit(action)
            }
        }
        override fun close() { closed = true; installer = null }
    }
    fun installation(key: String, label: String = key, stage: Stage = Stage.BRIDGE, priority: Int = 0): Installation =
        Installation(key, label, stage, priority).also { tickets += it }
    fun schedule(key: String, label: String = key, stage: Stage = Stage.BRIDGE, priority: Int = 0, installer: () -> Boolean) {
        installation(key, label, stage, priority).schedule(installer)
    }
    fun pump() { tickets.toList().forEach { it.pump() } }
}
