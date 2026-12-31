package android.view

import android.content.res.Resources
import android.graphics.Rect

open class View {
    val resources = Resources()
    var width = 80
    var height = 80
    var left = 0
    var top = 0
    var isAttachedToWindow = true
    var isShown = true
    var focused = true
    var directInvalidates = 0
    var posts = 0
    var removals = 0
    val pending = mutableListOf<Runnable>()
    fun hasWindowFocus(): Boolean = focused
    fun postOnAnimation(runnable: Runnable) { posts++; pending.add(runnable) }
    fun removeCallbacks(runnable: Runnable): Boolean {
        removals++
        return pending.removeAll { it === runnable }
    }
    fun invalidate() { directInvalidates++ }
    fun runNext() { pending.removeAt(0).run() }
}

open class ViewGroup : View() {
    fun offsetDescendantRectToMyCoords(child: View, rect: Rect) {
        rect.left += child.left
        rect.right += child.left
        rect.top += child.top
        rect.bottom += child.top
    }
}
