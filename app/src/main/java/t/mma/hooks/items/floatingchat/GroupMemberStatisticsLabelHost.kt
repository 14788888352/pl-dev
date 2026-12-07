package t.mma.hooks.items.floatingchat

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/** Only repairs the owned label; no tree scan, listener, callback or data read. */
internal object GroupMemberStatisticsLabelHost {
    fun needsRecovery(header: ViewGroup, label: View): Boolean =
        label.parent !== header || label.visibility != View.VISIBLE || label.alpha != 1f

    fun ensure(header: ViewGroup, label: View) {
        if (label.parent !== header) {
            (label.parent as? ViewGroup)?.removeView(label)
            header.addView(label, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        }
        if (label.alpha != 1f) label.alpha = 1f
        if (label.visibility != View.VISIBLE) label.visibility = View.VISIBLE
    }
}
