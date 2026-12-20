package t.mma.hooks.api.contact

class WeChatAccountApi {
    var live = "account-A"
    var reads = 0
    var identity: (() -> String)? = null
    fun getSelfProfileField(field: Int): String {
        check(field == FIELD_WXID)
        reads++
        return identity?.invoke() ?: live
    }
    fun selfWxId(): String = error("cached identity must never be used")
    companion object { const val FIELD_WXID = 2 }
}

class WeChatChatroomChangeApi {
    class ChatroomChange(private val room: String, private val op: String = "update") {
        fun chatroomId(): String = room
        fun operation(): String = op
    }
    fun interface Listener { fun onChatroomChanged(change: ChatroomChange?) }
    inner class Subscription(private val listener: Listener) {
        var active = true
        fun unsubscribe() { active = false; listeners.remove(listener) }
        fun isActive(): Boolean = active
    }
    var available = true
    var failSubscribe = false
    var onSubscribe: (() -> Unit)? = null
    private val listeners = linkedSetOf<Listener>()
    private val subscriptions = arrayListOf<Subscription>()
    val historicalListeners = arrayListOf<Listener>()
    fun isAvailable(): Boolean = available
    fun subscribe(listener: Listener): Subscription? {
        if (failSubscribe) return null
        listeners.add(listener)
        historicalListeners.add(listener)
        onSubscribe?.invoke()
        return Subscription(listener).also { subscriptions.add(it) }
    }
    fun emit(room: String, operation: String = "update") {
        val event = ChatroomChange(room, operation)
        listeners.toList().forEach { it.onChatroomChanged(event) }
    }
    fun activeCount(): Int = listeners.size
    fun invalidateSubscriptions() { subscriptions.toList().forEach { it.unsubscribe() } }
}
