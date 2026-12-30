package t.mma.hooks.core
import android.content.Context
import t.mma.hooks.items.homesidepanel.Probe
import t.mma.ui.FeatureSettingsProvider

class FeatureContext(private val context: Context) {
    fun hostContext() = context
    fun hostClassLoader() = javaClass.classLoader
    fun loadPackageParam() = LoadPackage()
}
class LoadPackage { val processName = "com.tencent.mm" }

/** Framework registration is an explicit boundary; the Feature body is compiled unchanged. */
open class BaseFeature {
    private val releases = mutableListOf<() -> Unit>()
    private var started = false
    var registered: FeatureSettingsProvider? = null
    open fun featureId() = ""
    open fun name() = ""
    open fun isEnabled(context: FeatureContext) = true
    protected open fun onFeatureInit(context: FeatureContext) {}
    protected open fun onFeatureInstall(context: FeatureContext) {}
    protected fun registerSettingsProvider(provider: FeatureSettingsProvider) { registered = provider }
    protected fun trackResource(release: () -> Unit) { releases.add(release) }
    protected fun logError(message: String, error: Throwable) { Probe.errors.add(error); Probe.messages.add(message) }
    fun installForTest(context: FeatureContext) {
        if (started) return
        started = true
        onFeatureInit(context); onFeatureInstall(context)
    }
    fun destroyForTest() {
        if (!started) return
        started = false
        releases.asReversed().toList().also { releases.clear() }.forEach { it() }
    }
}
