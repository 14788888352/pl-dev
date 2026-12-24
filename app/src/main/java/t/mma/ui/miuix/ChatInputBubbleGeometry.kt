package t.mma.ui.miuix

/** Coordinates are relative to the same overlay, never to a guessed screen/keyboard height. */
internal object ChatInputBubbleGeometry {
    data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = (right.toLong() - left).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        val height: Int get() = (bottom.toLong() - top).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        val valid: Boolean get() = right > left && bottom > top
    }

    data class Placement(
        val left: Int, val top: Int, val width: Int, val height: Int,
        val above: Boolean, val tipX: Float, val pivotX: Float, val pivotY: Float
    )

    fun place(
        available: Bounds, anchor: Bounds, desiredWidth: Int, desiredHeight: Int,
        margin: Int, gap: Int, tail: Int, corner: Int
    ): Placement? {
        if (!available.valid || !anchor.valid || desiredWidth <= 0 || desiredHeight <= 0) return null
        if (anchor.right <= available.left || anchor.left >= available.right ||
            anchor.bottom <= available.top || anchor.top >= available.bottom) return null
        val inset = margin.coerceAtLeast(0).coerceAtMost((minOf(available.width, available.height) - 1) / 2)
        val safe = Bounds(available.left + inset, available.top + inset,
            available.right - inset, available.bottom - inset)
        val separation = gap.coerceAtLeast(0).toLong()
        val aboveSpace = (minOf(anchor.top.toLong() - separation, safe.bottom.toLong()) - safe.top)
            .coerceIn(0L, safe.height.toLong()).toInt()
        val belowSpace = (safe.bottom.toLong() - maxOf(anchor.bottom.toLong() + separation, safe.top.toLong()))
            .coerceIn(0L, safe.height.toLong()).toInt()
        val above = aboveSpace >= desiredHeight || aboveSpace >= belowSpace
        val height = minOf(desiredHeight, if (above) aboveSpace else belowSpace)
        val width = minOf(desiredWidth, safe.width)
        if (height.toLong() <= tail.coerceAtLeast(0).toLong() + 1 || width <= 2) return null
        val left = (anchor.right.toLong() - width).coerceIn(safe.left.toLong(), (safe.right - width).toLong()).toInt()
        val top = if (above) minOf(anchor.top.toLong() - separation, safe.bottom.toLong()) - height
            else maxOf(anchor.bottom.toLong() + separation, safe.top.toLong())
        val centerX = (anchor.left.toDouble() + anchor.right) / 2
        val centerY = (anchor.top.toDouble() + anchor.bottom) / 2
        val pivotX = (centerX - left).toFloat()
        // The tail may lean out from a rounded corner: keep its tip on the button,
        // not on the tail's inset base (which is drawn inside the rounded surface).
        val guard = minOf(tail.coerceAtLeast(0), corner.coerceAtLeast(0), width / 2).toFloat()
        return Placement(left, top.toInt(), width, height, above,
            pivotX.coerceIn(guard, width - guard), pivotX, (centerY - top).toFloat())
    }
}
