package t.mma.hooks.items.askxiaowei

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.DialogInterface
import android.content.res.Configuration
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicReference
import t.mma.utils.HLog

/** Independent draft: only an explicit, non-empty submission leaves this dialog. */
internal object AskXiaoweiDialog {
    fun show(
        activity: Activity,
        initialText: String,
        onSubmit: (text: String, draw: Boolean) -> Unit
    ): AutoCloseable {
        val session = Session(activity, onSubmit)
        activity.runOnUiThread { session.open(initialText) }
        // The feature may keep its last handle after a back press or activity change.
        val ref = WeakReference(session)
        return AutoCloseable { ref.get()?.close() }
    }

    private class Session(
        private val host: Activity,
        onSubmit: (String, Boolean) -> Unit
    ) : Application.ActivityLifecycleCallbacks {
        private val pending = AtomicReference<((String, Boolean) -> Unit)?>(onSubmit)
        private var dialog: AlertDialog? = null

        private fun usable() = !host.isFinishing && !host.isDestroyed &&
            host.window?.decorView?.let { it.isAttachedToWindow && it.windowToken != null } == true

        fun open(initialText: String) {
            if (pending.get() == null) return
            try {
                if (!usable()) return dismiss()
                val dark = host.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                    Configuration.UI_MODE_NIGHT_YES
                val theme = if (dark) android.R.style.Theme_Material_Dialog_Alert
                    else android.R.style.Theme_Material_Light_Dialog_Alert
                val builder = AlertDialog.Builder(host, theme)
                val context = builder.context
                fun dp(value: Int) = (value * context.resources.displayMetrics.density + .5f).toInt()

                val modes = RadioGroup(context).apply { orientation = LinearLayout.HORIZONTAL }
                fun option(label: String): Int {
                    val button = RadioButton(context).apply {
                        id = View.generateViewId()
                        text = label
                        minimumHeight = dp(48)
                    }
                    modes.addView(button, RadioGroup.LayoutParams(0, WRAP_CONTENT, 1f))
                    return button.id
                }
                val question = option("提问")
                val drawing = option("生图")
                modes.check(question)
                val editor = EditText(context).apply {
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
                    gravity = Gravity.TOP or Gravity.START
                    minLines = 3
                    maxLines = 7
                    textSize = 16f
                    setHorizontallyScrolling(false)
                    setText(initialText)
                    setSelection(length())
                }
                val note = TextView(context).apply {
                    textSize = 14f
                    setPadding(0, dp(8), 0, dp(4))
                }
                val body = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(20), dp(4), dp(20), dp(4))
                    addView(modes, MATCH_PARENT, WRAP_CONTENT)
                    addView(editor, MATCH_PARENT, WRAP_CONTENT)
                    addView(note, MATCH_PARENT, WRAP_CONTENT)
                }
                val prompt = builder.setTitle("问小微＋")
                    .setView(ScrollView(context).apply { addView(body, MATCH_PARENT, WRAP_CONTENT) })
                    .setNeutralButton("清空", null)
                    .setNegativeButton("取消", null)
                    .setPositiveButton("提问", null)
                    .create()
                dialog = prompt
                prompt.setOnDismissListener { dismiss() }
                prompt.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
                prompt.show()
                host.application.registerActivityLifecycleCallbacks(this)
                editor.requestFocus()

                // Replace the default auto-dismiss listeners after the native buttons exist.
                val submit = prompt.getButton(DialogInterface.BUTTON_POSITIVE)
                fun renderMode(draw: Boolean) {
                    editor.error = null
                    editor.hint = if (draw) "描述想生成的画面" else "输入想问小微的问题"
                    submit.text = if (draw) "生图" else "提问"
                    note.text = "内容交给微信小微处理，不会发回当前聊天。" +
                        if (draw) "生图结果取决于小微。" else ""
                }
                renderMode(false)
                modes.setOnCheckedChangeListener { _, selected -> renderMode(selected == drawing) }
                prompt.getButton(DialogInterface.BUTTON_NEGATIVE).setOnClickListener { dismiss() }
                prompt.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
                    editor.setText("")
                    editor.error = null
                    editor.requestFocus()
                }
                submit.setOnClickListener {
                    if (!prompt.isShowing || !usable()) return@setOnClickListener dismiss()
                    val draw = modes.checkedRadioButtonId == drawing
                    val text = editor.text.toString().trim()
                    if (text.isEmpty()) {
                        editor.error = if (draw) "请描述想生成的画面" else "请输入问题"
                        editor.requestFocus()
                        return@setOnClickListener
                    }
                    val callback = pending.getAndSet(null) ?: return@setOnClickListener
                    dismiss()
                    callback(text, draw)
                }
            } catch (error: Exception) {
                dismiss()
                HLog.e("[Hchat:问小微＋] 打开输入框失败", error)
                Toast.makeText(host.application, "问小微＋暂未打开，请重试", Toast.LENGTH_SHORT).show()
            }
        }

        fun close() {
            // Revoke immediately, even if a tap is queued ahead of the UI-thread teardown.
            if (pending.getAndSet(null) != null) host.runOnUiThread { dismiss() }
        }

        private fun dismiss() {
            pending.set(null)
            val prompt = dialog ?: return
            dialog = null
            host.application.unregisterActivityLifecycleCallbacks(this)
            prompt.setOnDismissListener(null)
            try {
                if (prompt.isShowing) prompt.dismiss()
            } catch (error: RuntimeException) {
                HLog.e("[Hchat:问小微＋] 关闭输入框失败", error)
            }
        }

        override fun onActivityDestroyed(activity: Activity) { if (activity === host) dismiss() }
        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    }
}
