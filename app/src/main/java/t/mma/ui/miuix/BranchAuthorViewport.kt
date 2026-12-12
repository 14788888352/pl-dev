package t.mma.ui.miuix

/**
 * Pure px viewport shared by Canvas drawing and hit testing.
 * screen = content * scale + offset; the unscaled content fills [resize]'s bounds.
 * A gesture changes only this parent transform, never the seeded member layout.
 */
internal class BranchAuthorViewport {
    var scale: Float = 1f
        private set
    var offsetX: Float = 0f
        private set
    var offsetY: Float = 0f
        private set

    private var width: Float = 0f
    private var height: Float = 0f

    /** Keep zoom across size changes, re-clamping translation to the new viewport. */
    fun resize(width: Float, height: Float) {
        this.width = if (width.isFinite() && width > 0f) width else 0f
        this.height = if (height.isFinite() && height > 0f) height else 0f
        clamp(offsetX.toDouble(), offsetY.toDouble())
    }

    /**
     * Keep the content point under the pinch focus fixed unless a boundary intervenes.
     * Use the actually clamped scale ratio, so hitting 1x/4x never causes a focus jump.
     * Invalid gesture samples leave the whole transform untouched.
     */
    fun zoom(factor: Float, focusX: Float, focusY: Float) {
        if (!factor.isFinite() || factor <= 0f || !focusX.isFinite() || !focusY.isFinite()) return
        val nextScale = (scale.toDouble() * factor.toDouble()).coerceIn(1.0, 4.0).toFloat()
        val ratio = nextScale.toDouble() / scale.toDouble()
        val x = focusX.toDouble() - (focusX.toDouble() - offsetX.toDouble()) * ratio
        val y = focusY.toDouble() - (focusY.toDouble() - offsetY.toDouble()) * ratio
        scale = nextScale
        clamp(x, y)
    }

    /** Drag in screen pixels, bounded so no blank region is exposed past an edge. */
    fun pan(dx: Float, dy: Float) {
        if (!dx.isFinite() || !dy.isFinite()) return
        clamp(offsetX.toDouble() + dx.toDouble(), offsetY.toDouble() + dy.toDouble())
    }

    fun reset() {
        scale = 1f
        offsetX = 0f
        offsetY = 0f
    }

    fun contentX(screenX: Float): Float = inverse(screenX, offsetX)

    fun contentY(screenY: Float): Float = inverse(screenY, offsetY)

    /** Exact circular hit in content coordinates, including the visible circular edge. */
    fun hit(slot: BranchAuthorLayout.AvatarSlot, screenX: Float, screenY: Float): Boolean {
        if (!screenX.isFinite() || !screenY.isFinite() || !slot.x.isFinite() || !slot.y.isFinite() ||
            !slot.radius.isFinite() || slot.radius <= 0f) return false
        val x = (screenX.toDouble() - offsetX.toDouble()) / scale.toDouble() - slot.x.toDouble()
        val y = (screenY.toDouble() - offsetY.toDouble()) / scale.toDouble() - slot.y.toDouble()
        return x * x + y * y <= slot.radius.toDouble() * slot.radius.toDouble()
    }

    private fun inverse(screen: Float, offset: Float): Float {
        if (!screen.isFinite()) return 0f
        return finiteFloat((screen.toDouble() - offset.toDouble()) / scale.toDouble())
    }

    private fun clamp(x: Double, y: Double) {
        val extraScale = scale.toDouble() - 1.0
        offsetX = finiteFloat(x.coerceIn(-width.toDouble() * extraScale, 0.0))
        offsetY = finiteFloat(y.coerceIn(-height.toDouble() * extraScale, 0.0))
    }

    // Double arithmetic prevents Float intermediate overflow, including extreme fixture sizes.
    private fun finiteFloat(value: Double): Float =
        value.coerceIn(-Float.MAX_VALUE.toDouble(), Float.MAX_VALUE.toDouble()).toFloat()
}
