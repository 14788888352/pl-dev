package t.mma.hooks.items.floatingchat

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.roundToInt

/** Local geometry owner for the native tongue; never participates in the card stack. */
internal class NativeJumpBarHeaderPosition(
    private val resourceId: (View, String) -> Int,
    private val findContent: (View, Int) -> ViewGroup?
) {
    private class Binding(layout: ViewGroup, header: View) {
        val layout = WeakReference(layout)
        val header = WeakReference(header)
        var content = WeakReference<ViewGroup>(null)
        var bar = WeakReference<View>(null)
        var baseline: Float? = null
        var applied = 0f
        var observer = WeakReference<ViewTreeObserver>(null)
        var listener: ViewTreeObserver.OnPreDrawListener? = null
    }

    private val bindings = WeakHashMap<ViewGroup, Binding>()
    private val location = IntArray(2)
    private val contentLocation = IntArray(2)
    private var closed = false

    fun bind(layout: ViewGroup, header: View) {
        if (closed) return
        var entry = bindings[layout]
        if (entry == null || entry.header.get() !== header || entry.observer.get() !== layout.viewTreeObserver) {
            unbind(layout)
            entry = Binding(layout, header)
            bindings[layout] = entry
            val bound = entry
            val observer = layout.viewTreeObserver
            val listener = ViewTreeObserver.OnPreDrawListener {
                val current = bound.layout.get()
                val title = bound.header.get()
                if (closed || current == null || bindings[current] !== bound) {
                    detach(bound)
                    release(bound)
                } else if (title == null) {
                    unbind(current)
                } else if (bound.observer.get() !== current.viewTreeObserver) {
                    bind(current, title)
                } else update(bound)
                true
            }
            entry.observer = WeakReference(observer)
            entry.listener = listener
            if (observer.isAlive) observer.addOnPreDrawListener(listener)
        }
        // bind can itself run during preDraw: repair this frame, not only the next one.
        update(entry)
    }

    fun unbind(layout: ViewGroup) {
        val entry = bindings.remove(layout) ?: return
        detach(entry)
        release(entry)
    }

    private fun detach(entry: Binding) {
        entry.listener?.let { listener ->
            val previous = entry.observer.get()
            previous?.takeIf { it.isAlive }?.removeOnPreDrawListener(listener)
            val current = entry.layout.get()?.viewTreeObserver
            if (current !== previous && current?.isAlive == true) current.removeOnPreDrawListener(listener)
        }
        entry.listener = null
        entry.observer.clear()
    }

    fun close() {
        closed = true
        bindings.keys.toList().forEach(::unbind)
    }

    private fun belongsTo(view: View, layout: ViewGroup): Boolean {
        var current: View? = view
        while (current != null) {
            if (current === layout) return true
            current = current.parent as? View
        }
        return false
    }

    private fun update(entry: Binding) {
        val layout = entry.layout.get() ?: return
        val header = entry.header.get()
        if (header == null || !layout.isAttachedToWindow || !layout.isShown ||
            !header.isAttachedToWindow || !header.isShown) {
            release(entry)
            return
        }
        val contentId = resourceId(layout, "bki")
        val content = entry.content.get()?.takeIf { contentId != 0 && it.id == contentId && belongsTo(it, layout) }
            ?: if (contentId != 0) findContent(layout, contentId) else null
        if (entry.content.get() !== content) entry.content = WeakReference(content)
        val barId = resourceId(layout, "bm4")
        var bar: View? = null
        if (content != null && barId != 0) {
            for (index in 0 until content.childCount) {
                val child = content.getChildAt(index)
                if (child.id == barId) { bar = child; break }
            }
        }
        if (entry.bar.get() !== bar) {
            release(entry)
            entry.bar = WeakReference(bar)
        }
        val params = bar?.layoutParams as? FrameLayout.LayoutParams
        if (content == null || !content.isShown || bar == null || bar.visibility != View.VISIBLE ||
            params == null || params.gravity and Gravity.VERTICAL_GRAVITY_MASK != Gravity.TOP ||
            layout.isLayoutRequested || header.isLayoutRequested || content.isLayoutRequested ||
            bar.isLayoutRequested || header.height <= 0 || content.height <= 0 || bar.height <= 0) {
            // A resized/pending viewport must never retain the last frame's now-unsafe offset.
            release(entry)
            return
        }
        val current = bar.translationY
        val baseline = entry.baseline?.takeIf { current == entry.applied } ?: current
        bar.getLocationOnScreen(location)
        content.getLocationOnScreen(contentLocation)
        val nativeTop = location[1] - contentLocation[1] - current.roundToInt() + baseline.roundToInt()
        header.getLocationOnScreen(location)
        val gap = (8 * layout.resources.displayMetrics.density).roundToInt()
        val minimum = maxOf(content.paddingTop, location[1] + header.height + gap - contentLocation[1])
        val maximum = content.height - content.paddingBottom - bar.height
        if (nativeTop >= minimum || minimum > maximum) {
            release(entry)
            return
        }
        val next = baseline + minimum - nativeTop
        entry.baseline = baseline
        entry.applied = next
        if (current != next) bar.translationY = next
    }

    private fun release(entry: Binding) {
        val bar = entry.bar.get()
        val baseline = entry.baseline
        entry.baseline = null
        if (bar != null && baseline != null && bar.translationY == entry.applied && bar.translationY != baseline) {
            bar.translationY = baseline
        }
    }
}
