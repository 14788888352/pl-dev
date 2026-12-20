package t.mma.hooks.items.monetengine

import android.content.Context
import t.mma.hooks.items.monetengine.engine.MonetThemeRenderer

internal object MonetPaletteResolver {
    data class Options(val bubbleStyle: t.mma.hooks.items.monetengine.engine.MonetBubbleStyle, val multiSceneCorners: Boolean)
    data class ThemeState(val source: String, val seed: Int, val paletteStyle: MonetPalette, val colorSpec: MonetSpec, val options: Options) {
        val key: String get() = "theme-${seed}-${paletteStyle.name}-${colorSpec.name}-${options.multiSceneCorners}"
        val system: Boolean get() = false
    }
    fun currentState(context: Context, options: MonetOptions): ThemeState = ThemeState("seed", options.seedColor, options.palette, options.effectiveColorSpec, Options(options.bubbleStyle, options.multiSceneCorners))
    fun colorSource(state: ThemeState): (String) -> Int? = { name ->
        when {
            name.contains("surface") -> 0xFFEFEFEF.toInt()
            name.contains("primary") -> if (name.contains("dark")) (state.seed xor 0x22000000) else state.seed
            name.contains("accent") -> 0xFF07C160.toInt()
            else -> 0xFFCCCCCC.toInt()
        }
    }
    fun surfaces(color: (String) -> Int?, palette: MonetThemeRenderer.Palette): Pair<SurfaceColors, SurfaceColors> {
        fun one(dark: Boolean) = SurfaceColors(color(if (dark) "surface_dark" else "surface_light")!!, color("surface")!!, color("surface")!!, color("surface")!!, color("primary")!!, color("primary")!!, 0xFFFFFFFF.toInt())
        return one(false) to one(true)
    }
}
