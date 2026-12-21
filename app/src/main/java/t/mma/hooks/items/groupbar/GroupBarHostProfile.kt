// SPDX-License-Identifier: GPL-3.0-or-later
// WeKit 1970 WeConversationListViewApi / ConversationGrouping, adapted for Hchat's two verified ABIs.
package t.mma.hooks.items.groupbar

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.HeaderViewListAdapter
import android.widget.ListView
import java.util.concurrent.atomic.AtomicInteger
import t.mma.utils.KavaReflector

/** Resolve one complete, typed profile before registering anything. Never mix a page from
 * one profile with an actor or a pending-list callback from the other. */
internal class GroupBarHostProfile(context: Context, private val loader: ClassLoader) {
    private val modern: Boolean
    init {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        modern = when (info.versionName to code) {
            "8.0.78" to 3180L -> false
            "8.0.80" to 3220L -> true
            else -> error("对话分组尚未核验 ${info.versionName}/$code")
        }
    }

    private fun type(name: String) = requireNotNull(KavaReflector.loadClass(name, loader)) { name }
    private fun method(owner: Class<*>, name: String, vararg args: Class<*>) =
        requireNotNull(KavaReflector.findMethodRecursive(owner, name, *args)) { "${owner.name}.$name" }
    private fun typed(owner: Class<*>, name: String, type: Class<*>) =
        requireNotNull(KavaReflector.findFieldRecursive(owner, name)?.takeIf { it.type == type }) { "${owner.name}.$name" }
    private fun fieldOfType(owner: Class<*>, type: Class<*>) =
        KavaReflector.declaredFields(owner).single { it.type == type && !KavaReflector.isStatic(it) }

    val launcher = type("com.tencent.mm.ui.LauncherUI")
    val mainUi = type("com.tencent.mm.ui.conversation.MainUI")
    val listView = type("com.tencent.mm.ui.conversation.ConversationListView")
    val recycler = type("com.tencent.mm.ui.conversation.recycler.ConversationRecyclerView")
    val pager = type("com.tencent.mm.ui.base.CustomViewPager")
    val dispatch = method(pager, "dispatchTouchEvent", MotionEvent::class.java)
    val intercept = method(pager, "onInterceptTouchEvent", MotionEvent::class.java)
    val pageScrolled = method(type("com.tencent.mm.ui.mogic.WxViewPager"), "onPageScrolled",
        Integer.TYPE, java.lang.Float.TYPE, Integer.TYPE)
    val resume = method(mainUi, "onResume")
    val destroy = method(mainUi, "onDestroy")
    val launcherResume = method(launcher, "onResume")
    private val mainHost = requireNotNull(KavaReflector.findDeclaredField(mainUi, "o"))
    private val hostInterface = mainHost.type
    private val sourceView = KavaReflector.declaredMethods(hostInterface).single {
        it.parameterTypes.isEmpty() && it.returnType == View::class.java
    }
    private val add = method(hostInterface, "addHeaderView", View::class.java)
    private val remove = method(hostInterface, "removeHeaderView", View::class.java)
    // These delegates only store the RecyclerView in field a. A late install can therefore
    // use the exact same add/remove implementation before the next MainUI.onResume.
    private val recyclerDelegate = type(if (modern) "ip5.n0" else "po5.m0")
    private val wrap = requireNotNull(KavaReflector.findConstructor(recyclerDelegate, recycler))
    private val listAction = typed(listView, "C", View::class.java)
    private val recyclerAction = typed(recycler, if (modern) "I2" else "H2", View::class.java)
    private val headerCount = method(recycler, "getHeaderViewsCount")
    private val firstPosition = method(recycler, "getFirstVisiblePosition")
    private val getAdapter = method(recycler, "getAdapter")
    private val empty = method(listView, "h")
    private val calculate = method(recycler, "k1")
    private val apply = method(recycler, if (modern) "a" else "i1", java.lang.Float.TYPE, java.lang.Boolean.TYPE)
    private val onScrolledOwner = type(if (modern) "ip5.z" else "po5.y")
    private val scrollListener = fieldOfType(recycler, onScrolledOwner)
    private val scrolled = method(onScrolledOwner, "onScrolled", type("androidx.recyclerview.widget.RecyclerView"), Integer.TYPE, Integer.TYPE)
    private val taskbars = listOf(listView, recycler).associateWith { owner ->
        KavaReflector.declaredFields(owner).filter { it.type.name.startsWith("com.tencent.mm.plugin.taskbar.ui.") }
    }

