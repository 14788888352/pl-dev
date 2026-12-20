package t.mma.hooks.core

import android.content.Context
import t.mma.ui.FeatureSettingsProvider
import t.mma.utils.HLog

class FeatureContext(private val context: Context, private val loader: ClassLoader) {
    fun hostContext() = context
    fun hostClassLoader() = loader
    fun dexKitManager() = BridgeManager
}

abstract class BaseFeature {
    private val resources = FeatureResourceScope { throw it }
    abstract fun featureId(): String
    abstract fun name(): String
    open fun isEnabled(context: FeatureContext) = true
    protected open fun onFeatureInit(context: FeatureContext) {}
    protected abstract fun onFeatureInstall(context: FeatureContext)
    protected fun registerSettingsProvider(provider: FeatureSettingsProvider) {}
    protected fun trackResource(release: () -> Unit) = resources.register(release)
    protected fun logError(message: String, error: Throwable?) = HLog.e(message, error)
    fun install(context: FeatureContext) { onFeatureInit(context); onFeatureInstall(context) }
    fun destroy() = resources.close()
}

object DexInstallScheduler {
    enum class Stage { EARLY, BRIDGE }
    var pending: (() -> Boolean)? = null
    fun installation(key: String, label: String, stage: Stage): Ticket {
        check(key == "dpi_override" && stage == Stage.EARLY)
        return Ticket()
    }
    class Ticket {
        fun schedule(block: () -> Boolean) { check(pending == null); pending = block }
        fun close() { pending = null }
    }
    fun runAttempt(): Boolean = checkNotNull(pending).invoke().also { if (it) pending = null }
}
