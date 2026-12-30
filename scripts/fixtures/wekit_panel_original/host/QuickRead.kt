package t.mma.hooks.items.quickread

object QuickMarkReadRuntime {
    fun install(context: t.mma.hooks.core.FeatureContext) = Unit
    fun requestPreparation() = Unit
    @JvmStatic fun markAllRead(context: android.content.Context, includeMuted: Boolean) = Unit
}
