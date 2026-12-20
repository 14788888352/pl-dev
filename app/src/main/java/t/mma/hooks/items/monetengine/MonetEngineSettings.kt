/*
 * Adapted from Ujhhgtg/WeKit commit e09e52aabbfbf8370c1b149371821c76258c6c5d.
 * Licensed under GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
 */
package t.mma.hooks.items.monetengine

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamicColorScheme
import com.materialkolor.dynamiccolor.ColorSpec
import t.mma.hooks.items.monetengine.engine.MonetBubbleStyle
import t.mma.preferences.HchatStorage
import t.mma.utils.HLog

internal enum class MonetThemeMode(val label: String) {
    SYSTEM("跟随系统"), LIGHT("浅色模式"), DARK("深色模式")
}

internal enum class MonetPalette(
    val label: String,
    val style: PaletteStyle,
    val supports2025: Boolean = false
) {
    TONAL_SPOT("色调点 (Tonal Spot)", PaletteStyle.TonalSpot, true),
    NEUTRAL("中性 (Neutral)", PaletteStyle.Neutral, true),
    VIBRANT("鲜艳 (Vibrant)", PaletteStyle.Vibrant, true),
    EXPRESSIVE("表现力 (Expressive)", PaletteStyle.Expressive, true),
    RAINBOW("彩虹 (Rainbow)", PaletteStyle.Rainbow),
    FRUIT_SALAD("水果沙拉 (Fruit Salad)", PaletteStyle.FruitSalad),
    MONOCHROME("单色 (Monochrome)", PaletteStyle.Monochrome),
    FIDELITY("保真 (Fidelity)", PaletteStyle.Fidelity),
    CONTENT("内容 (Content)", PaletteStyle.Content)
}

internal enum class MonetSpec(val label: String, val version: ColorSpec.SpecVersion) {
    SPEC_2021("Material 3 (2021)", ColorSpec.SpecVersion.SPEC_2021),
    SPEC_2025("Expressive (2025)", ColorSpec.SpecVersion.SPEC_2025)
}

internal data class MonetOptions(
    val mode: MonetThemeMode,
    val dynamicWallpaper: Boolean,
    val seedColor: Int,
    val palette: MonetPalette,
    val spec: MonetSpec,
    val bubbleStyle: MonetBubbleStyle,
    val multiSceneCorners: Boolean,
    val enabled: Boolean
) {
    val effectiveColorSpec: MonetSpec get() = if (palette.supports2025) spec else MonetSpec.SPEC_2021
}

/** 模块和微信共享主题，微信资源表自行适配日夜，不读取设置页的强制明暗模式。 */
object MonetEngineSettings {
    const val PREFS_NAME = "Hchat_monet_engine_config"
    const val KEY_ENABLED = "enabled"
    const val KEY_THEME_MODE = "settings_theme_mode"
    const val KEY_DYNAMIC_WALLPAPER = "settings_theme_dynamic_wallpaper"
    const val KEY_SEED_COLOR = "settings_theme_seed_color"
    const val KEY_PALETTE_STYLE = "settings_theme_palette_style"
    const val KEY_COLOR_SPEC = "settings_theme_color_spec"
    const val KEY_BUBBLE_STYLE = "monet_bubble_style"
    const val KEY_MULTI_SCENE_CORNERS = "monet_multi_scene_corners"
    const val DEFAULT_SEED_COLOR = 0xFF07C160.toInt()

    fun preferences(context: Context): SharedPreferences = HchatStorage.preferences(context, PREFS_NAME)

    fun isEnabled(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && read(preferences(context)).enabled

    internal fun read(prefs: SharedPreferences): MonetOptions {
        val values = prefs.all
        val palette = MonetPalette.entries.find { it.name == values[KEY_PALETTE_STYLE] } ?: MonetPalette.TONAL_SPOT
        val spec = MonetSpec.entries.find { it.name == values[KEY_COLOR_SPEC] } ?: MonetSpec.SPEC_2025
        return MonetOptions(
            mode = MonetThemeMode.entries.find { it.name == values[KEY_THEME_MODE] } ?: MonetThemeMode.SYSTEM,
            dynamicWallpaper = values[KEY_DYNAMIC_WALLPAPER] == true,
            seedColor = values[KEY_SEED_COLOR] as? Int ?: DEFAULT_SEED_COLOR,
            palette = palette,
            spec = spec,
            bubbleStyle = MonetBubbleStyle.entries.find { it.name == values[KEY_BUBBLE_STYLE] } ?: MonetBubbleStyle.MODERN,
            multiSceneCorners = values[KEY_MULTI_SCENE_CORNERS] as? Boolean ?: true,
            enabled = values[KEY_ENABLED] == true
        )
    }

    @Composable
    internal fun observe(context: Context): MonetOptions {
        val prefs = remember(context) { preferences(context) }
        var options by remember(prefs) { mutableStateOf(read(prefs)) }
        DisposableEffect(prefs) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> options = read(prefs) }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            options = read(prefs)
            onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }
        return options
    }

    @Composable
    fun isDark(context: Context, systemDark: Boolean): Boolean = when (observe(context).mode) {
        MonetThemeMode.SYSTEM -> systemDark
        MonetThemeMode.LIGHT -> false
        MonetThemeMode.DARK -> true
    }

    @Composable
    fun scheme(context: Context, dark: Boolean): ColorScheme? {
        val options = observe(context)
        return remember(context, dark, options, LocalConfiguration.current) {
            runCatching {
                materialScheme(customSeed(context, dark, options), dark, options.palette, options.effectiveColorSpec)
            }.onFailure { HLog.e("[Hchat:monet_engine] 生成调色板失败", it) }.getOrNull()
        }
    }

    internal fun customSeed(context: Context, dark: Boolean, options: MonetOptions): Int =
        if (options.dynamicWallpaper && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                val system = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
                system.primary.toArgb()
            }.getOrElse {
                HLog.e("[Hchat:monet_engine] 读取壁纸强调色失败，使用种子颜色", it)
                options.seedColor
            }
        } else options.seedColor

    internal fun materialScheme(seed: Int, dark: Boolean, palette: MonetPalette, spec: MonetSpec): ColorScheme =
        dynamicColorScheme(seedColor = Color(seed), isDark = dark, style = palette.style, specVersion = spec.version)
}
