package t.mma.hooks.items.foldedheader

import kotlin.math.abs

/** Window coordinates, not screenshot pixels or a cached status-bar height. */
internal object FoldedHeaderGeometry {
    data class Snapshot(
        val statusTop: Int?,
        val parentWindowY: Int,
        val parentPaddingTop: Int,
        val marginTop: Int,
        val barTop: Int
    )

    fun replacement(value: Snapshot): Int? {
        val inset = value.statusTop ?: return null
        if (inset <= 0 || value.marginTop != inset) return null
        // HomeUI may change LayoutParams before layout; stale bounds are not evidence.
        if (value.barTop.toLong() != value.parentPaddingTop.toLong() + value.marginTop) return null
        val naturalTop = value.parentWindowY.toLong() + value.parentPaddingTop
        // A parent already at the safe boundary supplies the SAME inset as the margin.
        // Larger business offsets, an unconsumed parent, and zero/missing Insets stay native.
        return if (abs(naturalTop - inset) <= 1L) 0 else null
    }
}

/** Compare-and-set ownership, invalidated at the verified native margin writers. */
internal class FoldedHeaderMarginOwner {
    private var original: Int? = null
    private var insetEpoch: Int? = null

    fun nativeWrite() {
        original = null
        insetEpoch = null
    }

    fun update(value: FoldedHeaderGeometry.Snapshot): Int? {
        val inset = value.statusTop ?: return null // Suspend while Insets are unavailable.
        val saved = original
        if (saved != null) {
            if (inset != insetEpoch || value.marginTop != 0) {
                nativeWrite() // Rotation or a native replacement wins over our old snapshot.
            } else {
                if (value.barTop == value.parentPaddingTop &&
                    value.parentWindowY.toLong() + value.parentPaddingTop < inset - 1L) {
                    nativeWrite()
                    return saved // Parent stopped supplying the inset: restore its native margin.
                }
                return null
            }
        }
        val next = FoldedHeaderGeometry.replacement(value) ?: return null
        original = value.marginTop
        insetEpoch = inset
        return next
    }

    fun release(value: FoldedHeaderGeometry.Snapshot): Int? {
        val saved = original
        val next = saved?.takeIf { value.statusTop == insetEpoch && value.marginTop == 0 }
        nativeWrite()
        return next
    }
}
