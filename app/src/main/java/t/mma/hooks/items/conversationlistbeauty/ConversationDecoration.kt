/*
 * Adapted from Ujhhgtg/WeKit BeautifyConversationList.kt and WeConversationListViewApi.kt,
 * e09e52aabbfbf8370c1b149371821c76258c6c5d. GPL-3.0; see
 * docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
 */
package t.mma.hooks.items.conversationlistbeauty

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ListView
import java.lang.ref.WeakReference

/** One row or empty footer. Keep the host's latest pressed/animation background for recycling.
 * Only mounted, decorated rows are observed; there is no hook on framework View setters. */
internal class ConversationDecoration(
    root: View,
    private val report: (String, Throwable) -> Unit,
) : View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
    private val backgrounds = ArrayList<Background>()
    private val rootRef = WeakReference(root)
    private var hidden: WeakReference<View>? = null
    private var originalVisibility = View.VISIBLE
    var gap = 0
        private set

    private class Background(view: View, val applied: Drawable, val inset: Int, val topGap: Int) {
        val ref = WeakReference(view)
        var original: Drawable? = view.background
        private val left = view.paddingLeft
        private val top = view.paddingTop
        private val right = view.paddingRight
        private val bottom = view.paddingBottom

        fun apply(view: View) {
            if (view.background === applied) return
            original = view.background
            view.background = applied
            view.setPadding(left + inset, top + topGap, right + inset, bottom)
        }

        fun restore() {
            val view = ref.get() ?: return
            val ownsPadding = view.paddingLeft == left + inset && view.paddingTop == top + topGap &&
                view.paddingRight == right + inset && view.paddingBottom == bottom
            if (view.background === applied) view.background = original
            if (ownsPadding) view.setPadding(left, top, right, bottom)
        }
    }

    fun paint(view: View, drawable: Drawable, inset: Int = 0, topGap: Int = 0) {
        if (backgrounds.isEmpty()) {
            val root = rootRef.get() ?: return
            root.addOnAttachStateChangeListener(this)
            if (root.isAttachedToWindow) onViewAttachedToWindow(root)
        }
        if (view === rootRef.get()) gap = topGap
        val background = Background(view, drawable, inset, topGap)
        backgrounds.add(background)
        background.apply(view)
    }

    fun hideDivider(row: View) {
        val branch = row.child(0)?.child(1)?.child(1) ?: return
        val divider = branch.child(1) ?: branch
        originalVisibility = divider.visibility
        hidden = WeakReference(divider)
        divider.visibility = View.GONE
    }

    private fun View.child(index: Int) = (this as? ViewGroup)?.getChildAt(index)

    override fun onViewAttachedToWindow(v: View) {
        v.viewTreeObserver.addOnPreDrawListener(this)
    }

    override fun onViewDetachedFromWindow(v: View) {
        val observer = v.viewTreeObserver
        if (observer.isAlive) observer.removeOnPreDrawListener(this)
    }

    override fun onPreDraw(): Boolean {
        try {
            for (index in backgrounds.indices) {
                val background = backgrounds[index]
                val view = background.ref.get() ?: continue
                if (view.background !== background.applied) background.apply(view)
            }
        } catch (error: Throwable) {
            report("row.onPreDraw", error)
        }
        return true
    }

    fun restore() {
        if (backgrounds.isNotEmpty()) {
            rootRef.get()?.let { root ->
                root.removeOnAttachStateChangeListener(this)
                if (root.isAttachedToWindow) onViewDetachedFromWindow(root)
            }
            backgrounds.forEach { it.restore() }
            backgrounds.clear()
        }
        hidden?.get()?.let { if (it.visibility == View.GONE) it.visibility = originalVisibility }
        hidden = null
        gap = 0
    }
}

internal class ConversationListDivider(list: ListView) {
    private val original = list.divider
    private val height = list.dividerHeight
    private val applied = ColorDrawable(Color.TRANSPARENT)

    fun hide(list: ListView) {
        if (list.divider !== applied) list.divider = applied
        if (list.dividerHeight != 0) list.dividerHeight = 0
    }

    fun restore(list: ListView) {
        if (list.divider !== applied) return
        list.divider = original
        list.dividerHeight = height
    }
}
