package t.mma.hooks.core
import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Member
class HookRegistry {
    val handles = mutableListOf<XC_MethodHook.Unhook>()
    fun hook(member: Member, callback: XC_MethodHook): XC_MethodHook.Unhook = XC_MethodHook.Unhook(member, callback).also { handles.add(it) }
    fun unhook(handle: XC_MethodHook.Unhook) { handles.remove(handle) }
    companion object {
        private val registry = HookRegistry()
        @JvmStatic fun get() = registry
        @JvmStatic fun dispatch(receiver: Any, method: String) {
            registry.handles.toList().filter { it.member.name == method && it.member.declaringClass.isInstance(receiver) }
                .forEach { it.callback.dispatchAfter(receiver) }
        }
    }
}
