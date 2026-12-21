package t.mma.hooks.items.groupbar

import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Member
import t.mma.hooks.core.HookRegistry
import t.mma.utils.HLog

/** Per-enable ownership. A late constructor callback cannot re-open a disposed registration. */
internal class GroupBarHooks {
    fun interface Callback {
        fun XC_MethodHook.MethodHookParam.run()
    }

    @Volatile private var closed = false
    private val handles = mutableListOf<XC_MethodHook.Unhook>()
    fun before(method: Member, priority: Int = 50, body: Callback) = install(method, priority, true, body)
    fun after(method: Member, priority: Int = 50, body: Callback) = install(method, priority, false, body)

    @Synchronized private fun install(method: Member, priority: Int, before: Boolean, body: Callback) {
        if (closed) return
        handles += HookRegistry.get().hook(method, object : XC_MethodHook(priority) {
            override fun beforeHookedMethod(param: MethodHookParam) { if (before) call(param) }
            override fun afterHookedMethod(param: MethodHookParam) { if (!before) call(param) }

            private fun call(param: MethodHookParam) {
                if (closed) return
                try {
                    with(body) { param.run() }
                } catch (error: Throwable) {
                    HLog.e("[Hchat:GroupBar] ${method.declaringClass.name}.${method.name}", error)
                }
            }
        })
    }

    @Synchronized fun close() {
        closed = true
        handles.asReversed().forEach { hook ->
            runCatching { HookRegistry.get().unhook(hook) }
                .onFailure { HLog.e("[Hchat:GroupBar] 卸载失败", it) }
        }
        handles.clear()
    }
}
