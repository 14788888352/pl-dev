package t.mma.hooks.items.hchatextra

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import t.mma.utils.RuntimeLogStore
import t.mma.utils.HLog
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Read-only, finite sampling at the existing message-details binder, never a global View hook. */
internal object MessageMediaGeometryProbe {
    private var remaining = 12
    private class Sample(val message: WeakReference<Any>, val token: Any = Any())
    private val samples = WeakHashMap<View, Sample>()
    private var reported = false

    fun capture(root: View, image: Boolean, nativeMessage: Any?) {
        if (Looper.myLooper() != Looper.getMainLooper()) return
        try {
            if (!RuntimeLogStore.isEnabled(root.context)) return
            if (!image || nativeMessage == null) { samples.remove(root); return }
            if (samples[root]?.message?.get() === nativeMessage) return
            samples.remove(root)
            if (remaining <= 0) return
            remaining--
            val sample = Sample(WeakReference(nativeMessage))
            samples[root] = sample
            snapshot(root, "details-bind")
            val reference = WeakReference(root)
            root.postOnAnimation {
                try {
                    val current = reference.get() ?: return@postOnAnimation
                    if (samples[current]?.token !== sample.token) return@postOnAnimation
                    if (current.isAttachedToWindow && RuntimeLogStore.isEnabled(current.context)) {
                        snapshot(current, "next-frame")
                    }
                } catch (error: Throwable) { report(error) }
            }
        } catch (error: Throwable) { report(error) }
    }

    private fun report(error: Throwable) {
        if (reported) return
        reported = true
        try { HLog.e("媒体几何采样失败", error) } catch (_: Throwable) { }
    }

    private fun snapshot(root: View, phase: String) {
        val queue = java.util.ArrayDeque<Pair<View, Int>>()
        queue.add(root to 0)
        var count = 0
        val output = StringBuilder("[Hchat:MediaGeometry] row=${System.identityHashCode(root)} phase=$phase")
        while (queue.isNotEmpty() && count < 24) {
            val (view, parent) = queue.removeFirst()
            val index = ++count
            val params = view.layoutParams
            output.append("\n#").append(index).append(" parent=").append(parent)
                .append(" class=").append(view.javaClass.name)
                .append(" bounds=").append(view.left).append(',').append(view.top).append(',')
                .append(view.right).append(',').append(view.bottom)
                .append(" measured=").append(view.measuredWidth).append('x').append(view.measuredHeight)
                .append(" scale=").append(view.scaleX).append(',').append(view.scaleY)
                .append(" translation=").append(view.translationX).append(',').append(view.translationY)
                .append(" padding=").append(view.paddingLeft).append(',').append(view.paddingTop)
                .append(',').append(view.paddingRight).append(',').append(view.paddingBottom)
                .append(" min=").append(view.minimumWidth).append(',').append(view.minimumHeight)
                .append(" lp=").append(params?.javaClass?.name).append('@')
                .append(System.identityHashCode(params)).append(':').append(params?.width).append('x').append(params?.height)
            if (params is ViewGroup.MarginLayoutParams) {
                output.append(" margins=").append(params.leftMargin).append(',').append(params.topMargin)
                    .append(',').append(params.rightMargin).append(',').append(params.bottomMargin)
                    .append(" relative=").append(params.marginStart).append(',').append(params.marginEnd)
            }
            if (params is LinearLayout.LayoutParams) {
                output.append(" weight=").append(params.weight).append(" gravity=").append(params.gravity)
            }
            val background = view.background
            output.append(" bg=").append(background?.javaClass?.name)
                .append(':').append(background?.intrinsicWidth).append('x').append(background?.intrinsicHeight)
            if (view is ImageView) {
                val drawable = view.drawable
                output.append(" image=").append(drawable?.javaClass?.name)
                    .append(':').append(drawable?.intrinsicWidth).append('x').append(drawable?.intrinsicHeight)
                    .append(" scaleType=").append(view.scaleType)
                    .append(" matrix=").append(view.imageMatrix.toShortString())
            }
            if (view is ViewGroup) {
                val capacity = (24 - count - queue.size).coerceAtLeast(0)
                for (child in 0 until minOf(view.childCount, capacity)) {
                    queue.add(view.getChildAt(child) to index)
                }
            }
        }
        RuntimeLogStore.log("D", output.toString())
    }
}
