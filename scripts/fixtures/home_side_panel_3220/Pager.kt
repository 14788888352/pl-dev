package com.tencent.mm.ui.base
class CustomViewPager(context: android.content.Context) : android.widget.FrameLayout(context) {
    val originalEvents = mutableListOf<Int>()
    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        val method = javaClass.getDeclaredMethod("dispatchTouchEvent", android.view.MotionEvent::class.java)
        return t.mma.hooks.core.HookRegistry.get().invoke(this, method, arrayOf(event)) {
            originalEvents += event.actionMasked; false
        } as Boolean
    }
    override fun onInterceptTouchEvent(event: android.view.MotionEvent) = false
}
