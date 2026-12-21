package t.mma.hooks.items.mentionextension

import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import t.mma.hooks.api.ui.NativeChatInputFocus
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.items.script.ScriptSendButtonHook
import t.mma.ui.miuix.VoiceForwardMiuixDialog
import t.mma.utils.HLog
import t.mma.utils.KavaReflector

/** One confirmed recipient set, on one native editor. No sentinel text and no pending global talker. */
internal class NativeMentionDraft private constructor(
    private val target: NativeChatInputFocus.Target,
    private val root: FrameLayout,
    private val button: View,
    private val valid: () -> Boolean,
    private val finish: () -> Unit
) : VoiceForwardMiuixDialog.DialogHandle, View.OnAttachStateChangeListener {
    companion object {
        fun install(context: FeatureContext): Boolean = ScriptSendButtonHook.installDraftClick(context)

        fun capture(pressed: View, valid: () -> Boolean, finish: () -> Unit): NativeMentionDraft? {
            val footer = NativeChatInputFocus.footerFor(pressed) ?: return null
            val target = NativeChatInputFocus.capture(footer) ?: return null
            val root = target.root as? FrameLayout ?: return null
            val button = ScriptSendButtonHook.draftButton(footer) ?: return null
            return NativeMentionDraft(target, root, button, valid, finish)
        }
    }

    private var closed = false
    private var sending = false
    private var nextAttempt = 0L
    private var bar: View? = null
    private var subscription: ScriptSendButtonHook.Subscription? = null
    private val footer get() = target.footer
    private val coords = IntArray(2)
    private val layout = ViewTreeObserver.OnGlobalLayoutListener {
        if (!current() || bar?.parent !== root) close()
    }
    private val draw = ViewTreeObserver.OnPreDrawListener { align(); true }
    private val window = ViewTreeObserver.OnWindowFocusChangeListener { focused -> if (!focused) close() }

    override fun isShowing() = !closed
    override fun onViewAttachedToWindow(view: View) = Unit
    override fun onViewDetachedFromWindow(view: View) = close()

    private fun current() = !closed && target.isCurrent() && root.hasWindowFocus() &&
        button.isAttachedToWindow && ScriptSendButtonHook.draftButton(footer) === button &&
        runCatching { valid() }.getOrDefault(false)

    fun resume(title: String, count: Int, submit: (String) -> Boolean) {
        if (closed || !target.isCurrent()) { close(); return }
        if (subscription != null) return
        // Reserve the native button and Enter before the first frame after picker dismissal.
        subscription = ScriptSendButtonHook.bindDraft(footer) { bar == null || send(submit) }
        if (subscription == null) {
            hint("原生输入栏已变化，请重新选择成员"); close(); return
        }
        footer.addOnAttachStateChangeListener(this)
        button.addOnAttachStateChangeListener(this)
        root.postOnAnimation {
            try {
                if (!current() || NativeChatInputFocus.footerFor(footer) !== footer) {
                    close(); return@postOnAnimation
                }
                val chip = createBar(title, count) { send(submit) }
                bar = chip
                root.addView(chip, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.LEFT))
                root.viewTreeObserver.addOnWindowFocusChangeListener(window)
                root.viewTreeObserver.addOnGlobalLayoutListener(layout)
                root.viewTreeObserver.addOnPreDrawListener(draw)
                target.request { current() }
                align()
            } catch (error: Throwable) {
                close()
                HLog.e("[Hchat:艾特拓展] 恢复原生输入失败", error)
            }
        }
    }

    private fun align() {
        val chip = bar ?: return
        // Anchor to the actual editor, including a floating/transformed footer, not screen height or IME size.
        val anchor = if (target.holder.isShown) target.holder else footer
        anchor.getLocationInWindow(coords)
        val x = coords[0]; val y = coords[1]
        root.getLocationInWindow(coords)
        val left = (x - coords[0]).coerceIn(0, (root.width - chip.width).coerceAtLeast(0)).toFloat()
        val top = (y - coords[1] - chip.height - dp(6)).coerceIn(0, (root.height - chip.height).coerceAtLeast(0)).toFloat()
        if (chip.x != left) chip.x = left
        if (chip.y != top) chip.y = top
    }

    private fun dp(value: Int) = (root.resources.displayMetrics.density * value + 0.5f).toInt()

    private fun createBar(title: String, count: Int, send: () -> Unit): View {
        val dark = root.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        fun action(label: String, color: Int, click: () -> Unit) = TextView(root.context).apply {
            text = label; textSize = 14f; gravity = Gravity.CENTER
            setTextColor(color)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setOnClickListener { click() }
            isFocusable = false
        }
        return LinearLayout(root.context).apply {
            background = GradientDrawable().apply {
                setColor(if (dark) 0xff272727.toInt() else 0xffffffff.toInt())
                cornerRadius = dp(16).toFloat()
            }
            elevation = dp(5).toFloat()
            // The native send button is hidden for empty text. This action deliberately uses the same submit path.
            addView(action("$title · $count 人 · 发送", if (dark) 0xff63da94.toInt() else 0xff08783d.toInt(), send))
            addView(action("取消", if (dark) 0xffeeeeee.toInt() else 0xff343434.toInt()) { close() })
        }
    }

    private fun hint(text: String) = Toast.makeText(root.context, text, Toast.LENGTH_SHORT).show()

    /** True consumes the click even on rejection. Only an expired owner passes through ordinary send. */
    private fun send(submit: (String) -> Boolean): Boolean {
        if (sending) return true
        if (!current()) {
            // A stale room/mode belongs to the normal handler. A transient ownership lookup
            // failure in this same draft must never turn a hidden send into a public message.
            val expired = closed || !runCatching { valid() }.getOrDefault(true)
            close()
            return !expired
        }
        if (SystemClock.uptimeMillis() < nextAttempt) return true
        sending = true
        try {
            // AppMsg cannot carry an existing native quote or visible mention spans losslessly.
            fun read(name: String) = KavaReflector.invokeOrThrow(
                KavaReflector.findMethodRecursive(footer.javaClass, name), footer)
            if (read("getQuoteMsgInfo") != null || !(read("getAtSomebody") as? String).isNullOrBlank() ||
                !(read("getAtSomebodyList") as? List<*>).isNullOrEmpty()) {
                hint("请先移除原生引用或公开艾特，或取消此次隐藏艾特")
                return true
            }
            // Enter-to-send may rebuild the Editable immediately before n.performClick().
            val editable = target.text() ?: return true
            val body = editable.toString()
            nextAttempt = SystemClock.uptimeMillis() + 400L
            if (submit(body)) {
                try {
                    if (current() && target.text() === editable && body.contentEquals(editable)) editable.clear()
                } finally { close() }
            }
        } catch (error: Throwable) {
            HLog.e("[Hchat:艾特拓展] 原生输入提交异常", error)
            hint("请确认发送结果，原生正文已保留")
        } finally { sending = false }
        return true
    }

    override fun close() {
        if (closed) return
        closed = true
        subscription?.unsubscribe(); subscription = null
        footer.removeOnAttachStateChangeListener(this)
        button.removeOnAttachStateChangeListener(this)
        root.viewTreeObserver.takeIf { it.isAlive }?.let {
            it.removeOnGlobalLayoutListener(layout)
            it.removeOnPreDrawListener(draw)
            it.removeOnWindowFocusChangeListener(window)
        }
        val old = bar; bar = null
        if (old?.parent === root) root.removeView(old)
        finish()
    }
}
