package t.mma.hooks.items.foldedheader

import android.app.Activity
import android.graphics.Rect
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.widget.AbsListView
import android.widget.LinearLayout
import android.widget.ListView
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.core.FeatureResourceScope
import t.mma.hooks.core.HookRegistry
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.ref.WeakReference
import java.lang.reflect.Member
import java.util.ArrayDeque
import java.util.WeakHashMap

/** Independent compatibility owner for the native folded-list title, not a floating chat bar. */
internal class FoldedHeaderRuntime(
    private val loader: ClassLoader,
    private val profile: FoldedHeaderHostProfile = FoldedHeaderHostProfile.WX_8078,
) {
    private val resources = FeatureResourceScope { HLog.e("$TAG release failed", it) }
    private val members = HashSet<Member>()
    private val bindings = WeakHashMap<Activity, Binding>()
    private val overlays = WeakHashMap<View, WeakReference<Binding>>()
    private val bars = WeakHashMap<View, WeakReference<Binding>>()
    private var closed = false
    private var installed = false

    fun install(): Boolean {
        if (closed) return false
        if (installed) return true
        // Resolve every required entry BEFORE installing or permitting a binding.
        val activity = KavaReflector.loadClass(ACTIVITY, loader) ?: return false
        val home = KavaReflector.loadClass("com.tencent.mm.ui.HomeUI", loader) ?: return false
        val overlay = KavaReflector.loadClass(OVERLAY, loader) ?: return false
        val create = KavaReflector.findMethodRecursive(activity, "onCreate", Bundle::class.java) ?: return false
        val resume = KavaReflector.findMethodRecursive(activity, "onResume") ?: return false
        val focus = KavaReflector.findMethodRecursive(activity, "onWindowFocusChanged", Boolean::class.javaPrimitiveType!!) ?: return false
        val destroy = KavaReflector.findMethodRecursive(activity, "onDestroy") ?: return false
        val homeWriter = KavaReflector.findDeclaredMethod(
            home, profile.homeWriterName ?: return false, Activity::class.java, View::class.java
        ) ?: return false
        val nativeInsets = KavaReflector.findDeclaredMethod(overlay, "fitSystemWindows", Rect::class.java) ?: return false
        val ready = hook(create, after = { p -> (p.thisObject as? Activity)?.let(::watch) }) &&
            hook(resume, after = { p -> (p.thisObject as? Activity)?.let(::watch) }) &&
            hook(focus, after = { p ->
                if (p.args.firstOrNull() == true) (p.thisObject as? Activity)?.let(::watch)
            }) &&
            hook(destroy, before = { p -> (p.thisObject as? Activity)?.takeIf(::accepts)?.let(::forget) }) &&
            hook(homeWriter, before = { p ->
                val host = p.args.getOrNull(0) as? Activity
                val bar = p.args.getOrNull(1) as? View
                if (host != null && accepts(host) && bar != null) {
                    val binding = bars[bar]?.get()?.takeIf { it.belongsTo(host) }
                    if (binding != null) {
                        val position = IntArray(2).also(bar::getLocationOnScreen)
                        // s() itself has NO SDK/config gate, and writes only at Y=0.
                        if (position[1] == 0) binding.nativeWrite()
                    }
                }
            }) &&
            hook(nativeInsets, before = { p ->
                // A new native fit pass has precedence even for incoming top=0.
                // Relinquish the old snapshot rather than replaying a historical inset
                // after a native zero-inset policy (including a no-setter fit pass).
                (p.thisObject as? View)?.let { v -> overlays[v]?.get()?.nativeWrite() }
            })
        if (!ready) { close(); return false }
        installed = true
        return true
    }

    private fun accepts(activity: Activity): Boolean = activity.javaClass.name == ACTIVITY

    private fun hook(member: Member, before: (XC_MethodHook.MethodHookParam) -> Unit = {},
                     after: (XC_MethodHook.MethodHookParam) -> Unit = {}): Boolean {
        if (!members.add(member)) return true
        return try {
            val handle = HookRegistry.get().hook(member, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!closed) runCatching { before(param) }.onFailure { HLog.e("$TAG before failed", it) }
                }
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!closed) runCatching { after(param) }.onFailure { HLog.e("$TAG after failed", it) }
                }
            })
            resources.register { HookRegistry.get().unhook(handle) }
            true
        } catch (error: Throwable) {
            members.remove(member)
            HLog.e("$TAG hook failed", error)
            false
        }
    }

    fun watch(activity: Activity) {
        if (closed || !installed || !accepts(activity) || activity.isFinishing || activity.isDestroyed) return
        val decor = activity.window.decorView
        val current = bindings[activity]
        if (current != null && current.root.get() === decor && current.isActive()) return
        current?.close()
        val observer = decor.viewTreeObserver
        if (!observer.isAlive) return
        Binding(activity, decor, observer).also {
            bindings[activity] = it
            observer.addOnPreDrawListener(it.preDraw)
        }
    }

    fun forget(activity: Activity) { bindings.remove(activity)?.close() }

    fun close() {
        if (closed) return
        closed = true
        bindings.values.toList().forEach { it.close() }
        bindings.clear()
        overlays.clear()
        bars.clear()
        resources.close()
        members.clear()
    }

    private inner class Binding(activity: Activity, decor: View, tree: ViewTreeObserver) {
        val root = WeakReference(decor)
        val observer = WeakReference(tree)
        private val host = WeakReference(activity)
        private var bar = WeakReference<View>(null)
        private var parent = WeakReference<ViewGroup>(null)
        private var list = WeakReference<View>(null)
        private var ownerParams: ViewGroup.MarginLayoutParams? = null
        private val owner = FoldedHeaderMarginOwner()
        private val listOwner = FoldedListTopOwner()
        private var listParams: ViewGroup.MarginLayoutParams? = null
        private var attempts = 0
        private var settled = 0
        private var reports = 0
        private var stopped = false
        private val location = IntArray(2)
        val preDraw = ViewTreeObserver.OnPreDrawListener {
            val changed = if (stopped || closed) false else runCatching { update() }.getOrElse {
                HLog.e("$TAG geometry failed", it)
                close()
                false
            }
            // Changing margin requests layout; do not draw its old bounds. Bounded per burst.
            if (changed && settled < 2) { settled++; false } else { settled = 0; true }
        }

        fun isActive(): Boolean = !stopped && observer.get()?.isAlive == true
        fun belongsTo(activity: Activity): Boolean = host.get() === activity

        fun nativeWrite() { owner.nativeWrite(); ownerParams = null }

        private fun findTargets(decor: View, activity: Activity): Boolean {
            val barId = decor.resources.getIdentifier(profile.barIdName, "id", activity.packageName)
            val listId = decor.resources.getIdentifier(profile.listIdName, "id", activity.packageName)
            if (barId == 0 || listId == 0) return false
            val queue = ArrayDeque<View>()
            queue.add(decor)
            var visited = 0
            var foundBar: View? = null
            var foundList: View? = null
            while (queue.isNotEmpty() && visited++ < 96) {
                val view = queue.removeFirst()
                val name = view.javaClass.name
                if (view.id == barId && name == BAR) {
                    if (foundBar != null) return false
                    foundBar = view
                }
                if (view.id == listId && view.javaClass == ListView::class.java && view.parent is LinearLayout) {
                    if (foundList != null) return false
                    foundList = view
                }
                // Never walk conversation rows or the embedded real-chat subtree.
                if (view is AbsListView || name.contains("RecyclerView") || name == CHAT) continue
                if (view is ViewGroup) for (i in 0 until view.childCount) {
                    if (queue.size + visited >= 96) return false
                    queue.addLast(view.getChildAt(i))
                }
            }
            if (queue.isNotEmpty()) return false
            val target = foundBar ?: return false
            val overlay = target.parent as? ViewGroup ?: return false
            if (overlay.javaClass.name != OVERLAY || foundList == null) return false
            bar = WeakReference(target)
            parent = WeakReference(overlay)
            list = WeakReference(foundList)
            bars[target] = WeakReference(this)
            overlays[overlay] = WeakReference(this)
            return true
        }

        private fun stableChain(view: View, decor: View): Boolean {
            var current: View? = view
            var depth = 0
            while (current != null && depth++ < 24) {
                if (current.translationX != 0f || current.translationY != 0f ||
                    current.scaleX != 1f || current.scaleY != 1f || current.rotation != 0f ||
                    current.scrollX != 0 || current.scrollY != 0 || current.alpha != 1f ||
                    current.animation?.hasEnded() == false) return false
                if (current === decor) return true
                current = current.parent as? View
            }
            return false
        }

        private fun snapshot(decor: View, target: View, overlay: ViewGroup,
                             params: ViewGroup.MarginLayoutParams): FoldedHeaderGeometry.Snapshot? {
            // Window-relative positions remove screen/multi-window origins. Insets are
            // from this same decor; its window origin must be zero for this formula.
            decor.getLocationInWindow(location)
            if (location[1] != 0) return null
            overlay.getLocationInWindow(location)
            val inset = decor.rootWindowInsets?.getInsets(WindowInsets.Type.statusBars())?.top
            return FoldedHeaderGeometry.Snapshot(inset, location[1], overlay.paddingTop, params.topMargin, target.top)
        }

        private fun update(): Boolean {
            val activity = host.get() ?: return false
            val decor = root.get() ?: return false
            if (activity.isDestroyed || activity.isFinishing || activity.window.decorView !== decor) { close(); return false }
            if (!decor.isAttachedToWindow) return false
            val target = bar.get()
            if (target == null || target.rootView !== decor || target.parent !== parent.get() ||
                list.get()?.rootView !== decor) {
                restoreList()
                bar.get()?.let { if (bars[it]?.get() === this) bars.remove(it) }
                parent.get()?.let { if (overlays[it]?.get() === this) overlays.remove(it) }
                nativeWrite()
                if (!findTargets(decor, activity)) {
                    if (++attempts >= 8) close()
                    return false
                }
                attempts = 0
            }
            val title = bar.get() ?: return false
            val overlay = parent.get() ?: return false
            if (list.get()?.isShown != true || !title.isShown) return restoreList()
            if (title.height <= 0 ||
                title.isLayoutRequested || overlay.isLayoutRequested || !stableChain(title, decor)) return false
            val chat = KavaReflector.readField(activity, "chattingView") as? View
            if (chat?.isShown == true || chat?.animation?.hasEnded() == false) return restoreList()
            val params = title.layoutParams as? ViewGroup.MarginLayoutParams ?: return false
            if (ownerParams != null && ownerParams !== params) nativeWrite()
            val geometry = snapshot(decor, title, overlay, params) ?: return false
            val next = owner.update(geometry)
            if (next != null && params.topMargin != next) {
                ownerParams = if (next == 0) params else null
                params.topMargin = next
                title.layoutParams = params
                if (reports++ < 4) HLog.i("$TAG instance=${Integer.toHexString(System.identityHashCode(activity))} " +
                    "statusTop=${geometry.statusTop} naturalTop=${geometry.parentWindowY + geometry.parentPaddingTop} " +
                    "barTop=${geometry.barTop} margin=${geometry.marginTop}->$next")
                return true // Measure the list only after the title has its new bounds.
            }
            return updateList(decor, title)
        }

        private fun updateList(decor: View, title: View): Boolean {
            if (profile != FoldedHeaderHostProfile.WX_8080) return false
            val view = list.get() ?: return false
            val container = view.parent as? LinearLayout ?: return false
            if (view.isLayoutRequested || container.isLayoutRequested || !stableChain(view, decor)) return false
            val params = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return false
            if (listParams != null && listParams !== params) { listOwner.forget(); listParams = null }
            title.getLocationInWindow(location)
            val barY = location[1]
            view.getLocationInWindow(location)
            val listY = location[1]
            val next = listOwner.update(decor.rootWindowInsets?.getInsets(WindowInsets.Type.statusBars())?.top,
                barY, title.height, listY, params.topMargin) ?: return false
            val previous = params.topMargin
            params.topMargin = next
            view.layoutParams = params
            listParams = params
            if (reports++ < 4) HLog.i("$TAG listTop=$listY titleBottom=${barY.toLong() + title.height} " +
                "margin=$previous->$next profile=8.0.80/3220")
            return true
        }

        private fun restoreList(): Boolean {
            val view = list.get()
            val params = view?.layoutParams as? ViewGroup.MarginLayoutParams
            val restore = if (params != null && params === listParams) listOwner.release(params.topMargin) else null
            listOwner.forget()
            listParams = null
            if (view == null || params == null || restore == null) return false
            params.topMargin = restore
            view.layoutParams = params
            return true
        }

        fun close() {
            if (stopped) return
            stopped = true
            observer.get()?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDraw)
            restoreList()
            val target = bar.get()
            val overlay = parent.get()
            val decor = root.get()
            val params = target?.layoutParams as? ViewGroup.MarginLayoutParams
            if (target != null && overlay != null && decor != null && params != null &&
                params === ownerParams && target.rootView === decor && target.parent === overlay) {
                snapshot(decor, target, overlay, params)?.let { geometry ->
                    owner.release(geometry)?.let { native ->
                        if (params.topMargin != native) { params.topMargin = native; target.layoutParams = params }
                    }
                }
            }
            nativeWrite()
            if (target != null && bars[target]?.get() === this) bars.remove(target)
            if (overlay != null && overlays[overlay]?.get() === this) overlays.remove(overlay)
        }
    }

    companion object {
        private const val TAG = "[Hchat:FoldedHeader]"
        private const val ACTIVITY = "com.tencent.mm.ui.conversation.ConvBoxServiceConversationUI"
        private const val BAR = "androidx.appcompat.widget.ActionBarContainer"
        private const val OVERLAY = "androidx.appcompat.widget.ActionBarOverlayLayout"
        private const val CHAT = "com.tencent.mm.ui.tools.TestTimeForChatting"
    }
}
