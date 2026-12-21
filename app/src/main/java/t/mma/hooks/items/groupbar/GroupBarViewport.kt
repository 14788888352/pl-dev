package t.mma.hooks.items.groupbar

/** A host layout can replace/reset its margin. Only undo the inset we still own. */
internal class GroupBarViewport {
    private var applied = 0
    private var lastMargin = 0

    fun margin(current: Int, height: Int): Int {
        val baseline = if (current == lastMargin) current - applied else current
        applied = height
        lastMargin = baseline + height
        return lastMargin
    }

    // The host already places its first ordinary child below the title. Our reservation
    // moves that entire viewport, including every native and third-party header, together.
    fun top(titleBottom: Int, firstContentTop: Int?, pinned: Boolean): Int =
        if (pinned || firstContentTop == null) titleBottom
        else minOf(titleBottom, firstContentTop - applied)
}
