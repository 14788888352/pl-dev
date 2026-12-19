package de.robv.android.xposed

open class XC_MethodHook {
    open fun beforeHookedMethod(param: MethodHookParam) {}
    open fun afterHookedMethod(param: MethodHookParam) {}
    class MethodHookParam {
        var args: Array<Any?>? = null
        var thisObject: Any? = null
        fun setResult(value: Any?) {}
    }
}
