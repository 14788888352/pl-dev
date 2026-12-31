package t.mma.hooks.core

import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Member

class FeatureContext(private val app: android.content.Context) {
    fun hostContext() = app
    fun hostClassLoader() = javaClass.classLoader
}
open class BaseFeature {
    private val resources = mutableListOf<() -> Unit>()
    open fun featureId() = ""
    open fun name() = ""
    open fun onFeatureInit(context: FeatureContext) {}
    open fun onFeatureInstall(context: FeatureContext) {}
    fun trackResource(close: () -> Unit) { resources += close }
    fun registerSettingsProvider(provider: Any) {}
    fun close() { resources.asReversed().forEach { it() }; resources.clear() }
}
object DexInstallScheduler {
    enum class Stage { BRIDGE }
    class Installation { var closed = false; var pending: (() -> Boolean)? = null; fun schedule(job: () -> Boolean) { pending = job }; fun close() { closed = true; pending = null } }
    fun installation(id: String, name: String, stage: Stage, priority: Int) = Installation()
}
class HookRegistry {
    val handles = mutableListOf<XC_MethodHook.Unhook>()
    var installations = 0
    fun hook(member: Member, callback: XC_MethodHook) = XC_MethodHook.Unhook(member, callback).also { handles += it; installations++ }
    fun unhook(handle: XC_MethodHook.Unhook) { handles -= handle }
    companion object {
        private val registry = HookRegistry()
        @JvmStatic fun get() = registry
        @JvmStatic fun dispatch(receiver: Any, name: String, before: Boolean = false) {
            registry.handles.toList().filter { it.member.name == name && it.member.declaringClass.isInstance(receiver) }
                .forEach { it.callback.dispatch(receiver, before) }
        }
    }
}
