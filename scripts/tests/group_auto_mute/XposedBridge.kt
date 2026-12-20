package de.robv.android.xposed

import java.lang.reflect.Member

object XposedBridge {
    var callback: XC_MethodHook? = null
    var method: Member? = null
    fun hookMethod(target: Member, hook: XC_MethodHook): XC_MethodHook.Unhook {
        check(callback == null)
        callback = hook
        method = target
        return XC_MethodHook.Unhook { check(callback === hook); callback = null; method = null }
    }
}
