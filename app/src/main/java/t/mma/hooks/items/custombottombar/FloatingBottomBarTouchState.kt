package t.mma.hooks.items.custombottombar

import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import java.lang.ref.WeakReference

/** A managed bar must never fall back to guessing a slot from its width or a translated label. */
internal class FloatingBottomBarTouchState(session: NavBarSession) {
    private val owner = WeakReference(session)
    var homeBadge: LayoutCoordinates? = null

    class Hit(val screen: RectF, val nativeView: View? = null)

    fun clear() {
        homeBadge = null
        owner.clear()
    }

    fun hit(x: Float, y: Float): Hit? {
        val session = owner.get() ?: return null
        val runtime = session.runtime
        val config = runtime.config
        if (!runtime.enabled || runtime.chatVisible || session.editor != null || runtime.recentPageHiddenState.value ||
            TAB_HOME !in config.enabledTabs || !config.showsBadge(TAB_HOME)) return null
        val bar = session.barView ?: return null
        if (!bar.isAttachedToWindow || !bar.isShown || bar.alpha <= 0f) return null
        val screen = IntArray(2)
        if (config.style == NavBarStyle.NATIVE) {
            val tab = session.nativeTabs[TAB_HOME] ?: return null
            if (tab.container.alpha <= 0f || tab.iconBox.alpha <= 0f) return null
            val rect = Rect()
            bar.rootView.getLocationOnScreen(screen)
            for (view in listOf(tab.unread, tab.dot)) {
                if (!view.isShown || view.alpha <= 0f || !view.getGlobalVisibleRect(rect)) continue
                val bounds = RectF(rect).apply { offset(screen[0].toFloat(), screen[1].toFloat()) }
                if (bounds.contains(x, y)) return Hit(bounds, view)
            }
            return null
        }
        if (!config.style.usesComposeBar || runtime.unreadCountState.intValue <= 0 ||
            (config.style.isFloating && config.autoHide && runtime.barScrollHiddenState.value)) return null
        val view = session.composeBar
        if (!view.isShown || view.alpha <= 0f) return null
        val coords = homeBadge?.takeIf { it.isAttached } ?: return null
        val badge = coords.boundsInWindow()
        val window = IntArray(2)
        view.getLocationOnScreen(screen)
        view.getLocationInWindow(window)
        val bounds = RectF(badge.left, badge.top, badge.right, badge.bottom)
        bounds.offset((screen[0] - window[0]).toFloat(), (screen[1] - window[1]).toFloat())
        return if (bounds.contains(x, y)) Hit(bounds) else null
    }
}
