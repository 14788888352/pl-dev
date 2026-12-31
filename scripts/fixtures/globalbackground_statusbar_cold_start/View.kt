package android.view

import android.content.Context

object DrawBoundary {
    var writes = 0
    var requestedFrames = 0
    var findVisits = 0
    fun reset() { writes = 0; requestedFrames = 0; findVisits = 0 }
}

class ViewTreeObserver {
    interface OnWindowFocusChangeListener { fun onWindowFocusChanged(hasFocus: Boolean) }
    interface OnPreDrawListener { fun onPreDraw(): Boolean }
    var isAlive = true
    val callbacks = mutableListOf<OnWindowFocusChangeListener>()
    val preDraw = mutableListOf<OnPreDrawListener>()
    fun addOnWindowFocusChangeListener(c: OnWindowFocusChangeListener) { check(isAlive); callbacks.add(c) }
    fun removeOnWindowFocusChangeListener(c: OnWindowFocusChangeListener) { check(isAlive); callbacks.remove(c) }
    fun addOnPreDrawListener(c: OnPreDrawListener) { check(isAlive); preDraw.add(c) }
    fun removeOnPreDrawListener(c: OnPreDrawListener) { check(isAlive); preDraw.remove(c) }
    fun draw() { check(isAlive); preDraw.toList().forEach { check(it.onPreDraw()) { "must never cancel a draw" } } }
    fun merge(old: ViewTreeObserver) {
        callbacks.addAll(old.callbacks); preDraw.addAll(old.preDraw)
        old.callbacks.clear(); old.preDraw.clear(); old.isAlive = false
    }
}

open class View(val context: Context) {
    companion object {
        const val VISIBLE = 0; const val GONE = 8; const val IMPORTANT_FOR_ACCESSIBILITY_NO = 2
        const val SYSTEM_UI_FLAG_LAYOUT_STABLE = 256; const val SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN = 1024
    }
    interface OnAttachStateChangeListener { fun onViewAttachedToWindow(v: View); fun onViewDetachedFromWindow(v: View) }
    val listeners = mutableListOf<OnAttachStateChangeListener>()
    fun addOnAttachStateChangeListener(c: OnAttachStateChangeListener) { check(c !in listeners); listeners.add(c) }
    fun removeOnAttachStateChangeListener(c: OnAttachStateChangeListener) { listeners.remove(c) }
    class Metrics { val density = 1f; val displayMetrics get() = this; val systemWindowInsetTop = 24 }
    val resources = Metrics(); val rootWindowInsets: Metrics? = null
    var id = 0; var top = 0; var width = 600; var height = 800
    var background: Any? = null
        set(value) { DrawBoundary.writes++; field = value }
    var systemUiVisibility = 0
        set(value) { DrawBoundary.writes++; field = value }
    var isClickable = false; var isFocusable = false; var visibility = VISIBLE
    var viewTreeObserver = ViewTreeObserver(); var isAttachedToWindow = false
    var focused = true
    fun hasWindowFocus() = focused
    var parent: ViewGroup? = null
    val rootView: View get() = parent?.rootView ?: this
    var alpha = 1f; var elevation = 0f; var importantForAccessibility = 0
    fun bringToFront() { parent?.let { it.children.remove(this); it.children.add(this) } }
    fun animate() = this; fun cancel() {}; fun start() {}; fun setDuration(ms: Long) = this
    fun alpha(value: Float) = apply { alpha = value }
    fun requestLayout() { DrawBoundary.requestedFrames++ }
    fun invalidate() { DrawBoundary.requestedFrames++ }
    fun focus(value: Boolean) { focused = value; viewTreeObserver.callbacks.toList().forEach { it.onWindowFocusChanged(value) } }
    fun detach() { isAttachedToWindow = false; listeners.toList().forEach { it.onViewDetachedFromWindow(this) } }
    fun attach(newTree: Boolean = true) {
        if (newTree) {
            val old = viewTreeObserver
            viewTreeObserver = ViewTreeObserver().apply { merge(old) }
        }
        isAttachedToWindow = true
        listeners.toList().forEach { it.onViewAttachedToWindow(this) }
    }
}

class ViewGroup(c: Context) : View(c) {
    object LayoutParams { const val MATCH_PARENT = -1 }
    val children = mutableListOf<View>(); val childCount get() = children.size
    fun getChildAt(i: Int) = children[i]
    fun addView(v: View, w: Int = 0, h: Int = 0) { v.parent = this; children.add(v) }
    fun removeView(v: View) { children.remove(v); v.parent = null }
    fun <T : View> findViewById(id: Int): T? {
        DrawBoundary.findVisits++
        for (child in children) {
            if (child.id == id) return child as T
            if (child is ViewGroup) child.findViewById<T>(id)?.let { return it }
        }
        return null
    }
}

class Window(context: Context) {
    var decorView = ViewGroup(context)
    fun peekDecorView() = decorView
    var statusBarColor = 123
        set(value) { DrawBoundary.writes++; field = value }
    var isStatusBarContrastEnforced = true
        set(value) { DrawBoundary.writes++; field = value }
    var fit = true
    var fitReadable = true
    fun setDecorFitsSystemWindows(value: Boolean) { DrawBoundary.writes++; fit = value }
    fun decorFitsSystemWindows(): Boolean { check(fitReadable); return fit }
}
