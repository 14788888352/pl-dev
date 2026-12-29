package de.robv.android.xposed

import java.lang.reflect.Member
import java.lang.reflect.Method

open class XC_MethodHook {
    open fun beforeHookedMethod(param: MethodHookParam) {}
    open fun afterHookedMethod(param: MethodHookParam) {}
    class MethodHookParam(val method: Member, val thisObject: Any?, val args: Array<Any?>) {
        private var value: Any? = null
        var early = false
        var result: Any?
            get() = value
            set(result) { value = result; early = true }
        var throwable: Throwable? = null
        private val extras = HashMap<String, Any?>()
        fun hasThrowable() = throwable != null
        fun setObjectExtra(key: String, value: Any?) { extras[key] = value }
        fun getObjectExtra(key: String) = extras[key]
    }
    class Unhook(val member: Member, val callback: XC_MethodHook) {
        fun unhook() { Hooks.callbacks[member]?.remove(callback) }
    }
}

object Hooks {
    val callbacks = HashMap<Member, MutableList<XC_MethodHook>>()
    var registrations = 0
    var failRegistration = 0
    var failure: Throwable = IllegalStateException("synthetic hook failure")
    fun hook(member: Member, callback: XC_MethodHook): XC_MethodHook.Unhook {
        if (++registrations == failRegistration) throw failure
        callbacks.getOrPut(member) { ArrayList() }.add(callback)
        return XC_MethodHook.Unhook(member, callback)
    }
    fun count() = callbacks.values.sumOf { it.size }
    fun reset() { callbacks.clear(); registrations = 0; failRegistration = 0; failure = IllegalStateException("synthetic hook failure") }
    fun run(method: Member, receiver: Any?, args: Array<Any?>, original: () -> Any?): Any? {
        val param = XC_MethodHook.MethodHookParam(method, receiver, args)
        val before = callbacks[method]?.toList() ?: emptyList()
        val entered = ArrayList<XC_MethodHook>()
        for (callback in before) {
            entered.add(callback); callback.beforeHookedMethod(param)
            if (param.early) break
        }
        if (!param.early) try { param.result = original() } catch (error: Throwable) { param.throwable = error }
        for (callback in entered.asReversed()) callback.afterHookedMethod(param)
        param.throwable?.let { throw it }
        return param.result
    }
}
