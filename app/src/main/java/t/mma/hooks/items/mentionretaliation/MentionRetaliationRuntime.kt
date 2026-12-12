package t.mma.hooks.items.mentionretaliation

import android.content.Context
import t.mma.hooks.api.contact.WeChatAccountApi
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.core.FeatureResourceScope
import t.mma.preferences.HchatStorage
import t.mma.utils.HLog
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal class MentionRetaliationRuntime(private val context: Context, private val resources: FeatureResourceScope) {
    private val startedAt = System.currentTimeMillis()
    private val ai = MentionRetaliationAiClient()
    private val seenStore = HchatStorage.runtimePreferences(context, "Hchat_mention_retaliation_seen")
    private val worker = ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(32),
        ThreadFactory { task -> Thread(task, "Hchat-MentionRetaliation").apply { isDaemon = true } }
    ).apply { allowCoreThreadTimeOut(true) }
    private val engine = MentionRetaliationEngine(object : MentionRetaliationEngine.Ports {
        override fun now() = System.currentTimeMillis()
        // selfWxId() is cached by the shared account service. A live field read prevents cross-account sends.
        override fun selfId() = WeChatApis.account()?.getSelfProfileField(WeChatAccountApi.FIELD_WXID).orEmpty().trim()
        override fun config() = MentionRetaliationSettings.load(context)
        override fun seen(key: String) = seenStore.contains(key)
        override fun reserve(key: String, at: Long): Boolean {
            if (resources.isClosed() || seenStore.contains(key)) return false
            val editor = seenStore.edit()
            // Bounded persistent server identities; older records are already outside freshness limits.
            val entries = seenStore.all.entries
            val retained = entries.count { ((it.value as? Long) ?: 0L) >= at - 600_000L }
            entries.forEach { entry ->
                if (((entry.value as? Long) ?: 0L) < at - 600_000L) editor.remove(entry.key)
            }
            // Never evict a still-fresh identity to make room: a replay must remain a no-op.
            if (retained >= 4_096) { editor.commit(); return false }
            return editor.putLong(key, at).commit()
        }
        override fun generate(config: MentionRetaliationConfig, content: String) = ai.generate(config, content)
        override fun send(group: String, sender: String, text: String, hidden: Boolean): Boolean {
            if (resources.isClosed()) return false
            val api = WeChatApis.message().sender() ?: return false
            return if (hidden) api.sendTextWithAtList(group, text, listOf(sender)) else api.sendAt(group, sender, text)
        }
        override fun report(stage: String, error: Throwable?) { HLog.e("[Hchat:恶意艾特反击] $stage", error) }
    }, startedAt)
    private var observing = false

    init {
        resources.register {
            engine.close()
            // Drop queued tasks; an already-entered host send is never interrupted or retried.
            worker.queue.clear()
            worker.shutdown()
            ai.close()
        }
    }

    @Synchronized fun install(): Boolean {
        if (resources.isClosed()) return true
        if (observing) return true
        val observer = WeChatApis.message().observe() ?: return false
        if (!observer.isAvailable) return false
        val api = WeChatApis.message().sender() ?: return false
        if (!api.canSendAt()) return false
        val subscription = observer.subscribe { observed ->
            if (!resources.isClosed() && !observed.outgoing &&
                (observed.source == "add_msg" || observed.source == "message_db")) {
                val message = observed.message
                if (message != null && message.isIncoming() && message.isGroupChat() &&
                    message.msgSvrId > 0 && t.mma.hooks.api.model.WeChatMessage.parseAtUserList(message.msgSource).isNotEmpty()) {
                    // The shared observer embeds a cached account ID. Bind this receive event to
                    // the live account instead; queued work must still match it at execution/send.
                    val receiveSelf = WeChatApis.account()
                        ?.getSelfProfileField(WeChatAccountApi.FIELD_WXID).orEmpty().trim()
                    if (receiveSelf.isNotBlank()) {
                        val bound = t.mma.hooks.api.model.WeChatMessage(
                            message.msgId, message.msgSvrId, message.type, message.status, message.isSend,
                            message.createTime, message.talker, message.content, message.imagePath,
                            message.reserved, message.translatedContent, message.flag, message.msgSource, receiveSelf
                        )
                        try { worker.execute { if (!resources.isClosed()) engine.handle(bound) } }
                        catch (error: RejectedExecutionException) {
                            if (!resources.isClosed()) HLog.e("[Hchat:恶意艾特反击] 消息队列已满，本条已跳过", error)
                        }
                    }
                }
            }
        } ?: return false
        resources.register { subscription.unsubscribe() }
        observing = true
        return true
    }
}
