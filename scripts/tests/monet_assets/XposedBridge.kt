package de.robv.android.xposed

import java.lang.reflect.Member

object XposedBridge {
    val hooks = mutableMapOf<Member, XC_MethodHook>()
    var reject: String? = null
    fun hookMethod(method: Member, callback: XC_MethodHook): XC_MethodHook.Unhook {
        check(method.name != reject)
        check(hooks.put(method, callback) == null)
        return XC_MethodHook.Unhook { hooks.remove(method) }
    }
}
