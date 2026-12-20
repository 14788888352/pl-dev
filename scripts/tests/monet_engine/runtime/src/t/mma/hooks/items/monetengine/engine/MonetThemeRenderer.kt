package t.mma.hooks.items.monetengine.engine

object MonetThemeRenderer {
    data class Palette(
        val surfaceLight: Int = 0xFFFFFFFF.toInt(), val surfaceDark: Int = 0xFF202020.toInt(),
        val surfaceContainerLight: Int = 0xFFF0F0F0.toInt(), val surfaceContainerDark: Int = 0xFF303030.toInt(),
        val surfaceContainerHighLight: Int = 0xFFE0E0E0.toInt(), val surfaceContainerHighDark: Int = 0xFF404040.toInt(),
        val primaryLight: Int = 0xFF07C160.toInt(), val primaryDark: Int = 0xFF8FD8B3.toInt(),
        val primaryContainerLight: Int = 0xFFC4F3D6.toInt(), val primaryContainerDark: Int = 0xFF005D31.toInt(),
        val accent1_300: Int = 0xFF4FCE8D.toInt(), val accent1_400: Int = 0xFF27C978.toInt(),
        val accent1_500: Int = 0xFF07C160.toInt(), val accent1_700: Int = 0xFF007A3D.toInt(),
        val accent2_100: Int = 0xFFE5F7ED.toInt(), val neutral2_700: Int = 0xFF4A4A4A.toInt(),
    )
    fun palette(color: (String) -> Int?): Palette = Palette()
}
