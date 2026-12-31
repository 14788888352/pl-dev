package de.robv.android.xposed

import java.lang.reflect.Member

/** Compile/recording boundary only: startup must never reach hook installation. */
open class XC_MethodHook {
    class MethodHookParam(val thisObject: Any?, val args: Array<Any?>) {
        private val extras = HashMap<String, Any?>()
        fun setObjectExtra(key: String, value: Any?) { extras[key] = value }
        fun getObjectExtra(key: String) = extras[key]
        fun hasThrowable() = false
    }
    open fun beforeHookedMethod(param: MethodHookParam) {}
    open fun afterHookedMethod(param: MethodHookParam) {}
    class Unhook {
        fun unhook() {}
    }
}
object XposedBridge {
    val hooks = mutableListOf<Member>()
    fun hookMethod(member: Member, callback: XC_MethodHook) = XC_MethodHook.Unhook().also { hooks += member }
}
