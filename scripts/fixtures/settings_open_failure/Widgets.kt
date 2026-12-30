package android.widget

import android.content.Context
import android.view.ViewGroup
import android.view.View

open class FrameLayout(context: Context) : ViewGroup()

class Toast private constructor(private val text: String) {
    companion object {
        const val LENGTH_LONG: Int = 1
        var failOnShow: Boolean = false
        var lastText: String? = null

        @JvmStatic
        fun makeText(context: Context, text: CharSequence, duration: Int): Toast = Toast(text.toString())

        fun reset() {
            failOnShow = false
            lastText = null
        }
    }

    fun show() {
        if (failOnShow) throw IllegalStateException("fixture Toast.show failure")
        lastText = text
    }
}
