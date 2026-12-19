package t.mma.hooks.api.ui

class WeChatLifecycleApi {
    class Event(val activityName: String, val resume: Boolean = true) {
        fun isResume(): Boolean = resume
        fun isChatting(): Boolean = activityName.contains("Chatting")
    }
    fun interface Listener { fun onEvent(event: Event) }
    inner class Subscription(private val listener: Listener) {
        fun unsubscribe() { listeners.remove(listener) }
    }
    private val listeners = linkedSetOf<Listener>()
    fun subscribe(listener: Listener): Subscription { listeners.add(listener); return Subscription(listener) }
    fun emit(event: Event) { listeners.toList().forEach { it.onEvent(event) } }
}
