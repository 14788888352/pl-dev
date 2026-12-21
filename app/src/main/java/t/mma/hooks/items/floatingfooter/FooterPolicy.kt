/* Adapted from Ujhhgtg/WeKit, FloatingChatFooter.kt @ e09e52aabbfbf8370c1b149371821c76258c6c5d.
 * GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt. */
package t.mma.hooks.items.floatingfooter

internal data class FooterConfig(
    val enabled: Boolean = false,
    val above: Boolean = true,
    val radius: Int = 24,
    val side: Int = 12,
    val gap: Int = 8,
    val elevation: Int = 4,
) {
    companion object {
        const val ENABLED = "enabled"
        const val ABOVE = "floating_chat_footer_panel_above"
        const val RADIUS = "floating_chat_footer_corner_radius"
        const val SIDE = "floating_chat_footer_side_margin"
        const val GAP = "floating_chat_footer_bottom_gap"
        const val ELEVATION = "floating_chat_footer_elevation"
        val RADIUS_RANGE = 0..32
        val SIDE_RANGE = 0..32
        val GAP_RANGE = 0..24
        val ELEVATION_RANGE = 0..16

        fun read(values: Map<String, *>): FooterConfig {
            val defaults = FooterConfig()
            fun number(key: String, range: IntRange, default: Int) =
                (values[key] as? Int)?.coerceIn(range) ?: default
            return FooterConfig(
                values[ENABLED] as? Boolean ?: defaults.enabled,
                values[ABOVE] as? Boolean ?: defaults.above,
                number(RADIUS, RADIUS_RANGE, defaults.radius),
                number(SIDE, SIDE_RANGE, defaults.side),
                number(GAP, GAP_RANGE, defaults.gap),
                number(ELEVATION, ELEVATION_RANGE, defaults.elevation),
            )
        }
    }
}

/** Pixels except where explicitly noted. The IME is already included in WeChat's scroll amount. */
internal object FooterPolicy {
    const val CLOSED = 0
    const val KEYBOARD = 1
    const val EMOJI = 2
    const val APP = 3
    fun isMenu(state: Int) = state == EMOJI || state == APP

    fun cap(host: Int, ime: Int, input: Int, density: Float): Int {
        if (host <= 0 || input <= 0) return Int.MAX_VALUE
        return (host - ime - input - (120 * density).toInt()).coerceAtLeast((160 * density).toInt())
    }

    fun panelHeight(natural: Int, cap: Int): Int = minOf(natural, cap)

    fun scroll(y: Int, menu: Boolean, ime: Int, keyboardScroll: Int): Int = when {
        !menu -> y
        ime <= 0 -> 0
        keyboardScroll > 0 -> keyboardScroll
        else -> ime
    }

    fun hiddenTail(panel: Int, showing: Boolean, translation: Int): Int =
        if (showing) (panel + translation).coerceIn(0, panel) else panel

    fun bottomGap(gap: Int, nav: Int, ime: Int): Int = gap + if (ime > 0) 0 else nav

    /** Input height excludes the menu: an expanded upper panel already consumes its own space. */
    fun overlap(input: Int, bottomGap: Int): Int = input.coerceAtLeast(0) + bottomGap

    fun bubbleMargin(base: Int, overlap: Int, density: Float): Int =
        if (overlap <= 0) base else maxOf(base, overlap + (44 * density).toInt())
}

/** Recapture a host update, and only undo a value still owned by this mount. */
internal class OwnedInt {
    private var saved = 0
    private var last: Int? = null
    fun original(current: Int) = if (current == last) saved else current
    fun apply(current: Int, target: Int): Int {
        saved = original(current)
        last = target
        return target
    }
    fun restore(current: Int): Int = original(current).also { last = null }
}
