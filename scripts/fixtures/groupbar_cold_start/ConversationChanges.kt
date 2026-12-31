package t.mma.hooks.api.conversation

class WeChatConversationChangeApi {
    class Subscription { fun unsubscribe() {} }
    fun subscribe(changed: () -> Unit) = Subscription()
}
