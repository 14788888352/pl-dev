package t.mma.hooks.items.floatingchat

import android.app.Activity
import android.app.AlertDialog
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import t.mma.utils.HLog

/** Window work stays behind one lifecycle/exception boundary, including optional OEM blur. */
internal object FriendDirectDialogs {
    fun isUsable(activity: Activity): Boolean = try {
        !activity.isFinishing && !activity.isDestroyed &&
            activity.window?.decorView?.let { it.isAttachedToWindow && it.windowToken != null } == true
    } catch (error: Throwable) {
        report("检查窗口", error)
        false
    }

    fun <T> guard(stage: String, action: () -> T): T? = try {
        action()
    } catch (error: Throwable) {
        report(stage, error)
        null
    }

    fun report(stage: String, error: Throwable) {
        // Do not lose the original stack if a host/OEM window implementation fails.
        runCatching { HLog.e("[Hchat:好友直达] 阶段=$stage Android=${Build.VERSION.SDK_INT}", error) }
    }

    fun dismiss(dialog: AlertDialog?) {
        if (dialog != null) guard("关闭弹窗") { dialog.dismiss() }
    }

    fun show(activity: Activity, content: View, widthRatio: Float): AlertDialog? {
        if (!isUsable(activity)) return null
        var dialog: AlertDialog? = null
        return try {
            val created = AlertDialog.Builder(activity, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setView(content)
                .create()
            dialog = created
            created.setOwnerActivity(activity)
            created.setCanceledOnTouchOutside(true)
            created.window?.apply {
                addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                setDimAmount(0.36f)
                setBackgroundDrawableResource(android.R.color.transparent)
            }
            if (!isUsable(activity)) return null
            // PhoneWindow.setBackgroundBlurRadius dereferences mDecor on blur-capable
            // Android builds. Dialog.create() has not installed that decor yet.
            created.show()
            created.window?.apply {
                decorView.setPadding(0, 0, 0, 0)
                setBackgroundDrawableResource(android.R.color.transparent)
                setLayout((activity.resources.displayMetrics.widthPixels * widthRatio).toInt(),
                    ViewGroup.LayoutParams.WRAP_CONTENT)
                if (Build.VERSION.SDK_INT >= 31) {
                    guard("背景虚化") {
                        val radius = (24 * activity.resources.displayMetrics.density).toInt()
                        addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                        val params = attributes
                        params.setBlurBehindRadius(radius)
                        attributes = params
                        // Always after show()/decor installation; a blur failure leaves
                        // the usable, dimmed friend list visible instead of killing WeChat.
                        setBackgroundBlurRadius(radius)
                    }
                }
            }
            created
        } catch (error: Throwable) {
            dismiss(dialog)
            report("显示弹窗", error)
            runCatching { Toast.makeText(activity, "好友直达暂未打开，请重试", Toast.LENGTH_SHORT).show() }
            null
        }
    }
}
