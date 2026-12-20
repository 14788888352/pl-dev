/*
 * Adapted from Ujhhgtg/WeKit commit e09e52aabbfbf8370c1b149371821c76258c6c5d.
 * Licensed under GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
 */
package t.mma.hooks.items.monetengine

import androidx.compose.runtime.mutableStateOf

internal data class SurfaceColors(
    val page: Int,
    val surface: Int,
    val surfaceHigh: Int,
    val divider: Int,
    val primary: Int,
    val primaryContainer: Int,
    val onPrimaryContainer: Int,
)

/** 仅发布已经换表成功的日夜颜色；关闭或尚未分析时由各页面使用自身配色。 */
internal object MonetSurfaces {
    private val applied = mutableStateOf<Pair<SurfaceColors, SurfaceColors>?>(null)
    fun current(dark: Boolean): SurfaceColors? = applied.value?.let { if (dark) it.second else it.first }
    fun publish(colors: Pair<SurfaceColors, SurfaceColors>?) { applied.value = colors }
}
