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
    }
    private val main = Handler(Looper.getMainLooper())
    private var executor: ThreadPoolExecutor? = null
    private var task: Future<*>? = null
    private var memberTask: Future<*>? = null
    private var loadingMembers = false
    private var header = WeakReference<ViewGroup>(null)
    private var room = ""
    private var generation = 0L
    private var closed = false
    private var text: String? = null
    private var friendsOnly = false
    private var pageApi: WeChatChatPageApi? = null
    private var subscription: WeChatChatPageApi.Subscription? = null
    private var memberGeneration = 0L
    private var subscriptionGeneration = 0L
    private val detach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            if (!closed && header.get() === view) changed()
        }
        override fun onViewDetachedFromWindow(view: View) {
            // Reparenting is not a room exit. Keep statistics and the in-flight read.
            if (header.get() === view) cancelMembers()
        }
    }
    private fun cancelMembers() {
        memberGeneration++
        memberTask?.cancel(true)
        memberTask = null
        loadingMembers = false
    }
    private fun moveHeader(view: ViewGroup) {
        if (header.get() === view) return
        cancelMembers()
        header.get()?.removeOnAttachStateChangeListener(detach)
        header = WeakReference(view)
        view.addOnAttachStateChangeListener(detach)
    }

    fun bind(view: ViewGroup, enabled: Boolean, friendsOnly: Boolean = false): String? {
        this.friendsOnly = friendsOnly
        if (closed) return null
        if (!enabled) { stop(); return null }
        val api = WeChatApis.chatPage() ?: return null
        if (pageApi !== api) {
            reset()
            subscription?.unsubscribe()
            pageApi = api
            val subscriptionTicket = ++subscriptionGeneration
            subscription = api?.subscribe { event ->
                main.post {
                    if (!closed && subscriptionGeneration == subscriptionTicket && pageApi === api) {
                        // A delayed exit for the previous room must not erase a new binding.
                        if (event.isExit() && (event.talker.isBlank() || event.talker == room)) reset()
                        changed()
                    }
                }
            }
        }
        val current = api?.currentTalker().orEmpty()
        // Unknown identity never exposes the previous room, but does not destroy
        // its valid snapshot during a transient API gap. Explicit exit still resets.
        if (current.isBlank()) return null
        if (!current.endsWith("@chatroom") && !current.endsWith("@im.chatroom")) {
            reset()
            return null
        }
        if (room == current) {
            moveHeader(view)
            return text
        }
        reset()
        room = current
        moveHeader(view)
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
                if (closed || generation != ticket || room != current) return@post
                // Detached headers can reattach after completion; publish into room memory.
                text = result?.let { "男 ${it.male} · 女 ${it.female} · 未知 ${it.unknown} · 好友 ${it.friends}" }
                    ?: text?.takeIf { it != "男 — · 女 — · 未知 — · 好友 —" }
                    ?: "群员统计暂不可用"
                task = null
                changed()
            }
        }
        return text
    }

    fun loadMembers(onLoaded: (List<WeChatContact>?, Throwable?) -> Unit) {
        if (closed || loadingMembers) return
        val current = room
        val owner = header.get()
        if (current.isBlank() || owner?.isAttachedToWindow != true) return
        loadingMembers = true
        val ticket = generation
        val memberTicket = ++memberGeneration
        val onlyFriends = friendsOnly
        val worker = executor ?: ThreadPoolExecutor(2, 2, 15, TimeUnit.SECONDS,
            ArrayBlockingQueue<Runnable>(1), { runnable ->
                Thread(runnable, "Hchat-GroupStatistics").apply { priority = Thread.MIN_PRIORITY }
            }).apply { allowCoreThreadTimeOut(true) }.also { executor = it }
        try {
            memberTask = worker.submit {
                val result = runCatching {
                    val members = WeChatApis.contacts()?.getGroupMembers(current)
                        ?: throw IllegalStateException("群成员接口不可用")
                    if (onlyFriends) members.filter { it.isFriend() } else members
                }
                if (!Thread.currentThread().isInterrupted) main.post {
                    if (closed || generation != ticket || memberGeneration != memberTicket || room != current) return@post
                    loadingMembers = false
                    memberTask = null
                    if (header.get() !== owner || !owner.isAttachedToWindow || pageApi?.currentTalker() != current) return@post
                    FriendDirectDialogs.guard("成员列表回调") {
                        onLoaded(result.getOrNull(), result.exceptionOrNull())
                    }
                }
            }
        } catch (error: java.util.concurrent.RejectedExecutionException) {
            loadingMembers = false
            FriendDirectDialogs.guard("成员读取繁忙") { onLoaded(null, error) }
        }
    }

    private fun reset() {
        generation++
        task?.cancel(true)
        task = null
        cancelMembers()
        executor?.queue?.clear()
        header.get()?.removeOnAttachStateChangeListener(detach)
        header.clear()
        room = ""
        text = null
    }
    fun stop() {
        subscriptionGeneration++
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
