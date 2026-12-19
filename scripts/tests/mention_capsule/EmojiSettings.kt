package t.mma.hooks.items.emojiat
object EmojiAtSettings {
    const val ENABLE = "enable"
    fun preferences(context: android.content.Context) = t.mma.preferences.HchatStorage.prefs
}
