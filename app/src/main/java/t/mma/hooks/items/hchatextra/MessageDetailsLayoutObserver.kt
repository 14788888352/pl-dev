package t.mma.hooks.items.hchatextra

import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.TextView
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** UI-thread only. Actions receive current views; callers must not capture root/label in them. */
internal class MessageDetailsLayoutObserver {
    private val entries = WeakHashMap<View, Entry>()

    fun observe(root: View, label: TextView, action: (View, TextView) -> Unit) {
        val existing = entries[root]
        if (existing != null && existing.label.get() === label) {
            existing.action = action
            return
        }
        cancel(root)
        val entry = Entry(root, label, action)
        entries[root] = entry
        root.addOnAttachStateChangeListener(entry)
        if (root.isAttachedToWindow) entry.onViewAttachedToWindow(root)
    }

    fun cancel(root: View) {
        entries.remove(root)?.dispose()
    }

    fun clear() {
        val old = entries.values.toList()
        entries.clear()
        old.forEach(Entry::dispose)
    }

    private inner class Entry(
        root: View,
        label: TextView,
        var action: (View, TextView) -> Unit
    ) : View.OnAttachStateChangeListener, ViewTreeObserver.OnGlobalLayoutListener {
        val root = WeakReference(root)
        val label = WeakReference(label)
        private var observer = WeakReference<ViewTreeObserver>(null)
        private var active = true
        private var generation = 0L
        private var pending: Runnable? = null
        private val geometry = GeometrySnapshot()

        override fun onGlobalLayout() = schedule()

        override fun onViewAttachedToWindow(view: View) {
            if (!isCurrent(view)) return
            removeObserver()
            val current = view.viewTreeObserver
            if (current.isAlive) {
                current.removeOnGlobalLayoutListener(this)
                current.addOnGlobalLayoutListener(this)
                observer = WeakReference(current)
            }
            geometry.reset()
            cancelPending()
            schedule()
        }

        override fun onViewDetachedFromWindow(view: View) {
            removeObserver()
            cancelPending()
            geometry.reset()
        }

        private fun isCurrent(view: View): Boolean = active && entries[view] === this

        private fun schedule() {
            val view = root.get() ?: run { dispose(); return }
            if (!isCurrent(view) || !view.isAttachedToWindow || pending != null) return
            val currentLabel = label.get() ?: run { cancel(view); return }
            // A global layout can belong to a keyboard, a header or another message.
            // Compare primitive geometry first: unchanged rows enqueue no UI callbacks.
            if (!geometry.changed(view, currentLabel)) return
            val scheduledGeneration = generation
            val callback = Runnable {
                if (generation != scheduledGeneration) return@Runnable
                pending = null
                val currentRoot = root.get() ?: run { dispose(); return@Runnable }
                val currentLabel = label.get()
                if (!isCurrent(currentRoot) || !currentRoot.isAttachedToWindow) return@Runnable
                if (currentLabel == null) {
                    cancel(currentRoot)
                    return@Runnable
                }
                // Include any later native changes coalesced while the action was pending.
                geometry.changed(currentRoot, currentLabel)
                action(currentRoot, currentLabel)
            }
            pending = callback
            if (!view.post(callback)) { pending = null; geometry.reset() }
        }

        private fun cancelPending() {
            generation++
            pending?.let { root.get()?.removeCallbacks(it) }
            pending = null
        }

        private fun removeObserver() {
            val saved = observer.get()
            if (saved?.isAlive == true) saved.removeOnGlobalLayoutListener(this)
            val current = root.get()?.viewTreeObserver
            if (current !== saved && current?.isAlive == true) current.removeOnGlobalLayoutListener(this)
            observer.clear()
        }

        fun dispose() {
            active = false
            cancelPending()
            removeObserver()
            root.get()?.removeOnAttachStateChangeListener(this)
            action = { _, _ -> }
            geometry.reset()
        }
    }

    /** Reused primitive buffer; compare geometry values without boxed Lists or aggregate hashes. */
    private class GeometrySnapshot {
        private var values = IntArray(128)
        private var length = -1
        private var cursor = 0
        private var dirty = false

        fun reset() { length = -1 }

        private fun add(value: Int) {
            if (cursor == values.size) values = values.copyOf(values.size * 2)
            if (cursor >= length || values[cursor] != value) dirty = true
            values[cursor++] = value
        }

        fun changed(root: View, label: TextView): Boolean {
            cursor = 0
            dirty = length < 0
            record(root, 0)
            // The label may be outside the bounded row subtree or removed independently.
            record(label, 4)
            if (cursor != length) dirty = true
            length = cursor
            return dirty
        }

        private fun record(view: View, depth: Int) {
            add(System.identityHashCode(view))
            add(System.identityHashCode(view.parent))
            add(view.visibility)
            add(view.left)
            add(view.top)
            add(view.right)
            add(view.bottom)
            add(view.minimumHeight)
            add(view.layoutParams?.height ?: 0)
            add(java.lang.Float.floatToIntBits(view.alpha))
            if (view is ViewGroup && depth < 4) {
                add(view.childCount)
                for (index in 0 until view.childCount) record(view.getChildAt(index), depth + 1)
            }
        }
    }
}
