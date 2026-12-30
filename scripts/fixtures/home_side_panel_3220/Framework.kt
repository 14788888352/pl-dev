package t.mma.hooks.core
import de.robv.android.xposed.XC_MethodHook
class FeatureContext(private val host: android.content.Context) {
    fun hostContext() = host
    fun hostClassLoader(): ClassLoader = javaClass.classLoader
}
class HookRegistry {
    val entries = mutableListOf<XC_MethodHook.Unhook>()
    fun hook(method: java.lang.reflect.Method, callback: XC_MethodHook): XC_MethodHook.Unhook = XC_MethodHook.Unhook(method, callback).also { entries += it }
    fun unhook(hook: XC_MethodHook.Unhook) { entries -= hook }
    fun invoke(owner: Any, method: java.lang.reflect.Method, args: Array<Any?>, body: () -> Any?): Any? {
        val callbacks = entries.filter { it.method == method }.map { it.callback }
        val param = XC_MethodHook.MethodHookParam(owner, args)
        callbacks.forEach { it.beforeHookedMethod(param) }
        if (!param.early) param.result = body()
        callbacks.asReversed().forEach { it.afterHookedMethod(param) }
        return param.result
    }
    companion object { private val registry = HookRegistry(); fun get() = registry }
}
