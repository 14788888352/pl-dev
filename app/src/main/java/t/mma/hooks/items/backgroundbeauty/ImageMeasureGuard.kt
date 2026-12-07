package t.mma.hooks.items.backgroundbeauty

import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView

/** Preserve native media measurements only inside the input-underlay resize transaction. */
internal object ImageMeasureGuard {
    private data class Pin(
        val view: ImageView,
        val drawable: Drawable,
        val parent: ViewGroup,
        val parentWidth: Int,
        val row: View,
        val rowTag: Any?,
        val params: ViewGroup.LayoutParams,
        val width: Int,
        val height: Int,
        val measuredWidth: Int,
        val measuredHeight: Int
    )

    fun <T> protect(content: View, list: ViewGroup, targetWidth: Int, block: () -> T): T {
        // A genuine window-width change must be measured entirely by the host.
        if (content.width <= 0 || content.width != targetWidth || list.width <= 0) return block()
        val pins = ArrayList<Pin>()
        var visited = 0
        fun collect(view: View, row: View) {
            if (++visited > 512 || view.visibility != View.VISIBLE) return
            if (view is ImageView) {
                val drawable = view.drawable
                val params = view.layoutParams
                val parent = view.parent as? ViewGroup
                if (drawable != null && params != null && parent != null &&
                    row.tag != null && !row.isLayoutRequested && !view.isLayoutRequested &&
                    view.measuredWidth > 0 && view.measuredHeight > 0 &&
                    view.width == view.measuredWidth && view.height == view.measuredHeight &&
                    (params.width == ViewGroup.LayoutParams.WRAP_CONTENT ||
                        params.height == ViewGroup.LayoutParams.WRAP_CONTENT)) {
                    pins += Pin(view, drawable, parent, parent.width, row, row.tag, params,
                        params.width, params.height, view.measuredWidth, view.measuredHeight)
                }
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) collect(view.getChildAt(index), row)
            }
        }
        for (index in 0 until list.childCount) {
            val row = list.getChildAt(index)
            collect(row, row)
        }
        val active = pins.filter { pin ->
            pin.view.parent === pin.parent && pin.parent.width == pin.parentWidth &&
                pin.view.drawable === pin.drawable && pin.view.layoutParams === pin.params &&
                pin.row.parent === list && pin.row.tag === pin.rowTag &&
                !pin.view.isLayoutRequested && !pin.row.isLayoutRequested
        }
        try {
            active.forEach { pin ->
                if (pin.width == ViewGroup.LayoutParams.WRAP_CONTENT) pin.params.width = pin.measuredWidth
                if (pin.height == ViewGroup.LayoutParams.WRAP_CONTENT) pin.params.height = pin.measuredHeight
            }
            return block()
        } finally {
            // Undo our exact temporary writes even if native binding replaced the image,
            // row tag or LP object. Preserve any different value written by the host.
            active.forEach { pin ->
                if (pin.width == ViewGroup.LayoutParams.WRAP_CONTENT && pin.params.width == pin.measuredWidth) {
                    pin.params.width = pin.width
                }
                if (pin.height == ViewGroup.LayoutParams.WRAP_CONTENT && pin.params.height == pin.measuredHeight) {
                    pin.params.height = pin.height
                }
            }
        }
    }
}
