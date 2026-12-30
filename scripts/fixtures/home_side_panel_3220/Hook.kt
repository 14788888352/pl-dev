package de.robv.android.xposed
open class XC_MethodHook {
    open fun beforeHookedMethod(param: MethodHookParam) {}
    open fun afterHookedMethod(param: MethodHookParam) {}
    class MethodHookParam(val thisObject: Any?, val args: Array<Any?>) {
        var early = false
        var result: Any? = null
            set(value) { field = value; early = true }
    }
    class Unhook(val method: java.lang.reflect.Method, val callback: XC_MethodHook)
}