    val listAdapter = type(if (modern) "cp5.a1" else "jo5.y0")
    private val storage = type(if (modern) "com.tencent.mm.storage.l4" else "com.tencent.mm.storage.k4")
    val getCount = method(listAdapter, "getCount")
    val getItem = KavaReflector.declaredMethods(listAdapter).single {
        it.name == "getItem" && it.returnType == storage && it.parameterTypes.contentEquals(arrayOf(Integer.TYPE))
    }
    val getView = method(listAdapter, "getView", Integer.TYPE, View::class.java, ViewGroup::class.java)
    val recyclerAdapter = type(if (modern) "ip5.v" else "po5.u")
    val recyclerSource = type(if (modern) "ip5.l" else "po5.l")
    val recyclerRow = type(if (modern) "cp5.a0" else "jo5.z")
    val rowConversation = typed(recyclerRow, "d", storage)
    val dataSource = typed(recyclerAdapter, "M", recyclerSource)
    val queryPage = method(recyclerSource, "g", type(if (modern) "cp5.n0" else "jo5.m0"))
    val pageItems = typed(queryPage.returnType, "b", ArrayList::class.java)
    private val mvvm = type("com.tencent.mm.plugin.mvvmlist.ConcurrentMvvmList")
    val mvvmList = fieldOfType(requireNotNull(recyclerAdapter.superclass), mvvm)
    val actorItems = typed(mvvm, "i", ArrayList::class.java)
    val loading = typed(mvvm, "o", java.lang.Boolean.TYPE)
    val loadCounter = typed(mvvm, "x", AtomicInteger::class.java)
    val emitToUi = method(mvvm, "c", type(if (modern) "yt3.k0" else "zs3.l0"), java.lang.Boolean.TYPE)
    val refreshAll = method(mvvm, "f", mvvm, type(if (modern) "yt3.q1" else "zs3.r1"), Integer.TYPE, Any::class.java)
    private val pending = type(if (modern) "yt3.r1" else "zs3.s1")
    val pendingItems = typed(pending, "a", List::class.java)
    val applied = KavaReflector.declaredMethods(recyclerAdapter).single {
        it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(pending))
    }
    init {
        check(hostInterface.isAssignableFrom(recyclerDelegate))
        check(queryPage.returnType.name == if (modern) "cp5.o0" else "jo5.n0")
        check(KavaReflector.isStatic(refreshAll) && calculate.returnType == java.lang.Float.TYPE)
        // 8.0.80 returns whether the spacer changed. 8.0.78 returns void.
        check(apply.returnType == if (modern) java.lang.Boolean.TYPE else Void.TYPE)
        check(KavaReflector.findFieldRecursive(storage, "field_username") != null)
        check(KavaReflector.findFieldRecursive(storage, "field_unReadCount") != null)
        check(KavaReflector.findFieldRecursive(storage, "field_unReadMuteCount") != null)
    }

    fun view(main: Any): ViewGroup? = mainHost.get(main)?.let { sourceView.invoke(it) as? ViewGroup }
    fun addHeaderView(source: View, header: View) {
        if (source is ListView) source.addHeaderView(header, null, false) else add.invoke(wrap.newInstance(source), header)
    }
    fun removeHeaderView(source: View, header: View) {
        if (source is ListView) source.removeHeaderView(header) else remove.invoke(wrap.newInstance(source), header)
    }
    fun actionBarView(source: View): View? = (if (source is ListView) listAction else recyclerAction).get(source) as? View
    fun headerCount(source: View) = if (source is ListView) source.headerViewsCount else headerCount.invoke(source) as Int
    fun firstVisiblePosition(source: View) = if (source is ListView) source.firstVisiblePosition else firstPosition.invoke(source) as Int
    fun adapter(source: View): Any? = if (source is ListView) {
        val installed = source.adapter
        ((installed as? HeaderViewListAdapter)?.wrappedAdapter ?: installed)?.takeIf { listAdapter.isInstance(it) }
    } else getAdapter.invoke(source)?.takeIf { recyclerAdapter.isInstance(it) }

    fun refreshContainer(source: View, resetListViewPosition: Boolean) {
        val adapter = adapter(source) as? BaseAdapter ?: return
        adapter.notifyDataSetChanged()
        if (resetListViewPosition && source is ListView) {
            empty.invoke(source)
            source.setSelection(0)
        }
    }
    fun updateRecyclerEmptyFooter(source: View) {
        apply.invoke(source, calculate.invoke(source) as Float, true)
    }
    fun dispatchRecyclerScrolled(source: View) {
        if (source !is ListView) scrollListener.get(source)?.let { scrolled.invoke(it, source, 0, 0) }
    }
    fun isRecentPageVisible(source: View): Boolean {
        val header = taskbars[if (source is ListView) listView else recycler]?.firstNotNullOfOrNull { field ->
            (field.get(source) as? View)?.takeIf { it.javaClass.name == "com.tencent.mm.plugin.taskbar.ui.TaskBarContainer" }
        } ?: return false
        val visible = Rect()
        if (!header.isShown || !header.getGlobalVisibleRect(visible)) return false
        val bar = actionBarView(source) ?: return true
        val bounds = Rect()
        return !bar.isShown || !bar.getGlobalVisibleRect(bounds) || visible.bottom > bounds.bottom
    }
}
