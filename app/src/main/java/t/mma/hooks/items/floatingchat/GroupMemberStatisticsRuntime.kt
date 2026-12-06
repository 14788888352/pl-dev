package t.mma.hooks.items.floatingchat

import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.model.WeChatContact
import t.mma.hooks.api.ui.WeChatChatPageApi
import t.mma.utils.HLog
import java.lang.ref.WeakReference
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Future
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** One visible room, one running read and at most one queued replacement. No disk cache. */
internal class GroupMemberStatisticsRuntime(private val changed: () -> Unit) : AutoCloseable {
    companion object {
        const val KEY = "floating_chat_header_member_statistics_enabled"
        const val COLOR_KEY = "floating_chat_header_member_statistics_color"
        const val HEADER_COLOR_KEY = "floating_chat_header_capsule_color"
        const val DEFAULT_HEADER_COLOR = 0xE6F7F7F7.toInt()
        const val FRIENDS_ONLY_KEY = "floating_chat_header_member_statistics_friends_only"
        const val DEFAULT_COLOR = 0xB3F7F7F7.toInt()

        fun loadGroupMembers(groupId: String, friendsOnly: Boolean, callback: (List<WeChatContact>?, Throwable?) -> Unit) {
            Thread({
                val result = runCatching {
                    val members = WeChatApis.contacts()?.getGroupMembers(groupId)
                        ?: throw IllegalStateException("群成员接口不可用")
                    if (friendsOnly) members.filter { it.isFriend() } else members
                }
                Handler(Looper.getMainLooper()).post {
                    callback(result.getOrNull(), result.exceptionOrNull())
                }
            }, "Hchat-GroupMemberList").apply { priority = Thread.MIN_PRIORITY }.start()
        }
    }
    private val main = Handler(Looper.getMainLooper())
    private var executor: ThreadPoolExecutor? = null
    private var task: Future<*>? = null
    private var header = WeakReference<ViewGroup>(null)
    private var room = ""
    private var generation = 0L
    private var closed = false
    private var text: String? = null
    private var friendsOnly = false
    private var pageApi: WeChatChatPageApi? = null
    private var subscription: WeChatChatPageApi.Subscription? = null
    private val detach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) { if (header.get() === view) reset() }
    }

    fun bind(view: ViewGroup, enabled: Boolean, friendsOnly: Boolean = false): String? {
        this.friendsOnly = friendsOnly
        if (closed) return null
        if (!enabled) { stop(); return null }
        val api = WeChatApis.chatPage()
        if (pageApi !== api) {
            subscription?.unsubscribe()
            pageApi = api
            subscription = api?.subscribe { event ->
                main.post {
                    if (!closed) {
                        if (event.isExit()) reset()
                        changed()
                    }
                }
            }
        }
        val current = api?.currentTalker().orEmpty()
        if (!current.endsWith("@chatroom") && !current.endsWith("@im.chatroom")) {
            reset()
            return null
        }
        if (room == current && header.get() === view) return text
        reset()
        room = current
        header = WeakReference(view)
        view.addOnAttachStateChangeListener(detach)
        text = "男 — · 女 — · 未知 — · 好友 —"
        val ticket = generation
        val worker = executor ?: ThreadPoolExecutor(2, 2, 15, TimeUnit.SECONDS,
            ArrayBlockingQueue<Runnable>(1), { runnable ->
                Thread(runnable, "Hchat-GroupStatistics").apply { priority = Thread.MIN_PRIORITY }
            }).apply { allowCoreThreadTimeOut(true) }.also { executor = it }
        task = worker.submit {
            val result = try { WeChatApis.contacts()?.getGroupMemberStatistics(current) }
            catch (error: Throwable) { HLog.e("[Hchat:群员性别好友统计] 读取失败", error); null }
            if (!Thread.currentThread().isInterrupted) main.post {
                if (closed || generation != ticket || room != current || header.get()?.isAttachedToWindow != true) return@post
                text = result?.let { "男 ${it.male} · 女 ${it.female} · 未知 ${it.unknown} · 好友 ${it.friends}" }
                    ?: "群员统计暂不可用"
                task = null
                changed()
            }
        }
        return text
    }

    fun loadMembers(onLoaded: (List<WeChatContact>?, Throwable?) -> Unit) {
        val current = room
        if (current.isBlank()) {
            main.post { onLoaded(null, IllegalStateException("当前会话不是群聊")) }
            return
        }
        val ticket = generation
        val worker = executor ?: ThreadPoolExecutor(2, 2, 15, TimeUnit.SECONDS,
            ArrayBlockingQueue<Runnable>(1), { runnable ->
                Thread(runnable, "Hchat-GroupStatistics").apply { priority = Thread.MIN_PRIORITY }
            }).apply { allowCoreThreadTimeOut(true) }.also { executor = it }
        try {
            worker.execute {
                val result = runCatching {
                    val members = WeChatApis.contacts()?.getGroupMembers(current)
                        ?: throw IllegalStateException("群成员接口不可用")
                    if (friendsOnly) members.filter { it.isFriend() } else members
                }
                if (!Thread.currentThread().isInterrupted) main.post {
                    if (!closed && generation == ticket && room == current && header.get()?.isAttachedToWindow == true) {
                        onLoaded(result.getOrNull(), result.exceptionOrNull())
                    }
                }
            }
        } catch (error: java.util.concurrent.RejectedExecutionException) {
            main.post { if (!closed && generation == ticket && room == current) onLoaded(null, error) }
        }
    }

    private fun reset() {
        generation++
        task?.cancel(true)
        task = null
        executor?.queue?.clear()
        header.get()?.removeOnAttachStateChangeListener(detach)
        header.clear()
        room = ""
        text = null
    }
    fun stop() {
        reset()
        subscription?.unsubscribe()
        subscription = null
        pageApi = null
        executor?.shutdownNow()
        executor = null
        main.removeCallbacksAndMessages(null)
    }
    override fun close() { if (!closed) { closed = true; stop() } }
}
