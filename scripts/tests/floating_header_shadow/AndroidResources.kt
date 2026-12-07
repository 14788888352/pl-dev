package android.content.res

class Configuration(var uiMode: Int = 0) {
    companion object {
        const val UI_MODE_NIGHT_MASK = 0x30
        const val UI_MODE_NIGHT_YES = 0x20
    }
}
class Resources {
    val displayMetrics = android.util.DisplayMetrics()
    val configuration = Configuration()
}
class ColorStateList(val defaultColor: Int)
