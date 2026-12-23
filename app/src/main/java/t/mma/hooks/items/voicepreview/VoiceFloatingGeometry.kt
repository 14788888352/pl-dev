package t.mma.hooks.items.voicepreview

/** Normalized usable travel (not screen pixels), so rotation and differently sized Activities stay on screen. */
internal object VoiceFloatingGeometry {
    data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int)
    data class Position(val x: Int, val y: Int)
    fun position(bounds: Bounds, width: Int, height: Int, x: Float, y: Float): Position {
        val travelX = (bounds.right - bounds.left - width.coerceAtLeast(0)).coerceAtLeast(0)
        val travelY = (bounds.bottom - bounds.top - height.coerceAtLeast(0)).coerceAtLeast(0)
        val fractionX = if (x.isFinite()) x.coerceIn(0f, 1f) else 1f
        val fractionY = if (y.isFinite()) y.coerceIn(0f, 1f) else .5f
        return Position(bounds.left + (travelX * fractionX).toInt(), bounds.top + (travelY * fractionY).toInt())
    }
    fun fractions(bounds: Bounds, width: Int, height: Int, x: Float, y: Float): Pair<Float, Float> {
        val travelX = (bounds.right - bounds.left - width.coerceAtLeast(0)).coerceAtLeast(0)
        val travelY = (bounds.bottom - bounds.top - height.coerceAtLeast(0)).coerceAtLeast(0)
        return (if (travelX > 0 && x.isFinite()) ((x - bounds.left) / travelX).coerceIn(0f, 1f) else 1f) to
            (if (travelY > 0 && y.isFinite()) ((y - bounds.top) / travelY).coerceIn(0f, 1f) else .5f)
    }
}
