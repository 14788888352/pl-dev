package t.mma.hooks.items.groupbar

import android.content.Context
import android.view.View
import android.view.ViewGroup
import t.mma.utils.KavaReflector

class Pager(context: Context) : ViewGroup(context) {
    fun onInterceptTouchEvent(event: android.view.MotionEvent) = false
    fun onPageScrolled(position: Int, offset: Float, pixels: Int) {}
}
class ConversationList(context: Context) : ViewGroup(context) { var adapter: Any? = Adapter() }
class ConversationRecycler(context: Context) : ViewGroup(context) { var adapter: Any? = Adapter() }
class Adapter
class MainUI(val source: ViewGroup) {
    fun onResume() { t.mma.hooks.core.HookRegistry.dispatch(this, "onResume") }
    fun onDestroy() { t.mma.hooks.core.HookRegistry.dispatch(this, "onDestroy", before = true) }
}
class GroupBarHostProfile(context: Context, loader: ClassLoader) {
    val launcher = com.tencent.mm.ui.LauncherUI::class.java
    val listView = ConversationList::class.java
    val recycler = ConversationRecycler::class.java
    val pager = Pager::class.java
    val listAdapter = Adapter::class.java
    val recyclerAdapter = Adapter::class.java
    val recyclerSource = Adapter::class.java
    private fun method(type: Class<*>, name: String, vararg args: Class<*>) = requireNotNull(KavaReflector.findMethodRecursive(type, name, *args))
    val resume = method(MainUI::class.java, "onResume")
    val destroy = method(MainUI::class.java, "onDestroy")
    val launcherResume = method(launcher, "onResume")
    val dispatch = method(ViewGroup::class.java, "dispatchTouchEvent", android.view.MotionEvent::class.java)
    val intercept = method(pager, "onInterceptTouchEvent", android.view.MotionEvent::class.java)
    val pageScrolled = method(pager, "onPageScrolled", Integer.TYPE, java.lang.Float.TYPE, Integer.TYPE)
    fun view(owner: Any) = (owner as? MainUI)?.source
    fun adapter(source: View): Any? = when (source) { is ConversationList -> source.adapter; is ConversationRecycler -> source.adapter; else -> null }
    fun refreshContainer(source: View, resetListViewPosition: Boolean) {}
    fun dispatchRecyclerScrolled(source: View) {}
}
