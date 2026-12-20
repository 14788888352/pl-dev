package t.mma.hooks.items.monetengine

import android.content.Context
import android.content.SharedPreferences
import t.mma.hooks.items.monetengine.engine.MonetBubbleStyle
import t.mma.preferences.HchatStorage

internal data class MonetOptions(
    val mode: MonetThemeMode = MonetThemeMode.SYSTEM,
    val dynamicWallpaper: Boolean = false,
    val seedColor: Int = 0xFF07C160.toInt(),
    val palette: MonetPalette = MonetPalette.TONAL_SPOT,
    val spec: MonetSpec = MonetSpec.SPEC_2025,
    val bubbleStyle: MonetBubbleStyle = MonetBubbleStyle.MODERN,
    val multiSceneCorners: Boolean = true,
    val enabled: Boolean = false,
) { val effectiveColorSpec: MonetSpec get() = if (palette.supports2025) spec else MonetSpec.SPEC_2021 }

internal enum class MonetThemeMode { SYSTEM, LIGHT, DARK }
internal enum class MonetPalette(val supports2025: Boolean) { TONAL_SPOT(true), NEUTRAL(true) }
internal enum class MonetSpec { SPEC_2021, SPEC_2025 }

object MonetEngineSettings {
    const val PREFS_NAME = "Hchat_monet_engine_config"
    const val KEY_ENABLED = "enabled"
    const val KEY_SEED_COLOR = "settings_theme_seed_color"
    const val KEY_THEME_MODE = "settings_theme_mode"
    const val KEY_DYNAMIC_WALLPAPER = "settings_theme_dynamic_wallpaper"
    const val KEY_PALETTE_STYLE = "settings_theme_palette_style"
    const val KEY_COLOR_SPEC = "settings_theme_color_spec"
    const val KEY_BUBBLE_STYLE = "monet_bubble_style"
    const val KEY_MULTI_SCENE_CORNERS = "monet_multi_scene_corners"
    fun preferences(context: Context): SharedPreferences = HchatStorage.preferences(context, PREFS_NAME)
    fun isEnabled(context: Context): Boolean = read(preferences(context)).enabled
    internal fun read(prefs: SharedPreferences): MonetOptions {
        val values = prefs.all
        return MonetOptions(
            seedColor = values[KEY_SEED_COLOR] as? Int ?: 0xFF07C160.toInt(),
            enabled = values[KEY_ENABLED] == true,
            dynamicWallpaper = values[KEY_DYNAMIC_WALLPAPER] == true,
            palette = if (values[KEY_PALETTE_STYLE] == "NEUTRAL") MonetPalette.NEUTRAL else MonetPalette.TONAL_SPOT,
            spec = if (values[KEY_COLOR_SPEC] == "SPEC_2021") MonetSpec.SPEC_2021 else MonetSpec.SPEC_2025,
        )
    }
    internal fun customSeed(context: Context, dark: Boolean, options: MonetOptions): Int = options.seedColor
}
