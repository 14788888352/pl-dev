package t.mma.hooks.items.floatingchat

import android.graphics.Color
import android.graphics.Outline
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import java.util.Collections
import java.util.WeakHashMap

/** Hardware-only shadows. All calls and saved View state belong to the main thread. */
internal object FloatingChatHeaderShadow {
    const val KEY = "floating_chat_header_shadow_strength"
    const val DEFAULT_STRENGTH = 50
    const val MIN_STRENGTH = 0
    const val MAX_STRENGTH = 100
    private const val MAX_ELEVATION_DP = 8f

    fun normalize(value: Int): Int = value.coerceIn(MIN_STRENGTH, MAX_STRENGTH)

    private class RoundedOutline : ViewOutlineProvider() {
        var radius = 0f
        var opacity = 0f
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height.coerceAtLeast(1), radius)
            outline.alpha = opacity
        }
    }
    private class State(view: View) {
        val elevation = view.elevation
        val provider = view.outlineProvider
        val clip = view.clipToOutline
        val ambient = if (Build.VERSION.SDK_INT >= 28) view.outlineAmbientShadowColor else Color.BLACK
        val spot = if (Build.VERSION.SDK_INT >= 28) view.outlineSpotShadowColor else Color.BLACK
        val outline = RoundedOutline()
        var width = -1
        var height = -1
    }
    private class OverflowState(parent: ViewGroup) {
        val clipChildren = parent.clipChildren
        val clipToPadding = parent.clipToPadding
        val owners: MutableSet<View> = Collections.newSetFromMap(WeakHashMap<View, Boolean>())
    }
    private val states = WeakHashMap<View, State>()
    private val overflow = WeakHashMap<ViewGroup, OverflowState>()

    fun apply(view: View, strength: Int, radiusPx: Float, clipToOutline: Boolean = true) {
        val state = states[view] ?: State(view).also { states[view] = it }
        val amount = normalize(strength) / MAX_STRENGTH.toFloat()
        val radius = radiusPx.coerceAtLeast(0f)
        var outlineChanged = false
        if (state.outline.radius != radius || state.outline.opacity != amount ||
            state.width != view.width || state.height != view.height) {
            state.outline.radius = radius
            state.outline.opacity = amount
            state.width = view.width
            state.height = view.height
            outlineChanged = true
        }
        if (view.outlineProvider !== state.outline) {
            view.outlineProvider = state.outline
            outlineChanged = true
        }
        val elevation = MAX_ELEVATION_DP * view.resources.displayMetrics.density * amount
        if (view.elevation != elevation) view.elevation = elevation
        if (view.clipToOutline != clipToOutline) view.clipToOutline = clipToOutline
        if (Build.VERSION.SDK_INT >= 28) {
            if (view.outlineAmbientShadowColor != Color.BLACK) view.outlineAmbientShadowColor = Color.BLACK
            if (view.outlineSpotShadowColor != Color.BLACK) view.outlineSpotShadowColor = Color.BLACK
        }
        if (outlineChanged) view.invalidateOutline()
    }

    /** Shared parents retain their first snapshot until every header owner is released. */
    fun allowOverflow(owner: View, parent: ViewGroup?, strength: Int) {
        if (normalize(strength) == 0) {
            releaseOverflow(owner)
            return
        }
        parent ?: return
        val state = overflow[parent] ?: OverflowState(parent).also { overflow[parent] = it }
        state.owners.add(owner)
        if (parent.clipChildren) parent.clipChildren = false
        if (parent.clipToPadding) parent.clipToPadding = false
    }
    fun releaseOverflow(owner: View) {
        if (overflow.isEmpty()) return
        val iterator = overflow.entries.iterator()
        while (iterator.hasNext()) {
            val (parent, state) = iterator.next()
            state.owners.remove(owner)
            if (state.owners.isNotEmpty()) continue
            restoreSafely { parent.clipChildren = state.clipChildren }
            restoreSafely { parent.clipToPadding = state.clipToPadding }
            iterator.remove()
        }
    }
    fun restore(view: View) {
        val state = states.remove(view) ?: return
        restoreSafely { view.elevation = state.elevation }
        restoreSafely { view.outlineProvider = state.provider }
        restoreSafely { view.clipToOutline = state.clip }
        if (Build.VERSION.SDK_INT >= 28) {
            restoreSafely { view.outlineAmbientShadowColor = state.ambient }
            restoreSafely { view.outlineSpotShadowColor = state.spot }
        }
        restoreSafely { view.invalidateOutline() }
    }
    private fun restoreSafely(action: () -> Unit) {
        try { action() } catch (error: Throwable) {
            try { t.mma.utils.HLog.e("[Hchat:悬浮标题栏] 恢复阴影状态失败", error) } catch (_: Throwable) { }
        }
    }
}
