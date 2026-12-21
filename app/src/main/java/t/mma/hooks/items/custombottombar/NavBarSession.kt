// Adapted from WeKit e09e52aa (1970), GPL-3.0.
package t.mma.hooks.items.custombottombar
import t.mma.utils.KavaReflector
import java.lang.reflect.Modifier as JavaModifier

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Icon
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.core.view.isVisible

private const val TAB_ICON_VIEW_CLASS = "com.tencent.mm.ui.TabIconView"
private const val FROSTED_CONTENT_VIEW_CLASS = "com.tencent.mm.ui.FrostedContentView"

data class WechatTabIcons(
    val outlined: ImageBitmap,
    val filled: ImageBitmap,
    val activeColor: Color,
    val inactiveColor: Color,
)

/** Rest geometry of the visible bar items in window pixels, ignoring the editor's lift. */
@Stable
data class BarLayout(
    val left: Float,
    val top: Float,
    val height: Float,
    val step: Float,
    val count: Int,
) {
    val right: Float get() = left + step * count
}

/** One logical tab inside WeChat's LauncherUIBottomTabView (layout by5 / by6). */
class NativeTab(val index: Int, val container: View) {
    val icon: View = (container as ViewGroup).descendants.first { it.javaClass.name == TAB_ICON_VIEW_CLASS }
    val iconBox = icon.parent as RelativeLayout
    val unread: View = iconBox.children.first { it is TextView }
    val dot: View = iconBox.children.first { it is ImageView && it !== icon }
    val label = (iconBox.parent as ViewGroup).children.first { it is TextView } as TextView

    private val fields = KavaReflector.declaredFields(icon.javaClass).filterNot { JavaModifier.isStatic(it.modifiers) }
    private val alphaField = fields.singleOrNull { it.type == Integer.TYPE }
    val focusAlpha = mutableIntStateOf(KavaReflector.readField(alphaField, icon) as? Int ?: 0)
    var materialHost: ComposeView? = null
    private val setFocusAlpha = KavaReflector.findMethodRecursive(icon.javaClass, "setFocusAlpha", Integer.TYPE)
    private val initialVisibility = listOf(container, icon, iconBox, label).associateWith { it.visibility }
    private val unreadAlpha = unread.alpha
    private val dotAlpha = dot.alpha

    fun restore() {
        initialVisibility.forEach { (view, visibility) -> view.visibility = visibility }
        unread.alpha = unreadAlpha
        dot.alpha = dotAlpha
        materialHost = null
    }
    fun applyFocus(fraction: Float, activeColor: Int, inactiveColor: Int) {
        KavaReflector.invoke(setFocusAlpha, icon, (fraction * 255).toInt())
        label.setTextColor(lerpArgb(inactiveColor, activeColor, fraction))
    }

    fun readIcons(): WechatTabIcons {
        // TabIconView draws three host-loaded Bitmaps itself; ImageView.drawable is empty.
        // Its sole declared int is the focus alpha (0 = outlined, 255 = filled). Render
        // through the host's onDraw so resource decoding and native Paint colors stay intact.

        val bitmaps = fields.filter { it.type == Bitmap::class.java }
            .mapNotNull { KavaReflector.readField(it, icon) as? Bitmap }
        val width = bitmaps.maxOf { it.width }
        val height = bitmaps.maxOf { it.height }

        val focusAlpha = requireNotNull(alphaField)
        val originalAlpha = KavaReflector.readField(focusAlpha, icon) as Int
        val draw = requireNotNull(KavaReflector.findMethodRecursive(icon.javaClass, "onDraw", Canvas::class.java))
        fun render(alpha: Int): ImageBitmap {
            check(KavaReflector.writeField(focusAlpha, icon, alpha))
            val bitmap = createBitmap(width, height)
            KavaReflector.invokeOrThrow(draw, icon, Canvas(bitmap))
            return bitmap.asImageBitmap()
        }
        return try {
            val outlined = render(0)
            // At focus alpha 0, onDraw leaves the active Paint transparent and the
            // inactive Paint opaque. Read their filters instead of resource IDs or
            // anti-aliased bitmap pixels, so the colors exactly match WeChat.
            // Read them before rendering the filled state, which makes both Paints opaque.

            val paints = fields.filter { it.type == Paint::class.java }
                .mapNotNull { KavaReflector.readField(it, icon) as? Paint }
            val activeColor = filterColor(paints.single { it.alpha == 0 })
            val inactiveColor = filterColor(paints.single { it.alpha != 0 })
            WechatTabIcons(outlined, render(255), activeColor, inactiveColor)
        } finally {
            KavaReflector.writeField(focusAlpha, icon, originalAlpha)
        }
    }

