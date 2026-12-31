package t.mma.hooks.items.homesidepanel

/** Bounds shared by the native header and its focused regression. */
internal object HomeAvatarHeaderGeometry {
    private fun halo(mode: String?, stroke: Float): Float = when (mode) {
        AvatarEffectOptions.MODE_FLOW -> (stroke + 3f) / 2f
        AvatarEffectOptions.MODE_BREATHING -> (stroke + 6f) / 2f
        AvatarEffectOptions.MODE_TWIN_ORBIT -> maxOf(stroke + 2.2f, (stroke + 1.8f) / 2f)
        // 2.4dp radial jitter + 3.8dp branch + 1dp tangent + 0.325dp branch stroke.
        AvatarEffectOptions.MODE_LIGHTNING -> 7.525f
        else -> 0f
    }

    /** The original avatar starts at 16dp, is 32dp wide, and has a 2dp orbit gap. */
    fun minimumWidth(density: Float, mode: String?, sizeScale: Float, strokeWidth: Float): Int {
        val scale = AvatarEffectOptions.normalizeSize(sizeScale)
        val stroke = AvatarEffectOptions.normalizeStroke(strokeWidth)
        val halo = halo(mode, stroke)
        if (halo == 0f) return kotlin.math.ceil(52.0 * density).toInt()
        // Cover independent Compose/View pixel rounding without reducing the native button gutter.
        return kotlin.math.ceil(maxOf(52f, 32f + 18f * scale + halo + 2f) * density.toDouble()).toInt()
    }

    /** Fit only the home overlay; preserve the stored size and the full drawer effect. */
    fun fitSize(density: Float, mode: String?, requestedSize: Float, strokeWidth: Float,
                leftPx: Int, rightPx: Int, heightPx: Int): Float {
        val requested = AvatarEffectOptions.normalizeSize(requestedSize)
        val halo = halo(mode, AvatarEffectOptions.normalizeStroke(strokeWidth))
        if (halo == 0f) return requested
        if (!density.isFinite() || density <= 0f) return 0f
        val center = leftPx + 32f * density
        val radius = minOf(center, rightPx - center, heightPx / 2f) / density - 2f
        val fitted = minOf(requested, (radius - halo) / 18f)
        return if (fitted >= AvatarEffectOptions.MIN_SIZE) fitted else 0f
    }

    fun start(requested: Int, available: Int, minimumWidth: Int): Int =
        requested.coerceAtLeast(0).coerceAtMost((available - minimumWidth).coerceAtLeast(0))

    fun width(start: Int, available: Int, maximumWidth: Int): Int =
        (available - start).coerceIn(0, maximumWidth.coerceAtLeast(0))
}
