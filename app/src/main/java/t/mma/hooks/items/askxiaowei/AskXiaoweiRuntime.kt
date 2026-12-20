package t.mma.hooks.items.askxiaowei

import android.app.Activity
import android.widget.Toast
import java.util.concurrent.atomic.AtomicReference
import t.mma.hooks.api.message.WeChatAskXiaoweiApi
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.FeatureResourceScope
import t.mma.utils.HLog

internal class AskXiaoweiRuntime(
    private val context: FeatureContext,
    private val scope: FeatureResourceScope
) : AutoCloseable {
    private class Draft { @Volatile var dialog: AutoCloseable? = null }
    private val pending = AtomicReference<Draft?>()
    private var installed = false

    private fun active() = !scope.isClosed() && AskXiaoweiSettings.isEnabled(context.hostContext())

    @Synchronized fun install(): Boolean {
        if (installed || scope.isClosed()) return true
        val handle = WeChatAskXiaoweiApi(context, ::active, ::edit, ::unavailable).install() ?: return false
        scope.register { handle.close() }
        installed = true
        return true
    }

    private fun edit(activity: Activity, text: String, submit: (String) -> Boolean) {
        if (!active()) return
        val draft = Draft()
        pending.getAndSet(draft)?.dialog?.close()
        draft.dialog = AskXiaoweiDialog.show(activity, text) { input, draw ->
            if (!pending.compareAndSet(draft, null)) return@show
            try {
                val trimmed = input.trim()
                if (trimmed.isEmpty() || !active()) return@show
                val question = if (draw) "请根据以下描述生成一张图片：\n$trimmed" else trimmed
                if (!submit(question)) unavailable()
            } catch (error: Throwable) {
                HLog.e("[Hchat:AskXiaowei] 打开微信小微失败 ${error.javaClass.simpleName}", null)
                unavailable()
            }
        }
        if (pending.get() !== draft || !active()) draft.dialog?.close()
    }

    private fun unavailable() {
        if (!scope.isClosed()) Toast.makeText(context.hostContext(), "问小微＋暂不可用，请重新长按消息", Toast.LENGTH_SHORT).show()
    }

    override fun close() { pending.getAndSet(null)?.dialog?.close() }
}
