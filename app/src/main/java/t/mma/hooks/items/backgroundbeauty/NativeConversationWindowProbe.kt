package t.mma.hooks.items.backgroundbeauty

import android.app.Activity
import android.graphics.Rect
import android.os.Build
import android.view.View
import android.view.ViewGroup
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.ref.WeakReference
import java.util.ArrayDeque
import java.util.WeakHashMap

/** Read-only, bounded evidence for the native secondary-conversation window. */
internal class NativeConversationWindowProbe(
    private val accepts: (Activity) -> Boolean,
    private val ownership: (Activity) -> String
) {
    private class State {
        val recorded = LinkedHashSet<String>()
        val pending = LinkedHashSet<String>()
        var task: Runnable? = null
    }
    private val states = WeakHashMap<Activity, State>()
    private var closed = false

    // Main-thread lifecycle only: resume/focus coalesce, each reason occurs once,
    // and the three admitted reasons bound all work for this Activity instance.
    fun schedule(activity: Activity, reason: String) {
        if (closed || !accepts(activity) || activity.isFinishing || activity.isDestroyed ||
            reason !in setOf("visible", "close", "return")) return
        val state = states.getOrPut(activity) { State() }
        if (reason in state.recorded || reason in state.pending ||
            state.recorded.size + state.pending.size >= 3) return
        state.pending.add(reason)
        if (state.task != null) return
        val reference = WeakReference(activity)
        val task = Runnable {
            val host = reference.get() ?: return@Runnable
            if (closed || states[host] !== state) return@Runnable
            state.task = null
            if (host.isFinishing || host.isDestroyed || !accepts(host)) return@Runnable
            val reasons = state.pending.joinToString("+")
            state.recorded.addAll(state.pending)
            state.pending.clear()
            runCatching { capture(host, reasons) }
                .onFailure { HLog.e("[Hchat:NativeConversationWindow] snapshot failed", it) }
        }
        state.task = task
        activity.window.decorView.postOnAnimation(task)
    }

    private fun capture(activity: Activity, reasons: String) {
        val window = activity.window
        val decor = window.decorView
        val insets = decor.rootWindowInsets
        val insetInfo = if (insets == null) "missing" else {
            val top = if (Build.VERSION.SDK_INT >= 30) {
                insets.getInsets(android.view.WindowInsets.Type.statusBars()).top
            } else insets.systemWindowInsetTop
            "statusTop=$top,consumed=${insets.isConsumed}"
        }
        val id = Integer.toHexString(System.identityHashCode(activity))
        HLog.i("[Hchat:NativeConversationWindow] instance=$id phase=$reasons " +
            "activity=${activity.javaClass.name} sdk=${Build.VERSION.SDK_INT} " +
            "systemUi=${decor.systemUiVisibility} flags=${window.attributes.flags} " +
            "statusColor=${window.statusBarColor} navigationColor=${window.navigationBarColor} " +
            "insets=$insetInfo ${ownership(activity)}")
        val location = IntArray(2)
        fun describe(view: View, role: String) {
            view.getLocationOnScreen(location)
            val lp = view.layoutParams
            val margins = (lp as? ViewGroup.MarginLayoutParams)?.let {
                "${it.leftMargin},${it.topMargin},${it.rightMargin},${it.bottomMargin}"
            } ?: "none"
            val padding = Rect()
            val backgroundPadding = view.background?.getPadding(padding) == true
            val overlay = if (view.javaClass.name.contains("ActionBarOverlayLayout")) {
                KavaReflector.findMethodRecursive(view.javaClass, "isInOverlayMode")?.let {
                    KavaReflector.invoke(it, view)
                }
            } else null
            HLog.i("[Hchat:NativeConversationWindow] instance=$id role=$role " +
                "type=${view.javaClass.name} parent=${view.parent?.javaClass?.name} " +
                "screen=${location[0]},${location[1]} bounds=${view.left},${view.top},${view.right},${view.bottom} " +
                "measured=${view.measuredWidth},${view.measuredHeight} " +
                "padding=${view.paddingLeft},${view.paddingTop},${view.paddingRight},${view.paddingBottom} " +
                "minimum=${view.minimumWidth},${view.minimumHeight} margins=$margins " +
                "translation=${view.translationX},${view.translationY} fits=${view.fitsSystemWindows} " +
                "visibility=${view.visibility} shown=${view.isShown} overlay=$overlay " +
                "background=${view.background?.javaClass?.name} " +
                "drawablePadding=$backgroundPadding:${padding.left},${padding.top},${padding.right},${padding.bottom}")
        }
        // Locate android.R.id.content inside the SAME bounded scan; Activity.findViewById
        // and chatBackgroundHost could otherwise walk rows outside this evidence budget.
        // Reserve twelve nodes for the discovered content's actual parent chain.
        val examined = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<View, Boolean>())
        val described = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<View, Boolean>())
        val queue = ArrayDeque<View>()
        queue.add(decor)
        var content: View? = null
        var visited = 0
        var capped = false
        while (queue.isNotEmpty() && visited < 68) {
            val view = queue.removeFirst()
            if (examined.add(view)) visited++
            if (view.id == android.R.id.content) content = view
            val name = view.javaClass.name
            if (view === decor || name.contains("ActionBarOverlayLayout") ||
                name.contains("ActionBarContainer") || name.contains("Toolbar") ||
                name.contains("FitSystemWindowLayoutView") ||
                name == "com.tencent.mm.ui.tools.TestTimeForChatting") {
                if (described.add(view)) describe(view, "window-chrome")
            }
            // Never inspect conversation rows or chat messages, even in this one-shot probe.
            if (view is android.widget.AbsListView || name.contains("RecyclerView") ||
                name == "com.tencent.mm.ui.tools.TestTimeForChatting") continue
            if (view is ViewGroup) {
                val remaining = (68 - visited - queue.size).coerceAtLeast(0)
                val admitted = minOf(view.childCount, remaining)
                if (admitted < view.childCount) capped = true
                for (index in 0 until admitted) queue.addLast(view.getChildAt(index))
            }
        }
        var ancestor: View? = content
        var chainLength = 0
        while (ancestor != null && chainLength++ < 12) {
            val current = ancestor
            examined.add(current)
            if (described.add(current)) describe(current, "content-parent")
            ancestor = current.parent as? View
        }
        HLog.i("[Hchat:NativeConversationWindow] instance=$id scanned=${examined.size} " +
            "contentFound=${content != null} capped=${capped || queue.isNotEmpty()}")
    }

    fun forget(activity: Activity) {
        states.remove(activity)?.task?.let { activity.window.decorView.removeCallbacks(it) }
    }

    fun close() {
        if (closed) return
        closed = true
        states.keys.toList().forEach(::forget)
        states.clear()
    }
}
