package t.mma.hooks.api

// Namespace containers keep both production import paths available in the single
// fixture source already compiled by run_script_lifecycle_tests.cjs.
object core {
    class TestMessage(val id: Long, val kind: String = "text")
    class MessageStore {
        fun getMessageById(id: Long): TestMessage? = null
        fun getMessageBySvrId(talker: String, id: Long): TestMessage? = null
        fun getMessageBySvrId(id: Long): TestMessage? = null
    }
    class MessageApi {
        val changes = message.WeChatMessageChangeApi()
        fun changes() = changes
        fun store(): MessageStore? = null
    }
    object WeChatApis {
        private val api = MessageApi()
        fun message() = api
    }
}

object message {
    class WeChatMessageChangeApi {
        class Change(val message: core.TestMessage?)
        fun interface Listener { fun onMessageChanged(change: Change) }
        inner class Subscription(private val listener: Listener) {
            @Volatile private var active = true
            fun unsubscribe() {
                if (!active) return
                active = false
                listeners.remove(listener)
            }
        }
        private val listeners = java.util.concurrent.CopyOnWriteArrayList<Listener>()
        var isInstalled = false
        fun isAvailable() = true
        fun install() { isInstalled = true }
        fun subscribe(listener: Listener): Subscription? {
            listeners.addIfAbsent(listener)
            return Subscription(listener)
        }
        fun unsubscribe(listener: Listener) { listeners.remove(listener) }
        fun emit(id: Long, kind: String = "text") {
            val change = Change(core.TestMessage(id, kind))
            listeners.forEach { it.onMessageChanged(change) }
        }
    }
}
