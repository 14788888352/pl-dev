package de.robv.android.xposed

import java.lang.reflect.Method

open class XC_MethodHook {
    open fun beforeHookedMethod(param: MethodHookParam) {}
    open fun afterHookedMethod(param: MethodHookParam) {}
    class MethodHookParam(val thisObject: Any?, val method: Method, val args: Array<Any?>) {
        var hasResult = false
        var result: Any? = null
            set(value) { field = value; hasResult = true }
        fun hasThrowable() = false
    }
    class Unhook(val method: Method, val callback: XC_MethodHook) {
        var active = true
        fun unhook() { active = false }
    }
}

object XposedBridge {
    fun log(message: String) { println("XPOSED $message") }
}
