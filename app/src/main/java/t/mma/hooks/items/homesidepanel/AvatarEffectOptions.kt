package t.mma.hooks.items.homesidepanel

/** Stable stored IDs and numeric bounds shared by the View and local Canvas renderers. */
internal object AvatarEffectOptions {
    const val MODE_FLOW = "flow"
    const val MODE_LIGHTNING = "lightning"
    const val MODE_BREATHING = "breathing"
    const val MODE_TWIN_ORBIT = "twin_orbit"

    const val DEFAULT_SIZE = 1f
    const val MIN_SIZE = 0.5f
    const val MAX_SIZE = 1.8f
    const val DEFAULT_PERIOD = 2400
    const val MIN_PERIOD = 300
    const val MAX_PERIOD = 5000
    const val DEFAULT_STROKE = 1.4f
    const val MIN_STROKE = 0.5f
    const val MAX_STROKE = 4f

    fun normalizeMode(value: String?, electric: Boolean = false): String = when (value) {
        MODE_FLOW, MODE_LIGHTNING, MODE_BREATHING, MODE_TWIN_ORBIT -> value
        else -> if (electric) MODE_LIGHTNING else MODE_FLOW
    }

    fun normalizeSize(value: Float): Float =
        if (value.isFinite()) value.coerceIn(MIN_SIZE, MAX_SIZE) else DEFAULT_SIZE

    fun normalizePeriod(value: Int): Int = value.coerceIn(MIN_PERIOD, MAX_PERIOD)

    fun normalizeStroke(value: Float): Float =
        if (value.isFinite()) value.coerceIn(MIN_STROKE, MAX_STROKE) else DEFAULT_STROKE
}
