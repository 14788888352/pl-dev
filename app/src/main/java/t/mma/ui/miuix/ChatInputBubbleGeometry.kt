package t.mma.ui.miuix

/** Coordinates are relative to the same overlay, never to a guessed screen/keyboard height. */
internal object ChatInputBubbleGeometry {
    data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = (right.toLong() - left).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        val height: Int get() = (bottom.toLong() - top).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        val valid: Boolean get() = right > left && bottom > top
    }

    /** The visible tip follows the button axis; the animation pivot stays at its actual center. */
    data class Placement(
        val left: Int, val top: Int, val width: Int, val height: Int,
        val above: Boolean, val tipX: Float, val tipY: Float, val tailHeight: Int,
        val pivotX: Float, val pivotY: Float
    )

    fun place(
        available: Bounds, anchor: Bounds, desiredWidth: Int, desiredHeight: Int,
        margin: Int, gap: Int, tail: Int
    ): Placement? {
        if (!available.valid || !anchor.valid || desiredWidth <= 0 || desiredHeight <= 0) return null
        if (anchor.right <= available.left || anchor.left >= available.right ||
            anchor.bottom <= available.top || anchor.top >= available.bottom) return null
        val inset = margin.coerceAtLeast(0).coerceAtMost((minOf(available.width, available.height) - 1) / 2)
        val safe = Bounds(available.left + inset, available.top + inset,
            available.right - inset, available.bottom - inset)
        val centerX = (anchor.left.toDouble() + anchor.right) / 2
        val centerY = (anchor.top.toDouble() + anchor.bottom) / 2
        // Never move the attachment axis to a clipped substitute for the actual button center.
        if (centerX <= safe.left + 1 || centerX >= safe.right - 1 ||
            centerY <= safe.top || centerY >= safe.bottom) return null
        val separation = gap.coerceAtLeast(0).toLong()
        // A short visual tail points at the button; its length must not grow with button height.
        // The animation origin remains the actual button center, independently of the visible tip.
        val tailHeight = minOf(tail.coerceAtLeast(1).toLong(),
            (anchor.height.toLong() / 2 + separation).coerceAtLeast(1))
        val aboveSurfaceEnd = anchor.top.toLong() - separation
        val belowSurfaceStart = anchor.bottom.toLong() + separation
        val aboveSpace = (aboveSurfaceEnd - safe.top).coerceIn(0L, safe.height.toLong()).toInt()
        val belowSpace = (safe.bottom - belowSurfaceStart).coerceIn(0L, safe.height.toLong()).toInt()
        val above = aboveSpace >= desiredHeight || aboveSpace >= belowSpace
        val surfaceHeight = minOf(desiredHeight, if (above) aboveSpace else belowSpace)
        if (surfaceHeight <= 1 || tailHeight > safe.height) return null
        val totalHeight = surfaceHeight.toLong() + tailHeight
        if (totalHeight > safe.height) return null
        val height = totalHeight.toInt()
        val width = minOf(desiredWidth, safe.width)
        if (width <= 2) return null
        val left = (anchor.right.toLong() - width).coerceIn(safe.left.toLong(), (safe.right - width).toLong()).toInt()
        val top = if (above) aboveSurfaceEnd - surfaceHeight else belowSurfaceStart - tailHeight
        if (top < safe.top || top + height > safe.bottom) return null
        val pivotX = (centerX - left).toFloat()
        val pivotY = (centerY - top).toFloat()
        if (pivotX <= .5f || pivotX >= width - .5f) return null
        return Placement(left, top.toInt(), width, height, above,
            pivotX, if (above) height.toFloat() else 0f, tailHeight.toInt(), pivotX, pivotY)
    }
}
