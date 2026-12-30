package android.view

import android.content.Context

open class View(val context: Context) {
    var parent: ViewGroup? = null
    var layoutParams: ViewGroup.LayoutParams = ViewGroup.LayoutParams(-1, -1)
    var width = 1000; var height = 800; var left = 0
    var pivotX = 0f; var pivotY = 0f; var scaleX = 1f; var scaleY = 1f
    var translationX = 0f; var translationY = 0f; var alpha = 1f
    var isClickable = false; var visibility = VISIBLE
    var outlineProvider: ViewOutlineProvider? = null; var clipToOutline = false
    var background: android.graphics.drawable.Drawable? = null
    var foreground: android.graphics.drawable.Drawable? = null
    var tag: Any? = null; var id = 0; var minimumHeight = 0
    var paddingTop = 0; var paddingLeft = 0; var paddingRight = 0
    val resources get() = context.resources
    val isShown: Boolean get() = visibility == VISIBLE && parent?.isShown != false
    val viewTreeObserver = ViewTreeObserver()
    val listeners = mutableSetOf<OnLayoutChangeListener>()
    var click: (() -> Unit)? = null
    fun setOnClickListener(listener: (View) -> Unit) { click = { listener(this) } }
    fun performClick(): Boolean { click?.invoke(); return click != null }
    fun setBackgroundColor(color: Int) {}
    fun invalidateOutline() {}
    fun hasWindowFocus() = true
    fun setPadding(left: Int, top: Int, right: Int, bottom: Int) { paddingLeft = left; paddingTop = top; paddingRight = right }
    fun bringToFront() { parent?.let { it.children.remove(this); it.children += this } }
    fun addOnLayoutChangeListener(listener: OnLayoutChangeListener) { listeners += listener }
    fun removeOnLayoutChangeListener(listener: OnLayoutChangeListener) { listeners -= listener }
    fun getLocationOnScreen(location: IntArray) { location[0] = 0; location[1] = 0 }
    fun getGlobalVisibleRect(rect: android.graphics.Rect) = isShown
    fun post(action: Runnable) = android.os.Handler(android.os.Looper.getMainLooper()).post(action)
    fun postOnAnimation(action: () -> Unit) { frames += action }
    fun <T : View> findViewWithTag(value: Any): T? {
        if (tag == value) return this as T
        if (this is ViewGroup) children.forEach { it.findViewWithTag<T>(value)?.let { return it } }
        return null
    }
    fun <T : View> findViewById(value: Int): T? {
        if (id == value) return this as T
        if (this is ViewGroup) children.forEach { it.findViewById<T>(value)?.let { return it } }
        return null
    }
    fun interface OnLayoutChangeListener { fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) }
    companion object {
        const val VISIBLE = 0; const val INVISIBLE = 4; const val GONE = 8
        val frames = mutableListOf<() -> Unit>()
        fun frame() { val selected = frames.toList(); frames.clear(); selected.forEach { it() } }
    }
}
open class ViewGroup(context: Context) : View(context) {
    open class LayoutParams(var width: Int, var height: Int)
    val children = mutableListOf<View>()
    val childCount get() = children.size
    var clipChildren = true; var clipToPadding = true
    fun getChildAt(index: Int) = children[index]
    fun addView(view: View) = addView(view, LayoutParams(-2, -2))
    fun addView(view: View, params: LayoutParams) = addView(view, children.size, params)
    fun addView(view: View, index: Int, params: LayoutParams) { check(view.parent == null); view.parent = this; view.layoutParams = params; children.add(index, view) }
    fun removeView(view: View?) { children.remove(view); if (view?.parent === this) view.parent = null }
    fun removeViewAt(index: Int) = removeView(children[index])
    fun removeAllViews() { children.toList().forEach(::removeView) }
    fun indexOfChild(view: View) = children.indexOf(view)
    open fun requestDisallowInterceptTouchEvent(disallow: Boolean) { parent?.requestDisallowInterceptTouchEvent(disallow) }
    open fun onInterceptTouchEvent(event: MotionEvent) = false
    open fun onTouchEvent(event: MotionEvent) = false
    open fun dispatchTouchEvent(event: MotionEvent) = false
}
abstract class ViewOutlineProvider {
    abstract fun getOutline(view: View, result: android.graphics.Outline)
    companion object { val BACKGROUND = object : ViewOutlineProvider() { override fun getOutline(view: View, result: android.graphics.Outline) {} } }
}
class MotionEvent(var action: Int, val x: Float, val y: Float, val eventTime: Long) {
    val actionMasked get() = action
    fun recycle() {}
    companion object {
        const val ACTION_DOWN = 0; const val ACTION_UP = 1; const val ACTION_MOVE = 2; const val ACTION_CANCEL = 3
        fun obtain(event: MotionEvent) = MotionEvent(event.action, event.x, event.y, event.eventTime)
    }
}
object Gravity { const val CENTER = 17; const val CENTER_VERTICAL = 16 }
class Window(context: Context) { val decorView = android.widget.FrameLayout(context) }
class ViewTreeObserver {
    val isAlive = true
    val layouts = mutableSetOf<OnGlobalLayoutListener>(); val preDraws = mutableSetOf<OnPreDrawListener>()
    fun addOnGlobalLayoutListener(listener: OnGlobalLayoutListener) { layouts += listener }
    fun removeOnGlobalLayoutListener(listener: OnGlobalLayoutListener) { layouts -= listener }
    fun addOnPreDrawListener(listener: OnPreDrawListener) { preDraws += listener }
    fun removeOnPreDrawListener(listener: OnPreDrawListener) { preDraws -= listener }
    fun layout() { layouts.toList().forEach { it.onGlobalLayout() } }
    fun preDraw() { preDraws.toList().forEach { it.onPreDraw() } }
    fun interface OnGlobalLayoutListener { fun onGlobalLayout() }
    fun interface OnPreDrawListener { fun onPreDraw(): Boolean }
}
