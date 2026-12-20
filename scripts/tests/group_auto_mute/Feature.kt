package t.mma.hooks.core

import android.content.Context
import t.mma.dexkit.Manager

class FeatureContext(private val context: Context) {
    val manager = Manager()
    fun hostClassLoader(): ClassLoader = javaClass.classLoader
    fun hostContext(): Context = context
    fun dexKitManager(): Manager = manager
}

object DexInstallScheduler {
    var active = 0
    fun installation(id: String, label: String): Ticket {
        check(id == "group_auto_mute" && label == "加入群聊自动免打扰")
        active++
        return Ticket()
    }
    class Ticket {
        fun schedule(install: () -> Boolean) { check(install()) }
        fun close() { active-- }
    }
}

open class BaseFeature {
    val resources = arrayListOf<() -> Unit>()
    val errors = arrayListOf<Pair<String, Throwable?>>()
    open fun featureId(): String = ""
    open fun name(): String = ""
    open fun isEnabled(context: FeatureContext): Boolean = true
    open fun onFeatureInit(context: FeatureContext) {}
    open fun onFeatureInstall(context: FeatureContext) {}
    fun registerSettingsProvider(provider: Any, enabledCheck: () -> Boolean = { false }) {}
    fun logError(message: String, error: Throwable?) { errors.add(message to error) }
    fun trackResource(release: () -> Unit) { resources.add(release) }
}
