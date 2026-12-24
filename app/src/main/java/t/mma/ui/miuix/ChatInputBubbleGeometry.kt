package t.mma.ui.miuix

import kotlin.math.ceil
import kotlin.math.floor

/** Coordinates are relative to the same overlay, never to a guessed screen/keyboard height. */
internal object ChatInputBubbleGeometry {
    data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = (right.toLong() - left).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        val height: Int get() = (bottom.toLong() - top).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        val valid: Boolean get() = right > left && bottom > top
    }

    data class Placement(
        val left: Int, val top: Int, val width: Int, val height: Int,
        val above: Boolean, val tipX: Float, val tipY: Float, val tailHeight: Int,
        val pivotX: Float, val pivotY: Float
    )

    data class TailBase(val halfWidth: Float, val leftCorner: Float, val rightCorner: Float)

    /** Keep the base symmetric on the button axis; only the adjacent corners yield to it. */
    fun tailBase(width: Float, height: Float, centerX: Float, halfWidth: Float, radius: Float): TailBase? {
        if (!width.isFinite() || !height.isFinite() || !centerX.isFinite() ||
            !halfWidth.isFinite() || !radius.isFinite() || width <= 0 || height <= 0 ||
            centerX <= 0 || centerX >= width || halfWidth <= 0) return null
        val half = minOf(halfWidth, centerX, width - centerX)
        val corner = minOf(radius.coerceAtLeast(0f), width / 2, height / 2)
        return TailBase(half, minOf(corner, (centerX - half).coerceAtLeast(0f)),
            minOf(corner, (width - centerX - half).coerceAtLeast(0f)))
    }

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
        val centerX = (anchor.left.toDouble() + anchor.right) / 2
        val centerY = (anchor.top.toDouble() + anchor.bottom) / 2
        // Exact attachment is preferable to a detached/clamped pointer for a clipped button.
        if (centerX <= safe.left + 1 || centerX >= safe.right - 1 ||
            centerY <= safe.top || centerY >= safe.bottom) return null
        val separation = gap.coerceAtLeast(0).toLong()
        val minimumTail = tail.coerceAtLeast(1).toLong()
        val aboveEnd = ceil(centerY).toLong()
        val belowStart = floor(centerY).toLong()
        val aboveTail = maxOf(minimumTail, aboveEnd - anchor.top + separation)
        val belowTail = maxOf(minimumTail, anchor.bottom.toLong() + separation - belowStart)
        // desiredHeight measures the rounded surface and content; the pointer has its own space.
        val aboveSpace = (aboveEnd - safe.top - aboveTail).coerceIn(0L, safe.height.toLong()).toInt()
        val belowSpace = (safe.bottom - belowStart - belowTail).coerceIn(0L, safe.height.toLong()).toInt()
        val above = aboveSpace >= desiredHeight || aboveSpace >= belowSpace
        val surfaceHeight = minOf(desiredHeight, if (above) aboveSpace else belowSpace)
        val tailHeight = if (above) aboveTail else belowTail
        if (surfaceHeight <= 1 || tailHeight > safe.height) return null
        val height = surfaceHeight + tailHeight.toInt()
        val width = minOf(desiredWidth, safe.width)
        if (width <= 2) return null
        val left = (anchor.right.toLong() - width).coerceIn(safe.left.toLong(), (safe.right - width).toLong()).toInt()
        val top = if (above) aboveEnd - height else belowStart
        val pivotX = (centerX - left).toFloat()
        val pivotY = (centerY - top).toFloat()
        if (tailBase(width.toFloat(), surfaceHeight.toFloat(), pivotX,
                tail.coerceAtLeast(1).toFloat(), corner.toFloat()) == null) return null
        return Placement(left, top.toInt(), width, height, above,
            pivotX, pivotY, tailHeight.toInt(), pivotX, pivotY)
    }
}
