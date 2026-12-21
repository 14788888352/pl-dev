/* Adapted from Ujhhgtg/WeKit, FloatingChatFooter.kt @ e09e52aabbfbf8370c1b149371821c76258c6c5d.
 * GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt. */
package t.mma.hooks.items.floatingfooter

import android.content.res.Configuration
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.MarginLayoutParams
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.RelativeLayout
import t.mma.utils.KavaReflector
import kotlin.math.roundToInt

/** One reversible attachment, always confined to the UI thread. */
internal class FooterMount private constructor(
    private val footer: ViewGroup,
    val scroll: ViewGroup,
    private val root: RelativeLayout,
    private val quote: View,
    private val input: LinearLayout,
    private val panel: ViewGroup,
    private val methods: FooterMethods,
    private var config: FooterConfig,
    private val natural: Map<View, Int>,
    private val detach: (View) -> Unit,
    onList: (View) -> Unit,
    private val resize: (View, Int) -> Unit,
) : ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener, AutoCloseable {
    private val obstacles = FooterObstacles(footer, scroll, methods, onList)
    private val density get() = footer.resources.displayMetrics.density
    private val originalPanelParams = panel.layoutParams
    private val originalPanelIndex = input.indexOfChild(panel)
    private val panelWasLast = originalPanelIndex == input.childCount - 1
    private val originalPanelVisibility = panel.visibility
    private val originalPanelId = panel.id
    private val originalClip = footer.clipToOutline
    private val originalOutline = footer.outlineProvider
    private val originalElevation = footer.elevation
    private var appliedElevation: Float? = null
    private var originalBackground = footer.background
    private var surface: GradientDrawable? = null
    private val sideLeft = OwnedInt()
    private val sideRight = OwnedInt()
    private val top = OwnedInt()
    private val bottom = OwnedInt()
    private var hidden = 0
    private var radius = -1f
    private val outline = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, (view.height - hidden).coerceAtLeast(1), radius.coerceAtLeast(0f))
        }
    }
    private var observer: ViewTreeObserver? = null
    private var keyboardScroll = 0
    private var keyboardHeight = 0
    private var nativePanelHeight = originalPanelParams.height
    private var appliedPanelHeight = 0
    private var body: View? = null
    private var appChildCount = -1
    private var appliedBodyHeight = 0
    private var resizedApp = false
    private var app: View? = null
    private var moved = false
    private var closed = false

    val above get() = moved && !closed
    val menuVisible get() = above && panel.visibility == View.VISIBLE
    val recycler get() = obstacles.recycler
    fun extraBottom() = obstacles.extraBottom()

    fun install() {
        footer.addOnAttachStateChangeListener(this)
        if (config.above) movePanel()
        footer.outlineProvider = outline
        footer.clipToOutline = true
        observer = footer.viewTreeObserver.also { it.addOnPreDrawListener(this) }
        update(config)
    }

    private fun movePanel() {
        // On hot enable close an already raised native panel through its own state machine first.
        if (footer.translationY < 0 && imeHeight() == 0 && showingContent()) {
            KavaReflector.invokeOrThrow(methods.config, footer, FooterPolicy.CLOSED, true, -1)
        }
        moved = true
        if (panel.id == View.NO_ID) panel.id = View.generateViewId()
        input.removeView(panel)
        panel.visibility = View.GONE
        // Use BELOW for visual order but append at the end: ChatToolbar's [0,1] still points at input.
        root.addView(panel, RelativeLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, nativePanelHeight))
        val params = quote.layoutParams as RelativeLayout.LayoutParams
        params.addRule(RelativeLayout.BELOW, panel.id)
        quote.layoutParams = params
    }

    private fun restorePanel() {
        if (!moved) return
        val visible = panel.visibility == View.VISIBLE
        moved = false
        val params = quote.layoutParams as? RelativeLayout.LayoutParams
        if (params != null && params.getRule(RelativeLayout.BELOW) == panel.id) {
            params.removeRule(RelativeLayout.BELOW)
            quote.layoutParams = params
        }
        if (panel.parent === root) root.removeView(panel)
        if (originalPanelId == View.NO_ID) panel.id = originalPanelId
        originalPanelParams.height = nativePanelHeight
        panel.visibility = originalPanelVisibility
        // A toolbar can have been inserted or removed at the start of the column meanwhile.
        val index = if (panelWasLast) input.childCount else originalPanelIndex.coerceIn(0, input.childCount)
        if (panel.parent == null) input.addView(panel, index, originalPanelParams)
        if (visible && footer.isAttachedToWindow) {
            val state = if (imeHeight() > 0) FooterPolicy.KEYBOARD else FooterPolicy.CLOSED
            KavaReflector.invokeOrThrow(methods.config, footer, state, true, -1)
        }
    }

    fun update(next: FooterConfig) {
        config = next
        onPreDraw()
    }

    override fun onPreDraw(): Boolean {
        if (closed) return true
        try {
            if (footer.parent !== scroll || panel.parent !== (if (above) root else input)) {
                detach(footer)
                return true
            }
            drawCard()
            layout()
        } catch (error: Throwable) {
            detach(footer)
            footerError(error)
        }
        return true
    }

    private fun drawCard() {
        val tail = if (above) 0 else FooterPolicy.hiddenTail(panel.height, showingContent(), footer.translationY.toInt())
        val targetRadius = density * config.radius
        if (tail != hidden || radius != targetRadius) {
            hidden = tail
            radius = targetRadius
            footer.invalidateOutline()
        }
        val elevation = density * config.elevation
        if (footer.elevation != elevation) { footer.elevation = elevation; appliedElevation = elevation }
        val dark = footer.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        if (!dark) { restoreSurface(); return }
        val drawable = surface ?: GradientDrawable().apply {
            setColor(0xFF242424.toInt())
            setStroke(density.roundToInt().coerceAtLeast(1), 0x24FFFFFF)
        }.also { surface = it }
        if (drawable.cornerRadius != radius) drawable.cornerRadius = radius
        if (footer.background !== drawable) {
            originalBackground = footer.background
            footer.background = drawable
        }
    }

    private fun restoreSurface() {
        if (surface != null && footer.background === surface) footer.background = originalBackground
        surface = null
    }

    private fun showingContent(): Boolean {
        for (i in 0 until panel.childCount) if (panel.getChildAt(i).visibility == View.VISIBLE) return true
        return false
    }

    private fun inputHeight(): Int {
        if (!above) return (footer.height - panel.height).coerceAtLeast(0)
        // Never subtract measurements taken on different sides of a visibility change.
        var height = 0
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            if (child !== panel && child.visibility != View.GONE) height += child.height
        }
        return height
    }

    fun imeHeight(): Int = if (Build.VERSION.SDK_INT >= 30) {
        footer.rootWindowInsets?.getInsets(WindowInsets.Type.ime())?.bottom ?: 0
    } else 0

    private fun layout() {
        val params = footer.layoutParams as? MarginLayoutParams ?: return
        val ime = imeHeight()
        val height = inputHeight()
        if (above) resizePanel(height, ime) else if (panel.layoutParams.height <= 0) return
        val nav = obstacles.navigationInset(ime)
        val below = FooterPolicy.bottomGap((density * config.gap).roundToInt(), nav, ime)
        val overlap = FooterPolicy.overlap(height, below)
        val lower = if (above) below else below - panel.layoutParams.height
        val side = (density * config.side).roundToInt()
        if (params.leftMargin != side || params.rightMargin != side || params.topMargin != -overlap || params.bottomMargin != lower) {
            params.leftMargin = sideLeft.apply(params.leftMargin, side)
            params.rightMargin = sideRight.apply(params.rightMargin, side)
            params.topMargin = top.apply(params.topMargin, -overlap)
            params.bottomMargin = bottom.apply(params.bottomMargin, lower)
            footer.requestLayout()
        }
        obstacles.update(if (footer.visibility == View.VISIBLE) overlap else 0)
    }

    fun switching(state: Int) {
        if (!above) return
        if (!FooterPolicy.isMenu(state)) panel.visibility = View.GONE
        else resizePanel(inputHeight(), imeHeight())
    }

    fun switched() {
        if (above) resizePanel(inputHeight(), imeHeight())
    }

    fun refreshBottom() {
        keyboardHeight = 0
        if (above && panel.layoutParams.height > 0) nativePanelHeight = panel.layoutParams.height
        layout()
    }

    fun onNaturalHeight() { appliedBodyHeight = 0 }

    fun scrollY(requested: Int): Int {
        val ime = imeHeight()
        if (!menuVisible && requested > 0 && ime > 0) keyboardScroll = requested
        if (ime == 0) keyboardScroll = 0
        return FooterPolicy.scroll(requested, menuVisible, ime, keyboardScroll)
    }

    fun menuHeight() = panel.height.takeIf { it > 0 } ?: panel.layoutParams.height.coerceAtLeast(0)

    fun temporaryEditorAnchor(): Runnable? {
        if (!above) return null
        val loc = IntArray(2)
        footer.getLocationOnScreen(loc)
        val desired = loc[1] + inputHeight()
        panel.getLocationOnScreen(loc)
        val saved = panel.translationY
        panel.translationY = saved + desired - loc[1]
        return Runnable { panel.translationY = saved }
    }

    private fun appPanel(): View? {
        app?.takeIf { it.parent === panel }?.let { return it }
        for (i in 0 until panel.childCount) {
            val child = panel.getChildAt(i)
            if (methods.setPort.declaringClass.isInstance(child)) {
                app = child
                body = null
                appliedBodyHeight = 0
                resizedApp = false
                return child
            }
        }
        return null
    }

    private fun naturalHeight(view: View?): Int {
        if (view != null) natural[view]?.let { return it }
        if (keyboardHeight <= 0) {
            keyboardHeight = (KavaReflector.invoke(methods.getKeyboard, footer) as? Int)?.takeIf { it > 0 } ?: nativePanelHeight
        }
        return keyboardHeight
    }

    private fun resizePanel(height: Int, ime: Int) {
        val view = appPanel()
        val desired = naturalHeight(view)
        if (desired <= 0) return
        val params = panel.layoutParams
        val target = FooterPolicy.panelHeight(desired, FooterPolicy.cap(scroll.height, ime, height, density))
        if (params.height != target) {
            if (params.height > 0 && params.height != appliedPanelHeight) nativePanelHeight = params.height
            params.height = target
            panel.layoutParams = params
        }
        appliedPanelHeight = target
        if (view !is ViewGroup) return
        if (body?.parent == null && (view.childCount != appChildCount || appliedBodyHeight != target)) {
            appChildCount = view.childCount
            body = view.findChild { it.layoutParams?.height == desired }
        }
        if (appliedBodyHeight != target) {
            if (desired != target || resizedApp) resize(view, target)
            resizedApp = target != desired
            appliedBodyHeight = target
        }
        body?.let { child ->
            val lp = child.layoutParams ?: return@let
            if (lp.height != target) { lp.height = target; child.layoutParams = lp }
        }
    }

    private fun restoreApp() {
        val view = app ?: return
        val naturalHeight = naturalHeight(view)
        if (naturalHeight <= 0) return
        val child = body
        if (child != null && child.layoutParams?.height == appliedBodyHeight && appliedBodyHeight != naturalHeight) {
            child.layoutParams = child.layoutParams.apply { height = naturalHeight }
        }
        if (resizedApp) resize(view, naturalHeight)
    }

    override fun onViewAttachedToWindow(v: View) = Unit
    override fun onViewDetachedFromWindow(v: View) { detach(v) }

    override fun close() {
        if (closed) return
        closed = true
        footer.removeOnAttachStateChangeListener(this)
        observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
        observer = null
        safely { obstacles.close() }
        safely { restoreApp() }
        safely { restorePanel() }
        safely {
            val lp = footer.layoutParams as? MarginLayoutParams ?: return@safely
            lp.leftMargin = sideLeft.restore(lp.leftMargin)
            lp.rightMargin = sideRight.restore(lp.rightMargin)
            lp.topMargin = top.restore(lp.topMargin)
            lp.bottomMargin = bottom.restore(lp.bottomMargin)
            footer.requestLayout()
        }
        safely { restoreSurface() }
        safely {
            if (footer.elevation == appliedElevation) footer.elevation = originalElevation
            if (footer.outlineProvider === outline) {
                footer.outlineProvider = originalOutline
                footer.clipToOutline = originalClip
                footer.invalidateOutline()
            }
        }
    }

    companion object {
        fun create(
            footer: ViewGroup, methods: FooterMethods, config: FooterConfig, natural: Map<View, Int>,
            detach: (View) -> Unit, onList: (View) -> Unit, resize: (View, Int) -> Unit,
        ): FooterMount? {
            val scroll = footer.parent as? ViewGroup ?: return null
            if (scroll.javaClass.name != SCROLL || footer.layoutParams !is MarginLayoutParams) return null
            val panel = footer.findChild { it.javaClass.name == CHAT + "ChatFooterBottom" } as? ViewGroup ?: return null
            val input = panel.parent as? LinearLayout ?: return null
            val root = input.parent as? RelativeLayout ?: return null
            if (root.parent !== footer || input.orientation != LinearLayout.VERTICAL || panel.layoutParams == null) return null
            val id = (input.layoutParams as? RelativeLayout.LayoutParams)?.getRule(RelativeLayout.BELOW) ?: return null
            if (id <= 0) return null
            val quote = root.findViewById<View>(id) ?: return null
            if (quote.parent !== root || (quote.layoutParams as? RelativeLayout.LayoutParams)?.getRule(RelativeLayout.BELOW) != 0) return null
            return FooterMount(footer, scroll, root, quote, input, panel, methods, config, natural, detach, onList, resize)
        }
    }
}

internal inline fun safely(block: () -> Unit) {
    try { block() } catch (error: Throwable) { footerError(error) }
}

internal fun ViewGroup.findChild(match: (View) -> Boolean): View? {
    for (i in 0 until childCount) {
        val view = getChildAt(i)
        if (match(view)) return view
        if (view is ViewGroup) view.findChild(match)?.let { return it }
    }
    return null
}