    // Apply the filter to an opaque white swatch: ColorFilter exposes no public color getter.
    private fun filterColor(paint: Paint): Color {
        val swatch = createBitmap(1, 1)
        Canvas(swatch).drawPaint(Paint().apply {
            color = android.graphics.Color.WHITE
            colorFilter = paint.colorFilter
        })
        return Color(swatch[0, 0]).also { swatch.recycle() }
    }
}

internal val ViewGroup.currentItem: Int get() = KavaReflector.invokeMethod(this, "getCurrentItem") as? Int ?: 0

internal class NavBarSession(
    val runtime: CustomBottomBarRuntime,
    val activity: Activity,
    val mainTabUI: Any,
    val viewPager: ViewGroup,
    val tabsAdapter: Any,
    val bottomTab: ViewGroup,
) {

    private var destroyed = false
    private val lifecycleOwners = linkedMapOf<ComposeView, BottomBarComposeOwner>()
    private fun installOwner(view: ComposeView) {
        if (view in lifecycleOwners) return
        val owner = BottomBarComposeOwner()
        lifecycleOwners[view] = owner
        owner.install(view)
        owner.attach()
        owner.installComposition(view)
    }

    fun safely(action: () -> Unit) {
        try { action() } catch (error: Throwable) { runtime.logFailure("应用导航栏失败", error) }
    }

    val selectedPageIndexState = mutableIntStateOf(viewPager.currentItem)
    val scrollOffsetState = mutableFloatStateOf(0f)

    // Target page as soon as it's decided: immediately on a tab tap, and at the
    // half-way crossing during a finger swipe. Drives the discrete spring so a tap
    // still bulges + slides the pill instead of teleporting.
    val targetPageIndexState = mutableIntStateOf(viewPager.currentItem)

    val reorder = NavBarReorderState()

    var customBarLayout by mutableStateOf<BarLayout?>(null)
    private var nativeBarLayout by mutableStateOf<BarLayout?>(null)

    var editor by mutableStateOf<NavBarEditor?>(null)
        private set

    private val nativeRow = bottomTab.children.first { it is LinearLayout } as LinearLayout
    val nativeTabs: Map<Int, NativeTab> = nativeRow.children.associate { container ->
        val index = container.tag as Int
        index to NativeTab(index, container)
    }

    // WeChat's own tab listener (q8) with its double-tap state machine and the LiveData
    // event it fires. Double-tapping the Chat tab makes it fire WeChat's "scroll to next
    // unread conversation" event, which MainUI already observes. Replaying two rapid
    // clicks reproduces that behaviour without resolving the obfuscated event class.

    private val nativeTabClickListener = KavaReflector.declaredFields(bottomTab.javaClass)
        .firstOrNull { it.type == View.OnClickListener::class.java }
        ?.let { KavaReflector.readField(it, bottomTab) as? View.OnClickListener }

    fun forwardDoubleTap(probe: View) = safely {
        if (nativeTabClickListener == null) navigateToTab(TAB_HOME)
        else repeat(2) { nativeTabClickListener.onClick(probe) }
    }

    private val methodOnTabClick = requireNotNull(KavaReflector.findMethodRecursive(tabsAdapter.javaClass, "onTabClick", Integer.TYPE))

    @Suppress("UNCHECKED_CAST")
    private val fragmentCache = KavaReflector.declaredFields(mainTabUI.javaClass)
        .filter { it.type == HashMap::class.java && !JavaModifier.isStatic(it.modifiers) }
        .mapNotNull { KavaReflector.readField(it, mainTabUI) as? HashMap<Int, Any> }
        .first { cache -> cache.isEmpty() || cache.values.any { KavaReflector.findMethodRecursive(it.javaClass, "getView") != null } }

    @Suppress("UNCHECKED_CAST")
    private val fragments = KavaReflector.readField(tabsAdapter, "mFragments") as? ArrayList<Any?>
    private val savedStates = KavaReflector.readField(tabsAdapter, "mSavedState") as? ArrayList<*>
    val supportsMapping: Boolean get() = fragments != null && savedStates != null

    val touchState = FloatingBottomBarTouchState(this)
    val composeBar = ComposeView(activity).apply {
        tag = touchState
        setContent { NavigationTheme { NavBarCustomBar(this@NavBarSession) } }
    }
    private val frostedMethod = runtime.frostedMethod
    private val originalChildren = nativeRow.children.toList()
    private val originalBarVisibility = bottomTab.visibility
    private val originalRowVisibility = nativeRow.visibility
    private val originalTranslation = bottomTab.translationY
    private var restoreClipping: (() -> Unit)? = null
    private var pendingFrosted = false

    val nativeIcons: Map<Int, WechatTabIcons>? by lazy(LazyThreadSafetyMode.NONE) {
        runCatching { nativeTabs.mapValues { it.value.readIcons() } }
            .onFailure { runtime.logFailure("读取微信图标失败，使用矢量图标", it) }.getOrNull()
    }

    val barLayout: BarLayout?
        get() = when (runtime.config.style) {
            NavBarStyle.NATIVE -> nativeBarLayout
            NavBarStyle.DOCKED, NavBarStyle.FLOATING, NavBarStyle.LIQUID_GLASS -> customBarLayout
            NavBarStyle.HIDDEN -> null
        }

    /** The view that must stay sharp and clickable-looking above the editor veil. */
    val barView: View?
        get() = when (runtime.config.style) {
            NavBarStyle.NATIVE, NavBarStyle.DOCKED -> bottomTab
            NavBarStyle.FLOATING, NavBarStyle.LIQUID_GLASS -> composeBar
            NavBarStyle.HIDDEN -> null
        }

    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        if (!destroyed) safely {
            updateNativeBarLayout()
            if (pendingFrosted && bottomTab.height > 0) refreshFrosted(true)
        }
    }

    init {
        require(nativeTabs.keys == NAV_TABS.indices.toSet())
        nativeTabs.values.forEach { runtime.registerFocusAlpha(it.icon, it.focusAlpha) }
        bottomTab.addOnLayoutChangeListener(layoutListener)
        nativeRow.addOnLayoutChangeListener(layoutListener)
    }

    fun navigateToTab(tab: Int) {

        if (tab in runtime.pagerTabs) safely { KavaReflector.invokeOrThrow(methodOnTabClick, tabsAdapter, tab) }
    }

    fun openEditor() {
        if (editor != null || destroyed) return
        val panel = NavBarEditor(this)
        editor = panel
        try { panel.show() } catch (error: Throwable) {
            panel.removeNow()
            throw error
        }
    }

    fun onEditorRemoved() {
        editor = null
        if (!destroyed) runtime.onEditorRemoved()
    }

    /** Current editor lift of the bar, in pixels (negative is up). */
    var barLift = 0f
        private set

    fun setBarLift(px: Float) {
        barLift = px
        val style = runtime.config.style
        // The docked bar lives inside the native container, so both move with it.
        bottomTab.translationY = if (style == NavBarStyle.NATIVE || style == NavBarStyle.DOCKED) px else 0f
        composeBar.translationY = if (style.isFloating) px else 0f
    }

    fun applyConfig(old: NavBarConfig?, new: NavBarConfig) {
        mountStyle(new.style)
        updateChatVisibility()
        applyNativeTabs(new)
        val native = new.style == NavBarStyle.NATIVE
        if (old == null || (old.style == NavBarStyle.NATIVE) != native) refreshFrosted(native)
        updateNativeBarLayout()
    }

    // Keep the native container and its insets under host control. Only the injected
    // floating sibling can overlap a chatting fragment during the page transition.
    fun updateChatVisibility() {
        if (!destroyed) composeBar.visibility =
            if (runtime.config.style.isFloating && runtime.chatVisible) View.INVISIBLE else View.VISIBLE
    }

    private fun mountStyle(style: NavBarStyle) {

        if (style.usesComposeBar) installOwner(composeBar)
        if (!style.isFloating) {
            restoreClipping?.invoke()
            restoreClipping = null
        }
        val docked = style == NavBarStyle.DOCKED
        bottomTab.visibility = if (style == NavBarStyle.NATIVE || docked) View.VISIBLE else View.GONE
        // The docked bar takes the native tabs' place inside their own container, so it
        // inherits WeChat's insets and Recent-page hide animation. For every other non-native
        // style the tabs are hidden too: WeChat makes its container visible again on some
        // paths (e.g. returning to LauncherUI), which must not reveal the native tabs.
        nativeRow.visibility = if (style == NavBarStyle.NATIVE) View.VISIBLE else View.GONE
        when {
            docked -> attachDockedBar()
            style.isFloating -> attachFloatingBar()
            else -> (composeBar.parent as? ViewGroup)?.removeView(composeBar)
        }
    }

    private fun attachDockedBar() {
        if (composeBar.parent === bottomTab) return
        (composeBar.parent as? ViewGroup)?.removeView(composeBar)
        composeBar.z = 0f
        bottomTab.addView(
            composeBar,
            RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.MATCH_PARENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
    }

    private fun attachFloatingBar() {
        // HomeSidePanel moves the pager and its siblings into contentWrapper.
        // Follow that current parent; reusing the doOnCreate parent would fight
        // absorbStrayChildren(), repeatedly detaching the bar and its gesture state.
        val contentParent = viewPager.parent as ViewGroup
        if (composeBar.parent === contentParent) return
        (composeBar.parent as? ViewGroup)?.removeView(composeBar)

        restoreClipping?.invoke()
        val clip = contentParent.clipChildren
        val padding = contentParent.clipToPadding
        restoreClipping = {
            contentParent.clipChildren = clip
            contentParent.clipToPadding = padding
        }
        contentParent.clipChildren = false
        contentParent.clipToPadding = false
        composeBar.clipChildren = false
        composeBar.clipToPadding = false
        // Prepare the sampled RenderNodes before the pager's real traversal so its
        // SurfaceView position wins. Z ordering still paints/hit-tests the bar on top.
        composeBar.z = viewPager.z + 1f
        contentParent.addView(
            composeBar,
            contentParent.indexOfChild(viewPager),
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM,
            ),
        )
    }

    private fun refreshFrosted(enabled: Boolean) {
        // Pages only re-run FrostedContentView.a(...) with their current enabled flag, so
        // turning the native blur back on must be pushed explicitly once the bar has a size.

        if (frostedMethod == null) return
        pendingFrosted = enabled && bottomTab.height == 0 && !destroyed
        if (pendingFrosted) return
        viewPager.children.filter { it.javaClass.name == FROSTED_CONTENT_VIEW_CLASS }.forEach { view ->
            if (frostedMethod.parameterTypes.size == 3) {
                KavaReflector.invoke(frostedMethod, view, enabled, bottomTab.height, bottomTab.translationY)
            } else {
                KavaReflector.invoke(frostedMethod, view, enabled, bottomTab.height)
            }
        }
    }

    private fun applyNativeTabs(config: NavBarConfig) {
        config.order.forEachIndexed { position, tab ->
            val container = nativeTabs.getValue(tab).container
            if (nativeRow.getChildAt(position) !== container) {
                val params = container.layoutParams
                nativeRow.removeView(container)
                nativeRow.addView(container, position, params)
            }
        }
        val material = config.style == NavBarStyle.NATIVE && config.iconStyle == NavIconStyle.MATERIAL
        nativeTabs.values.forEach { tab ->
            tab.container.visibility = if (tab.index in config.enabledTabs) View.VISIBLE else View.GONE
            tab.iconBox.visibility = if (config.labelMode.showsIcon) View.VISIBLE else View.GONE
            tab.label.visibility = if (config.labelMode.showsText) View.VISIBLE else View.GONE
            tab.icon.visibility = if (material) View.INVISIBLE else View.VISIBLE
            if (material && tab.materialHost == null) tab.materialHost = createMaterialHost(tab)
            tab.materialHost?.visibility = if (material) View.VISIBLE else View.GONE
            // WeChat toggles badge visibility itself from many paths (counters, newtips,
            // text points); alpha is never touched by the host, so it hides all of them.
            val badgeAlpha = if (config.showsBadge(tab.index)) 1f else 0f
            tab.unread.alpha = badgeAlpha
            tab.dot.alpha = badgeAlpha
        }
        // A reordered bar breaks WeChat's own logical-neighbour color interpolation.
        syncNativeFocus(viewPager.currentItem, 0f)
    }

    private fun createMaterialHost(tab: NativeTab): ComposeView {
        val icons = nativeIcons?.get(tab.index)
        val item = navTab(tab.index)
        val host = ComposeView(activity).apply {
            installOwner(this)
            setContent {
                val focus by tab.focusAlpha
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val fraction = focus / 255f
                    Icon(
                        item.outlined,
                        contentDescription = null,
                        tint = icons?.inactiveColor ?: Color(0xFF808080),
                        modifier = Modifier
                            .fillMaxSize(0.86f)
                            .graphicsLayer { alpha = 1f - fraction },
                    )
                    Icon(
                        item.filled,
                        contentDescription = null,
                        tint = icons?.activeColor ?: Color(0xFF07C160),
                        modifier = Modifier
                            .fillMaxSize(0.86f)
                            .graphicsLayer { alpha = fraction },
                    )
                }
            }
        }
        val params = RelativeLayout.LayoutParams(tab.icon.layoutParams.width, tab.icon.layoutParams.height)
            .apply { addRule(RelativeLayout.CENTER_IN_PARENT) }
        // Directly above the icon, below the unread counter and the dot.
        tab.iconBox.addView(host, tab.iconBox.indexOfChild(tab.icon) + 1, params)
        return host
    }

    /** Re-applies WeChat's page-scroll highlight between pager neighbours, not logical ones. */
    fun syncNativeFocus(pagerPosition: Int, offset: Float) {
        if (runtime.config.style != NavBarStyle.NATIVE) return
        val pagerTabs = runtime.pagerTabs
        val icons = nativeIcons ?: return
        val current = pagerTabs.getOrNull(pagerPosition) ?: return
        val next = pagerTabs.getOrNull(pagerPosition + 1)
        nativeTabs.values.forEach { tab ->
            val fraction = when (tab.index) {
                current -> 1f - offset
                next -> offset
                else -> 0f
            }
            val colors = icons.getValue(tab.index)
            tab.applyFocus(fraction, colors.activeColor.toArgb(), colors.inactiveColor.toArgb())
        }
    }

    private fun updateNativeBarLayout() {
        val first = nativeRow.children.firstOrNull { it.isVisible && it.width > 0 }
        if (first == null) {
            nativeBarLayout = null
            return
        }
        val location = IntArray(2)
        nativeRow.getLocationInWindow(location)
        nativeBarLayout = BarLayout(
            left = location[0] + first.left.toFloat(),
            top = location[1] + first.top - bottomTab.translationY,
            height = first.height.toFloat(),
            step = first.width.toFloat(),
            count = nativeRow.children.count { it.isVisible },
        )
    }

    // ---------- live page set ----------

    fun fragmentTab(fragment: Any): Int? = fragmentCache.entries.firstOrNull { it.value === fragment }?.key

    private fun fallbackTab(oldTabs: List<Int>, newTabs: List<Int>, position: Int): Int? {
        if (newTabs.isEmpty()) return null
        val current = oldTabs.getOrNull(position) ?: return newTabs.firstOrNull()
        if (current in newTabs) return null
        return oldTabs.take(position).asReversed().firstOrNull { it in newTabs }
            ?: oldTabs.drop(position + 1).firstOrNull { it in newTabs }
            ?: newTabs.firstOrNull()
    }

    fun switchAwayFrom(oldTabs: List<Int>, newTabs: List<Int>) {
        val position = viewPager.currentItem
        val fallback = fallbackTab(oldTabs, newTabs, position) ?: return
        runtime.changeTab(mainTabUI, fallback)
    }

    /**
     * Rebuilds FragmentStatePagerAdapter's position-indexed bookkeeping for [runtime.pagerTabs].
     *
     * Hidden pages keep their fragment added (only its view is GONE), so showing them again
     * reuses the live instance instead of re-adding a removed fragment or restoring saved
     * state into a shifted position.
     */

    fun syncPager() {
        val tabs = runtime.pagerTabs
        val fragments = requireNotNull(this.fragments)
        val savedStates = requireNotNull(this.savedStates)
        fragments.clear()
        tabs.forEach { tab -> fragments += fragmentCache[tab]?.takeIf(::isFragmentAdded) }
        savedStates.clear()
        fragmentCache.forEach { (tab, fragment) ->
            fragmentView(fragment)?.visibility = if (tab in tabs) View.VISIBLE else View.GONE
        }

        KavaReflector.invokeOrThrow(KavaReflector.findMethodRecursive(tabsAdapter.javaClass, "notifyDataSetChanged"), tabsAdapter)
        val index = viewPager.currentItem.coerceIn(tabs.indices)
        selectedPageIndexState.intValue = index
        targetPageIndexState.intValue = index
        scrollOffsetState.floatValue = 0f
    }

    private fun isFragmentAdded(fragment: Any): Boolean = KavaReflector.invokeMethod(fragment, "isAdded") == true
    fun fragmentView(fragment: Any): View? = KavaReflector.invokeMethod(fragment, "getView") as? View

    fun destroy() {
        if (destroyed) return
        destroyed = true
        touchState.clear()
        safely { editor?.removeNow() }
        safely { bottomTab.removeOnLayoutChangeListener(layoutListener) }
        safely { nativeRow.removeOnLayoutChangeListener(layoutListener) }
        lifecycleOwners.forEach { (view, owner) ->
            safely { view.disposeComposition() }
            safely { (view.parent as? ViewGroup)?.removeView(view) }
            safely { owner.clear(view) }
            safely { owner.destroy() }
        }
        lifecycleOwners.clear()
        safely { restoreClipping?.invoke() }
        restoreClipping = null
        safely { bottomTab.translationY = originalTranslation }
        safely { bottomTab.visibility = originalBarVisibility }
        safely { nativeRow.visibility = originalRowVisibility }
        originalChildren.forEachIndexed { index, child -> safely {
            if (child.parent === nativeRow && child !== nativeRow.getChildAt(index)) {
                val params = child.layoutParams
                nativeRow.removeView(child)
                nativeRow.addView(child, index, params)
            }
        } }
        nativeTabs.values.forEach { tab ->
            runtime.unregisterFocusAlpha(tab.icon)
            safely { tab.restore() }
        }
        safely { refreshFrosted(true) }
    }
}

private fun lerpArgb(start: Int, stop: Int, fraction: Float): Int {
    val f = fraction.coerceIn(0f, 1f)
    fun channel(shift: Int): Int {
        val a = (start shr shift) and 0xFF
        val b = (stop shr shift) and 0xFF
        return (a + (b - a) * f).toInt() and 0xFF
    }
    return (channel(24) shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}
