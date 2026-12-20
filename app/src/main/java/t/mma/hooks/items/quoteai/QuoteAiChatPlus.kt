package t.mma.hooks.items.quoteai

import android.app.Activity
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import t.mma.hooks.api.core.WeChatApis
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.util.concurrent.atomic.AtomicBoolean

/** Only the user's visible plus button. WeChat owns the tools, eligibility and consent UI. */
internal object QuoteAiChatPlus {
    private const val FOOTER = "com.tencent.mm.pluginsdk.ui.chat.ChatFooter"
    private const val PANEL = "com.tencent.mm.pluginsdk.ui.chat.AppPanel"
    private const val PLUS_8080 = 0x7f0a0f5f
    private val reported = AtomicBoolean()

    private inline fun checked(action: () -> Boolean): Boolean = try { action() } catch (error: Throwable) {
        if (reported.compareAndSet(false, true)) runCatching { HLog.e("[Hchat:QuoteAi] 检查聊天输入栏失败", error) }
        false
    }

    fun supported(): Boolean = checked {
        val version = WeChatApis.version()?.current() ?: return false
        version.packageName == "com.tencent.mm" && version.versionName == "8.0.80" && version.versionCode == 3220L
    }

    // A LauncherUI may still cache the last chat while displaying the home page.
    private fun footer(activity: Activity, talker: String, verifyContext: Boolean): ViewGroup? {
        if (talker.isBlank() || activity.isFinishing || activity.isDestroyed) return null
        val root = activity.window?.decorView ?: return null
        if (!root.isAttachedToWindow || root.windowToken == null) return null
        val queue = ArrayDeque<View>()
        queue.add(root)
        var match: ViewGroup? = null
        while (queue.isNotEmpty()) {
            val view = queue.removeFirst() as? ViewGroup ?: continue
            if (view.visibility != View.VISIBLE || view.alpha <= 0f) continue
            if (view.javaClass.name == FOOTER) {
                if (!view.isAttachedToWindow || !view.isShown || !view.getGlobalVisibleRect(Rect())) continue
                if (match != null || view.windowToken != root.windowToken) return null
                match = view
            } else for (i in 0 until view.childCount) queue.add(view.getChildAt(i))
        }
        val owner = match ?: return null
        if (verifyContext) {
            val chat = KavaReflector.invokeMethod(owner, "getChattingContext") ?: return null
            if (KavaReflector.invokeMethod(chat, "c") != talker) return null
        }
        return owner
    }

    fun inChat(activity: Activity, talker: String): Boolean = checked {
        footer(activity, talker, verifyContext = supported()) != null
    }

    /** Synchronous, once per explicit click. True only means already expanded or click dispatched. */
    fun expand(activity: Activity, talker: String): Boolean = checked {
        if (!supported()) return false
        val owner = footer(activity, talker, verifyContext = true) ?: return false
        val panel = KavaReflector.invokeMethod(owner, "getAppPanel") as? View ?: return false
        if (panel.javaClass.name != PANEL) return false
        val type = KavaReflector.invokeMethod(owner, "getPanelType") as? Int ?: return false
        if (type == 3 || (panel.isShown && panel.getGlobalVisibleRect(Rect()))) return true
        val button = KavaReflector.readField(owner, "B") as? ImageButton ?: return false
        if (button !== owner.findViewById<View>(PLUS_8080) || !button.isAttachedToWindow ||
            button.windowToken != owner.windowToken || !button.isShown || !button.getGlobalVisibleRect(Rect()) ||
            button.alpha <= 0f || !button.isEnabled || !button.isClickable || !button.hasOnClickListeners()) return false
        button.performClick()
    }
}
