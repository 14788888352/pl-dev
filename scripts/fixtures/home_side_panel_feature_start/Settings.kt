package t.mma.hooks.items.homesidepanel
object HomeSidePanelSettings {
    const val KEY_ENABLE = "enable"
    const val DEFAULT_ENABLE = false
    fun preferences(context: android.content.Context) = Probe.prefs
}
