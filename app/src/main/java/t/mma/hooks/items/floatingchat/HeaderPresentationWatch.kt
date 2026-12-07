package t.mma.hooks.items.floatingchat

import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Watch only registered headers. Stable frames read owned references, never message subtrees. */
internal class HeaderPresentationWatch(
    private val damaged: (ViewGroup, ViewGroup) -> Boolean,
    private val repair: (ViewGroup) -> Unit
) {
    private val entries = WeakHashMap<ViewGroup, Entry>()
    private var closed = false

    fun bind(layout: ViewGroup, header: ViewGroup) {
        if (closed) return
        val existing = entries[layout]
        if (existing?.header?.get() === header) return
        remove(layout)
        val entry = Entry(layout, header)
        entries[layout] = entry
        header.addOnLayoutChangeListener(entry)
        header.addOnAttachStateChangeListener(entry)
        entry.attachObserver()
    }

    fun remove(layout: ViewGroup) { entries.remove(layout)?.dispose() }

    fun close() {
        if (closed) return
        closed = true
        val previous = entries.values.toList()
        entries.clear()
        previous.forEach(Entry::dispose)
    }

    private inner class Entry(layout: ViewGroup, header: ViewGroup) :
        View.OnLayoutChangeListener, View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
        val layout = WeakReference(layout)
        val header = WeakReference(header)
        private var observer = WeakReference<ViewTreeObserver>(null)
        private var active = true
        private var requested = false
        private var lastParent = WeakReference<Any>(null)
        private var lastFirst = WeakReference<View>(null)
        private var lastLast = WeakReference<View>(null)
        private var lastCount = -1

        private fun current(): ViewGroup? {
            val owner = layout.get() ?: return null
            return owner.takeIf { active && !closed && entries[it] === this }
        }

        fun attachObserver() {
            val owner = current() ?: return
            val current = owner.viewTreeObserver
            val saved = observer.get()
            if (saved === current && current.isAlive) return
            if (saved?.isAlive == true) saved.removeOnPreDrawListener(this)
            if (current.isAlive) {
                current.removeOnPreDrawListener(this)
                current.addOnPreDrawListener(this)
                observer = WeakReference(current)
            }
        }

        override fun onPreDraw(): Boolean {
            val owner = current() ?: return true
            val view = header.get() ?: return true
            if (!owner.isAttachedToWindow || !owner.isShown) return true
            val count = view.childCount
            val first = if (count > 0) view.getChildAt(0) else null
            val last = if (count > 0) view.getChildAt(count - 1) else null
            val initialized = lastCount >= 0
            val structureChanged = lastCount != count || lastParent.get() !== view.parent ||
                lastFirst.get() !== first || lastLast.get() !== last
            if (structureChanged) {
                lastCount = count
                lastParent = WeakReference(view.parent)
                lastFirst = WeakReference(first)
                lastLast = WeakReference(last)
                requested = false
            }
            if (!damaged(owner, view) && !(initialized && structureChanged)) {
                requested = false
                return true
            }
            if (!requested) {
                requested = true
                repair(owner)
                // A preDraw listener added during dispatch needs one following frame.
                owner.postInvalidateOnAnimation()
            }
            return true
        }

        override fun onLayoutChange(view: View, l: Int, t: Int, r: Int, b: Int,
            oldL: Int, oldT: Int, oldR: Int, oldB: Int) {
            val owner = current() ?: return
            attachObserver()
            // Native menu replacement can keep the header's outer bounds unchanged.
            // Coalesce that event, then let the healthy preDraw release the latch.
            if (!requested) {
                requested = true
                repair(owner)
            }
        }

        override fun onViewAttachedToWindow(view: View) {
            val owner = current() ?: return
            requested = true
            attachObserver()
            repair(owner)
        }
        override fun onViewDetachedFromWindow(view: View) {
            // A native remove/re-add transaction is not a chat exit. The owner layout's
            // observer remains until its own explicit lifecycle release.
            requested = false
        }

        fun dispose() {
            active = false
            val saved = observer.get()
            if (saved?.isAlive == true) saved.removeOnPreDrawListener(this)
            val current = layout.get()?.viewTreeObserver
            if (current !== saved && current?.isAlive == true) current.removeOnPreDrawListener(this)
            header.get()?.removeOnLayoutChangeListener(this)
            header.get()?.removeOnAttachStateChangeListener(this)
            observer.clear()
            lastParent.clear(); lastFirst.clear(); lastLast.clear()
        }
    }
}
