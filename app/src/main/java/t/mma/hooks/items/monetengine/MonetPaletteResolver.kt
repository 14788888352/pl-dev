/*
 * Adapted from Ujhhgtg/WeKit commit e09e52aabbfbf8370c1b149371821c76258c6c5d.
 * Licensed under GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
 */
package t.mma.hooks.items.monetengine

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Resources
import android.os.Build
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.materialkolor.ktx.DynamicScheme
import t.mma.hooks.items.monetengine.engine.MonetBubbleStyle
import t.mma.hooks.items.monetengine.engine.MonetResourceResolver
import t.mma.hooks.items.monetengine.engine.MonetThemeRenderer

/** 工作线程只消费不可变的快照，调色、绘制及文件名始终对应同一次选择。 */
internal object MonetPaletteResolver {
    private const val RENDER_VERSION = 9
    private const val SOURCE_SYSTEM = "system"
    private const val SOURCE_SEED = "seed"
    private val TONAL_NAME = Regex("system_(accent[123]|neutral[12])_(\\d+)")
    private val SHADE_TONES = mapOf(
        0 to 100, 10 to 99, 50 to 95, 100 to 90, 200 to 80, 300 to 70, 400 to 60,
        500 to 50, 600 to 40, 700 to 30, 800 to 20, 900 to 10, 1000 to 0,
    )

    data class Options(val bubbleStyle: MonetBubbleStyle, val multiSceneCorners: Boolean)

    data class ThemeState(
        val source: String,
        val seed: Int,
        val paletteStyle: MonetPalette,
        val colorSpec: MonetSpec,
        val options: Options,
    ) {
        val key = MonetResourceResolver.sha256("$RENDER_VERSION:$this").take(16)
        val system: Boolean get() = source == SOURCE_SYSTEM
    }

    fun currentState(context: Context, options: MonetOptions): ThemeState {
        val system = options.dynamicWallpaper && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        return ThemeState(
            if (system) SOURCE_SYSTEM else SOURCE_SEED,
            if (system) 0 else MonetEngineSettings.customSeed(context, false, options),
            options.palette, options.effectiveColorSpec, Options(options.bubbleStyle, options.multiSceneCorners),
        )
    }

    /** Android 14 起写入框架资源引用，而非当前壁纸色值，允许系统随后自行更新。 */
    @SuppressLint("DiscouragedApi")
    fun colorSource(state: ThemeState): (String) -> Int? {
        if (state.system) return { name ->
            Resources.getSystem().getIdentifier(name, "color", "android").takeIf { it != 0 }
        }
        val light = MonetEngineSettings.materialScheme(state.seed, false, state.paletteStyle, state.colorSpec)
        val dark = MonetEngineSettings.materialScheme(state.seed, true, state.paletteStyle, state.colorSpec)
        val palettes = DynamicScheme(
            seedColor = Color(state.seed), isDark = false, style = state.paletteStyle.style,
            specVersion = state.colorSpec.version,
        )
        return { name ->
            val tonal = TONAL_NAME.matchEntire(name)
            if (tonal != null) {
                val palette = when (tonal.groupValues[1]) {
                    "accent1" -> palettes.primaryPalette
                    "accent2" -> palettes.secondaryPalette
                    "accent3" -> palettes.tertiaryPalette
                    "neutral1" -> palettes.neutralPalette
                    else -> palettes.neutralVariantPalette
                }
                SHADE_TONES[tonal.groupValues[2].toInt()]?.let(palette::tone)
            } else {
                val scheme = if (name.endsWith("_dark")) dark else light
                when (name.removePrefix("system_").removeSuffix("_light").removeSuffix("_dark")) {
                    "surface" -> scheme.surface
                    "surface_container" -> scheme.surfaceContainer
                    "surface_container_high" -> scheme.surfaceContainerHigh
                    "primary" -> scheme.primary
                    "primary_container" -> scheme.primaryContainer
                    "on_primary_container" -> scheme.onPrimaryContainer
                    else -> null
                }?.toArgb()
            }
        }
    }

    fun surfaces(color: (String) -> Int?, palette: MonetThemeRenderer.Palette): Pair<SurfaceColors, SurfaceColors> {
        fun argb(value: Int) = if (value ushr 24 == 0x01) Resources.getSystem().getColor(value, null) else value
        fun colors(dark: Boolean): SurfaceColors {
            val mode = if (dark) "dark" else "light"
            val high = argb(if (dark) palette.surfaceContainerHighDark else palette.surfaceContainerHighLight)
            val container = argb(if (dark) palette.primaryContainerDark else palette.primaryContainerLight)
            val foreground = color("system_on_primary_container_$mode")?.let(::argb) ?: run {
                val luma = (0.2126f * (container shr 16 and 255) + 0.7152f * (container shr 8 and 255) +
                    0.0722f * (container and 255)) / 255f
                if (luma > 0.5f) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            }
            return SurfaceColors(
                page = argb(if (dark) palette.surfaceDark else palette.surfaceContainerLight),
                surface = argb(if (dark) palette.surfaceContainerDark else palette.surfaceLight),
                surfaceHigh = high, divider = high,
                primary = argb(if (dark) palette.primaryDark else palette.primaryLight),
                primaryContainer = container, onPrimaryContainer = foreground,
            )
        }
        return colors(false) to colors(true)
    }
}
