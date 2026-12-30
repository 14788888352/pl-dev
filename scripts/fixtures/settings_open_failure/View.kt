package android.view

import android.content.Context

open class View(val context: Context? = null) {
    var id: Int = 0
    var parent: ViewGroup? = null
}

open class ViewGroup : View() {
    private val children = mutableListOf<View>()

    fun addView(view: View) {
        check(view.parent == null) { "view already attached" }
        children += view
        view.parent = this
    }

    fun removeView(view: View) {
        if (!children.remove(view)) throw IllegalStateException("view not attached")
        view.parent = null
    }

    @Suppress("UNCHECKED_CAST")
    open fun <T : View> findViewById(value: Int): T? {
        children.firstOrNull { it.id == value }?.let { return it as T }
        children.filterIsInstance<ViewGroup>().forEach { group ->
            group.findViewById<T>(value)?.let { return it }
        }
        return null
    }
}
