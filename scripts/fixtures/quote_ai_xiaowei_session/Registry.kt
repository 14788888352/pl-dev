package t.mma.hooks.core
import de.robv.android.xposed.Hooks
import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Member
class HookRegistry private constructor() {
    fun hook(method: Member, callback: XC_MethodHook) = Hooks.hook(method, callback)
    fun unhook(unhook: XC_MethodHook.Unhook?) { unhook?.unhook() }
    companion object { private val value = HookRegistry(); fun get() = value }
}
