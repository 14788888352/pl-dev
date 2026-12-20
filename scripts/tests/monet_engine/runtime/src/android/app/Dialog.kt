package android.app

import android.view.View
import android.widget.LinearLayout

open class AlertDialog {
    private var cancelListener: ((AlertDialog) -> Unit)? = null
    private var dismissListener: ((AlertDialog) -> Unit)? = null
    private var shown = false
    fun setCanceledOnTouchOutside(value: Boolean) = Unit
    fun setOnCancelListener(listener: ((AlertDialog) -> Unit)?) { cancelListener = listener }
    fun setOnDismissListener(listener: ((AlertDialog) -> Unit)?) { dismissListener = listener }
    fun show() { shown = true }
    fun dismiss() { if (shown) { shown = false; dismissListener?.invoke(this) } }
    fun cancel() { cancelListener?.invoke(this); dismiss() }
    fun getButton(which: Int): Button = Button()
    class Button { var text: CharSequence? = null }
    class Builder(private val activity: Activity) {
        fun setTitle(title: CharSequence): Builder = this
        fun setView(view: View): Builder = this
        fun setNegativeButton(text: CharSequence, listener: (AlertDialog, Int) -> Unit): Builder = this
        fun create(): AlertDialog = AlertDialog()
    }
    companion object { const val BUTTON_NEGATIVE = -2 }
}
