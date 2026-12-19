package t.mma.hooks.core

import android.content.Context
import t.mma.preferences.TestPreferences
import t.mma.ui.FeatureSettingsProvider

class FeatureContext(private val context: Context) { fun hostContext(): Context = context }

abstract class BaseFeature {
    abstract fun featureId(): String
    abstract fun name(): String
    open fun isEnabled(context: FeatureContext) = true
    protected open fun onFeatureInit(context: FeatureContext) {}
    protected abstract fun onFeatureInstall(context: FeatureContext)
    protected fun registerSettingsProvider(provider: FeatureSettingsProvider) {}
    protected fun trackResource(release: () -> Unit) {}
    protected fun logError(message: String, error: Throwable?) {}
}

class FeatureResourceScope { fun register(release: () -> Unit) {} }
class PreferenceRuntimeOwner(
    prefs: TestPreferences,
    keys: Set<String>,
    enabled: () -> Boolean,
    create: (FeatureResourceScope) -> Unit,
    onError: (Throwable) -> Unit,
    restartOnChange: Boolean = false
) {
    fun start() {}
    fun close() {}
}
