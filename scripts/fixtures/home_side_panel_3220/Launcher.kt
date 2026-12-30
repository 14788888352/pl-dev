package com.tencent.mm.ui
import android.view.ViewGroup
import android.widget.FrameLayout
open class MMFragmentActivity : android.app.Activity() {
    fun inheritedHomeUI(): HomeUI? = null
}
class HomeUI { var t: MainTabUI? = null; fun getMainTabUI() = t }
class MainTabUI(pager: com.tencent.mm.ui.base.CustomViewPager?) {
    var e = 0
    private var mViewPager = pager
    private var mTabsAdapter = TabsAdapter()
    fun setPager(pager: com.tencent.mm.ui.base.CustomViewPager?) { mViewPager = pager }
    fun adapter() = mTabsAdapter
    class TabsAdapter {
        fun onPageSelected(index: Int) { dispatch("onPageSelected", arrayOf(Int::class.javaPrimitiveType!!), arrayOf(index)) }
        fun onPageScrolled(index: Int, offset: Float, pixels: Int) { dispatch("onPageScrolled", arrayOf(Int::class.javaPrimitiveType!!, Float::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!), arrayOf(index, offset, pixels)) }
        private fun dispatch(name: String, types: Array<Class<*>>, args: Array<Any?>) {
            t.mma.hooks.core.HookRegistry.get().invoke(this, javaClass.getDeclaredMethod(name, *types), args) { null }
        }
    }
}
class LauncherUI : MMFragmentActivity() {
    var i = HomeUI()
    var getterFails = false
    var nativeBacks = 0
    val native = FrameLayout(this)
    val toolbar = android.widget.RelativeLayout(this).apply { id = 1; height = 60 }
    val pager = com.tencent.mm.ui.base.CustomViewPager(this)
    init {
        window.decorView.addView(native, FrameLayout.LayoutParams(-1, -1))
        native.addView(pager, FrameLayout.LayoutParams(-1, -1))
        window.decorView.addView(toolbar, FrameLayout.LayoutParams(-1, 60))
        i.t = MainTabUI(pager)
    }
    fun Q7(): MainTabUI? { if (getterFails) error("host Q7 unavailable"); return i.getMainTabUI() }
    fun getHomeUI() = i
    override fun onBackPressed() { t.mma.hooks.core.HookRegistry.get().invoke(this, javaClass.getDeclaredMethod("onBackPressed"), emptyArray()) { nativeBacks++; null } }
    companion object { var currentInstance: LauncherUI? = null; @JvmStatic fun getInstance() = currentInstance }
}
