package t.mma.hooks.items.mentionextension

/** Own only the vertical space added by this decoration, never a native row snapshot. */
internal class AvatarMentionPadding {
    private var appliedTop: Int? = null
    private var appliedBottom: Int? = null
    private var topExtra = 0
    private var bottomExtra = 0

    fun update(top: Int, bottom: Int, above: Boolean, extra: Int): Pair<Int, Int> {
        val baseTop = if (appliedTop == top) top - topExtra else top
        val baseBottom = if (appliedBottom == bottom) bottom - bottomExtra else bottom
        topExtra = if (above) extra.coerceAtLeast(0) else 0
        bottomExtra = if (above) 0 else extra.coerceAtLeast(0)
        val result = (baseTop + topExtra) to (baseBottom + bottomExtra)
        appliedTop = result.first
        appliedBottom = result.second
        return result
    }

    fun release(top: Int, bottom: Int): Pair<Int, Int> {
        val result = (if (appliedTop == top) top - topExtra else top) to
            (if (appliedBottom == bottom) bottom - bottomExtra else bottom)
        appliedTop = null
        appliedBottom = null
        topExtra = 0
        bottomExtra = 0
        return result
    }
}
