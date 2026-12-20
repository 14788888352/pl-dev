package android.widget

import android.app.Application
import android.app.Activity
import android.view.View

open class TextView(context: android.content.Context) : View() { var text: CharSequence? = null }
open class ProgressBar(context: android.content.Context, attrs: Any?, style: Int) : View() {
    var visibility: Int = VISIBLE
    var isIndeterminate: Boolean = false
    var max: Int = 1
    var progressValue: Int = 0
    fun setProgress(value: Int) { progressValue = value }
    companion object { const val VISIBLE = 0; const val GONE = 8 }
}
class LinearLayout(context: android.content.Context) : View() {
    var orientation: Int = 0
    fun setPadding(left: Int, top: Int, right: Int, bottom: Int) = Unit
    fun addView(view: View, params: LayoutParams) = Unit
    class LayoutParams(width: Int, height: Int) { var topMargin: Int = 0 }
    companion object { const val VERTICAL = 1 }
}
class Toast private constructor(private val text: String?) {
    fun show() = Unit
    companion object { const val LENGTH_LONG = 1; fun makeText(context: android.content.Context, text: CharSequence?, duration: Int): Toast = Toast(text?.toString()) }
}
