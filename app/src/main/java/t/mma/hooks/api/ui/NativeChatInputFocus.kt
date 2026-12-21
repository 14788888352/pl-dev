package t.mma.hooks.api.ui

import android.graphics.Rect
import android.text.Editable
import android.text.Selection
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import t.mma.hooks.api.core.WeChatApis
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.util.WeakHashMap

/** Main-thread bridge shared by quote and avatar selection. No global last-activity/footer fallback. */
internal object NativeChatInputFocus {
    private const val FOOTER = "com.tencent.mm.pluginsdk.ui.chat.ChatFooter"
    private const val TEXT = 1
    private val requests = WeakHashMap<View, Any>()

    fun footerFor(anchor: View): View? {
        if (!anchor.isAttachedToWindow || !anchor.hasWindowFocus() || !anchor.isShown) return null
        val root = anchor.rootView
        val type = KavaReflector.loadClass(FOOTER, anchor.context.classLoader) ?: return null
        val bounds = Rect()
        var found: View? = null
        fun visit(view: View): Boolean {
            if (view.visibility != View.VISIBLE || view.alpha <= 0f) return true
            if (view is ViewGroup) {
                if (type.isInstance(view)) {
                    if (view.windowToken === anchor.windowToken && view.getGlobalVisibleRect(bounds)) {
                        if (found != null) return false
                        found = view
                    }
                } else for (index in 0 until view.childCount) if (!visit(view.getChildAt(index))) return false
            }
            return true
        }
        return if (visit(root)) found else null
    }

    /** Capture before the quote transition or the member picker takes focus. */
    fun capture(footer: View): Target? = runCatching {
        val holder = KavaReflector.readField(footer, "m") as? View ?: return null
        // 3180/3220: bkk is MMFlexEditText; the other MMEditText is the voice popup.
        if (holder.id == View.NO_ID || holder.resources.getResourceEntryName(holder.id) != "bkk") return null
        val text = editable(holder) ?: return null
        Target(footer, holder, text).takeIf { it.isCurrent() }
    }.onFailure { HLog.e("[Hchat:原生输入] 读取主编辑器失败", it) }.getOrNull()

    private fun editable(view: View) = KavaReflector.invokeMethod(view, "getText") as? Editable

    private fun editor(view: View, text: Editable): View? {
        if (!view.isShown || !view.isEnabled) return null
        if (view.onCheckIsTextEditor() && editable(view) === text) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) {
            editor(view.getChildAt(index), text)?.let { return it }
        }
        return null
    }

    internal class Target(val footer: View, val holder: View, private val initial: Editable) {
        val root: View = footer.rootView
        private val token = footer.windowToken
        private val start = Selection.getSelectionStart(initial)
        private val end = Selection.getSelectionEnd(initial)
        private val snapshot = initial.toString()

        fun isCurrent(): Boolean = token != null && footer.isAttachedToWindow && footer.isShown &&
            footer.rootView === root && footer.windowToken === token && holder.isAttachedToWindow &&
            holder.rootView === root && KavaReflector.readField(footer, "m") === holder

        fun text(): Editable? = editable(holder)

        /** Never replace a Spannable or emulate a click: either can destroy native spans/selection. */
        fun request(valid: () -> Boolean) {
            val request = Any()
            requests[root] = request
            var focused: View? = null
            var previousFocus: View? = null
            fun attempt(pass: Int) {
                try {
                    if (requests[root] !== request || !isCurrent() || !footer.hasWindowFocus() || !valid()) return
                    if (pass == 0) {
                        switchToKeyboard(footer)
                        previousFocus = root.findFocus()
                    } else if (KavaReflector.invokeMethod(footer, "getMode") != TEXT ||
                        (KavaReflector.invokeMethod(footer, "getPanelType") as? Int ?: 0) in 2..4) return
                    val content = text() ?: return
                    val input = editor(holder, content)
                    if (focused != null && (input !== focused || input?.hasFocus() != true)) return
                    if (pass > 0 && root.findFocus()?.let { it !== previousFocus && it !== input } == true) return
                    val alreadyFocused = input?.hasFocus() == true
                    // Retries preserve the current caret, not the position before the quote.
                    val original = pass == 0 && content === initial && snapshot.contentEquals(content)
                    val from = if (original) start else Selection.getSelectionStart(content)
                    val to = if (original) end else Selection.getSelectionEnd(content)
                    if (input != null && (alreadyFocused || input.requestFocus())) {
                        if (!alreadyFocused && content === text() && from in 0..content.length && to in 0..content.length &&
                            (Selection.getSelectionStart(content) != from || Selection.getSelectionEnd(content) != to)) {
                            Selection.setSelection(content, from, to)
                        }
                        focused = input
                        val ime = input.context.getSystemService(InputMethodManager::class.java)
                        if (ime?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT) == true) return
                    }
                    when (pass) {
                        0 -> root.postOnAnimation { attempt(1) }
                        1 -> root.postDelayed({ attempt(2) }, 80L)
                    }
                } catch (error: Throwable) { HLog.e("[Hchat:原生输入] 唤起键盘失败", error) }
            }
            attempt(0)
        }
    }

    private fun switchToKeyboard(footer: View) {
        if (KavaReflector.invokeMethod(footer, "getMode") != TEXT) {
            val mode = KavaReflector.findMethodRecursive(footer.javaClass, "setMode", Integer.TYPE) ?: return
            KavaReflector.invokeOrThrow(mode, footer, TEXT)
        }
        // setMode(1) alone does not switch the emoji/tools panel for an empty draft.
        val version = WeChatApis.version() ?: return
        if (!(version.versionName() == "8.0.78" && version.versionCode() == 3180L ||
                version.versionName() == "8.0.80" && version.versionCode() == 3220L)) return
        if (KavaReflector.invokeMethod(footer, "getPanelType") == TEXT) return
        val panel = KavaReflector.findMethodRecursive(footer.javaClass, "Q", Integer.TYPE,
            java.lang.Boolean.TYPE, Integer.TYPE)?.takeIf { it.returnType == Void.TYPE } ?: return
        KavaReflector.invokeOrThrow(panel, footer, TEXT, true, -1)
    }
}
