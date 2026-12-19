package t.mma.hooks.core

import android.content.Context

class FeatureContext(private val context: Context) {
    fun hostContext(): Context = context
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
    fun <T> subscribe(type: Class<T>, action: (T) -> Unit) {}
}
