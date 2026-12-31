package t.mma.hooks.api.runtime

class WeChatDatabaseListenerApi {
    class Subscription { fun unsubscribe() {} }
    class Change(val table: String, val values: Map<String, Any>?)
    fun install() {}
    fun subscribe(changed: (Change) -> Unit) = Subscription()
}
