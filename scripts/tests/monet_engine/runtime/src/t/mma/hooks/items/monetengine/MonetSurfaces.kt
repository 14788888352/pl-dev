package t.mma.hooks.items.monetengine

internal data class SurfaceColors(val page: Int, val surface: Int, val surfaceHigh: Int, val divider: Int, val primary: Int, val primaryContainer: Int, val onPrimaryContainer: Int)
internal object MonetSurfaces {
    @JvmField var publishCount: Int = 0
    @JvmField var currentValue: Pair<SurfaceColors, SurfaceColors>? = null
    fun publish(colors: Pair<SurfaceColors, SurfaceColors>?) { publishCount++; currentValue = colors }
}
