package android.view

open class View(val context: android.content.Context) {
    var parent: ViewGroup? = null
    var isAttachedToWindow = true
    var focused = true
    fun hasWindowFocus() = focused
    interface OnAttachStateChangeListener {
        fun onViewAttachedToWindow(v: View)
        fun onViewDetachedFromWindow(v: View)
    }
    val attachListeners = mutableListOf<OnAttachStateChangeListener>()
    fun addOnAttachStateChangeListener(listener: OnAttachStateChangeListener) { attachListeners += listener }
    fun removeOnAttachStateChangeListener(listener: OnAttachStateChangeListener) { attachListeners -= listener }
}
open class ViewGroup(context: android.content.Context) : View(context) {
    val children = mutableListOf<View>()
    val childCount get() = children.size
    fun getChildAt(i: Int): View? = children.getOrNull(i)
    fun addView(view: View) { view.parent = this; children += view }
    fun removeView(view: View) { children -= view; view.parent = null }
    fun dispatchTouchEvent(event: MotionEvent) = false
}
class MotionEvent(var action: Int = 0) {
    fun recycle() {}
    companion object { const val ACTION_CANCEL = 3; fun obtain(event: MotionEvent) = MotionEvent(event.action) }
}
class Window(context: android.content.Context) { val decorView = ViewGroup(context) }
