package t.mma.hooks.core

abstract class BaseFeature {
    abstract fun featureId(): String
    open fun name(): String = featureId()
    open fun isEnabled(context: FeatureContext): Boolean = true
    protected open fun onFeatureInit(context: FeatureContext) = Unit
    protected abstract fun onFeatureInstall(context: FeatureContext)
    protected fun registerSettingsProvider(provider: t.mma.ui.FeatureSettingsProvider) = Unit
    protected fun trackResource(release: () -> Unit) = Unit
    protected fun logError(message: String, error: Throwable?) = Unit
}

class FeatureContext {
    fun hostContext(): android.content.Context = TODO("host context")
    fun moduleContext(): android.content.Context = TODO("module context")
    fun hostClassLoader(): ClassLoader = TODO("host classloader")
    fun loadPackageParam(): de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam = TODO("host package")
    fun dexFinder(): t.mma.dexkit.DexFinder = TODO("host dex finder")
}
