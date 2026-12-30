package t.mma.hooks.items.quickread
object QuickMarkReadRuntime {
    fun install(context: t.mma.hooks.core.FeatureContext) { t.mma.hooks.items.homesidepanel.Probe.hit("quick") }
}
