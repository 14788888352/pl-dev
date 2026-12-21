/* Adapted from Ujhhgtg/WeKit, FloatingChatFooter.kt @ e09e52aabbfbf8370c1b149371821c76258c6c5d.
 * GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt. */
package t.mma.hooks.items.floatingfooter

import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import t.mma.utils.KavaReflector

/** Bottom-inset ownership only. The floating header independently manages the top edge. */
internal class FooterObstacles(
    private val footer: View,
    private val scroll: ViewGroup,
    private val methods: FooterMethods,
    private val onList: (View) -> Unit,
) : AutoCloseable {
    private val navigation = Navigation(scroll)
    private var content: ViewGroup? = null
    private var list: ViewGroup? = null
    private var bubble: View? = null
    private val bubbleBottom = OwnedInt()
    private val listPadding = OwnedInt()
    private var childCount = -1
    private var scrollCount = -1
    private var listCount = -1
    var recycler: View? = null
        private set

    fun navigationInset(ime: Int) = navigation.inset(ime)

    fun extraBottom(): Int {
        val value = recycler?.paddingBottom ?: return 0
        return (value - listPadding.original(value)).coerceAtLeast(0)
    }

    fun update(overlap: Int) {
        if (scroll.childCount != scrollCount || content?.parent !== scroll) {
            scrollCount = scroll.childCount
            content = null
            for (i in 0 until scrollCount) {
                val view = scroll.getChildAt(i)
                if (view.javaClass.name == CHAT + "ChattingContent") { content = view as? ViewGroup; break }
            }
            childCount = -1
        }
        val host = content ?: return
        if (host.childCount != childCount || bubble?.let { it.parent !== host } == true ||
            list?.let { !it.isAttachedToWindow } == true) {
            childCount = host.childCount
            findBubble(host)
            val found = host.findChild { it.javaClass.name == LIST_HOST } as? ViewGroup
            if (found !== list) {
                restoreList()
                list = found
                listCount = -1
                if (found != null) safely { onList(found) }
            }
        }
        list?.let { owner ->
            if (owner.childCount != listCount || recycler?.let { !it.isAttachedToWindow } == true) {
                listCount = owner.childCount
                val found = owner.findChild {
                    it.javaClass.name == "com.tencent.mm.pluginsdk.ui.tools.ScrollControlRecyclerView" ||
                        it.javaClass.name == "com.tencent.mm.pluginsdk.ui.tools.ChattingRecyclerView" ||
                        methods.recyclerClass?.isInstance(it) == true
                }
                if (found !== recycler) { restoreList(); recycler = found }
            }
        }
        recycler?.let { view ->
            val old = view.paddingBottom
            val target = listPadding.original(old) + overlap
            if (old != target) {
                val follow = target > old && !view.canScrollVertically(1)
                view.bottomPadding(listPadding.apply(old, target))
                if (follow) view.scrollBy(0, target - old)
            }
        }
        val chip = bubble ?: return
        val lp = chip.layoutParams as? FrameLayout.LayoutParams ?: return
        if (lp.gravity and Gravity.VERTICAL_GRAVITY_MASK != Gravity.BOTTOM || overlap <= 0) {
            restoreBubble()
            return
        }
        val covered = (host.bottom + host.translationY - footer.top - footer.translationY).toInt().coerceAtLeast(0)
        val next = FooterPolicy.bubbleMargin(bubbleBottom.original(lp.bottomMargin), covered, footer.resources.displayMetrics.density)
        if (lp.bottomMargin != next) {
            lp.bottomMargin = bubbleBottom.apply(lp.bottomMargin, next)
            chip.layoutParams = lp
        }
    }

    private fun findBubble(host: ViewGroup) {
        var candidate: View? = null
        for (i in 0 until host.childCount) {
            val row = host.getChildAt(i) as? LinearLayout ?: continue
            if (row.gravity and Gravity.VERTICAL_GRAVITY_MASK != Gravity.CENTER_VERTICAL ||
                row.gravity and Gravity.HORIZONTAL_GRAVITY_MASK != Gravity.CENTER_HORIZONTAL) continue
            var icon = false
            var text = false
            for (n in 0 until row.childCount) {
                val child = row.getChildAt(n)
                if (child.javaClass.name == "com.tencent.mm.ui.widget.imageview.WeImageView") icon = true
                if (child is TextView) text = true
            }
            if (icon && text) { candidate = row; break }
        }
        if (candidate !== bubble) { restoreBubble(); bubble = candidate }
    }

    private fun restoreList() {
        recycler?.let { it.bottomPadding(listPadding.restore(it.paddingBottom)) }
        recycler = null
    }

    private fun restoreBubble() {
        val chip = bubble ?: return
        val lp = chip.layoutParams as? FrameLayout.LayoutParams ?: return
        val margin = bubbleBottom.restore(lp.bottomMargin)
        if (lp.bottomMargin != margin) { lp.bottomMargin = margin; chip.layoutParams = lp }
    }

    override fun close() {
        safely { restoreList() }
        safely { restoreBubble() }
        safely { navigation.close() }
    }

    /** Observe the host's final geometry after fitSystemWindows. Never change global Window flags. */
    private class Navigation(private val scroll: View) : AutoCloseable {
        private val layout = scroll.ancestor(CHAT + "ChattingUILayout")
        private val wrapper = scroll.ancestor("com.tencent.mm.ui.widget.EdgeToEdgeWrapperLayout")
        private val colorGetter = KavaReflector.findDeclaredMethod(wrapper?.javaClass, "getNavigationBarBackgroundColor")
        private val colorSetter = KavaReflector.findDeclaredMethod(wrapper?.javaClass, "setNavigationBarBackgroundColor", Integer.TYPE)
        private val paint = layout?.let { KavaReflector.readField(it.javaClass.singleField(Paint::class.java), it) as? Paint }
        private val layoutPadding = OwnedInt()
        private val wrapperPadding = OwnedInt()
        private val alpha = OwnedInt()
        private var color: Int? = null
        private val location = IntArray(2)

        fun inset(ime: Int): Int {
            if (Build.VERSION.SDK_INT < 30 || layout == null || ime > 0 || !scroll.isShown) return 0
            val nav = scroll.rootWindowInsets?.getInsets(WindowInsets.Type.navigationBars())?.bottom ?: 0
            if (nav <= 0 || scroll.height <= 0) return 0
            val rootHeight = scroll.rootView.height
            if (rootHeight <= 0) return 0
            if (wrapper != null && wrapper.bottomInWindow() > rootHeight - nav) {
                consume(wrapper, nav, wrapperPadding)
                if (color == null && colorSetter != null && colorGetter != null) {
                    val current = KavaReflector.invoke(colorGetter, wrapper) as? Int
                    if (current != null && current != Color.TRANSPARENT &&
                        KavaReflector.invokeSuccessfully(colorSetter, wrapper, Color.TRANSPARENT)) color = current
                }
            }
            if (layout.bottomInWindow() > rootHeight - nav) {
                consume(layout, nav, layoutPadding)
                if (paint != null && paint.alpha != 0) { paint.alpha = alpha.apply(paint.alpha, 0); layout.invalidate() }
            }
            // A window or ancestor that ends above navigation already paid this inset.
            return (scroll.bottomInWindow() - (rootHeight - nav)).coerceIn(0, nav)
        }

        private fun View.bottomInWindow(): Int { getLocationInWindow(location); return location[1] + height }

        private fun consume(view: View, nav: Int, owner: OwnedInt) {
            val old = view.paddingBottom
            val original = owner.original(old)
            if (original < nav) return
            val keep = original - nav
            if (old != keep) view.bottomPadding(owner.apply(old, keep))
        }

        override fun close() {
            layout?.let { it.bottomPadding(layoutPadding.restore(it.paddingBottom)) }
            wrapper?.let { it.bottomPadding(wrapperPadding.restore(it.paddingBottom)) }
            paint?.let { it.alpha = alpha.restore(it.alpha); layout?.invalidate() }
            if (color != null && KavaReflector.invoke(colorGetter, wrapper) == Color.TRANSPARENT) {
                KavaReflector.invoke(colorSetter, wrapper, color)
            }
            layout?.requestApplyInsets()
        }
    }
}

private fun View.bottomPadding(bottom: Int) {
    if (paddingBottom != bottom) setPadding(paddingLeft, paddingTop, paddingRight, bottom)
}
