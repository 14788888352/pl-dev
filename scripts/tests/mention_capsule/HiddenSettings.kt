package t.mma.hooks.items.hiddenat
object HiddenAtSettings {
    const val ENABLE = "enable"
    fun preferences(context: android.content.Context) = t.mma.preferences.HchatStorage.prefs
    fun textEnabled(prefs: t.mma.preferences.Preferences) = false
}
