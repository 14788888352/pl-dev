package t.mma.hooks.items.floatingchat

import android.view.View
import android.view.ViewGroup
import java.util.WeakHashMap
import kotlin.math.roundToInt

/** Owns only the temporary offset used to keep the native top history chip below the floating header. */
internal class NativeNewMessageChipPosition {
    private data class TranslationState(var baseline: Float, var applied: Float)

    private val positions = WeakHashMap<View, TranslationState>()
    private val viewLocation = IntArray(2)
    private val contentLocation = IntArray(2)

    fun place(view: View, content: View, targetTop: Int) {
        val current = view.translationY
        val state = positions[view]
        val position = if (state == null) {
            TranslationState(current, current).also { positions[view] = it }
        } else {
            // A value different from the last write belongs to WeChat (for example,
            // its native top/bottom transition or property animation), not this owner.
            if (current != state.applied) state.baseline = current
            state
        }

        view.getLocationOnScreen(viewLocation)
        content.getLocationOnScreen(contentLocation)
        val currentTop = viewLocation[1] - current.roundToInt() +
            position.baseline.roundToInt() - contentLocation[1]
        val next = position.baseline + targetTop - currentTop
        if (current != next) view.translationY = next
        position.applied = next
    }

    /** Add only the missing header clearance; keep native placement when it is already safe. */
    fun placeBelow(view: View, content: View, minimumTop: Int) {
        val current = view.translationY
        val state = positions[view]
        val baseline = if (state != null && current == state.applied) state.baseline else current
        view.getLocationOnScreen(viewLocation)
        content.getLocationOnScreen(contentLocation)
        val nativeTop = viewLocation[1] - contentLocation[1] - current.roundToInt() + baseline.roundToInt()
        val targetTop = maxOf(nativeTop, minimumTop)
        val maximumTop = content.height - content.paddingBottom - view.height
        // No safe slot in a short/IME-resized viewport: release rather than push it
        // outside its native parent's drawing/touch area or pull it above its native Y.
        if (nativeTop >= minimumTop || targetTop > maximumTop) {
            restore(view)
            return
        }
        place(view, content, targetTop)
    }

    /** Release our offset when WeChat changes the chip to its native bottom/new-message state. */
    fun restore(view: View) {
        positions.remove(view)?.let { restore(view, it) }
    }

    /** Release tracked chips for a chat when the floating header is disabled or detached. */
    fun restoreChildren(parent: ViewGroup) {
        positions.keys.toList()
            .filter { it.parent === parent }
            .forEach(::restore)
    }

    fun restoreAll() {
        positions.entries.toList().forEach { (view, state) -> restore(view, state) }
        positions.clear()
    }

    private fun restore(view: View, state: TranslationState) {
        if (view.translationY == state.applied && view.translationY != state.baseline) {
            view.translationY = state.baseline
        }
    }
}
