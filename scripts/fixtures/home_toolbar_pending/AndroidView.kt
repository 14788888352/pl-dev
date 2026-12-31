package android.view

open class View {
    interface OnAttachStateChangeListener {
        fun onViewAttachedToWindow(view: View)
        fun onViewDetachedFromWindow(view: View)
    }
    var tag: Any? = null
    var layoutParams: ViewGroup.LayoutParams? = null
    var parent: Any? = null
    var removedListeners = 0
    fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {}
    fun removeOnAttachStateChangeListener(listener: OnAttachStateChangeListener) { removedListeners++ }
}
open class ViewGroup : View() {
    class LayoutParams(val width: Int, val height: Int) {
        companion object { const val WRAP_CONTENT = -2; const val MATCH_PARENT = -1 }
    }
    var clipChildren = true
    var clipToPadding = true
    var removals = 0
    fun removeView(view: View) { removals++; view.parent = null }
    fun removeAllViews() { removals++ }
}
