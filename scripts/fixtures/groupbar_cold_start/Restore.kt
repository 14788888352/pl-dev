package t.mma.hooks.items.conversationgroup

object ConversationGroupRuntime {
    var defer = false
    val pending = mutableListOf<(Boolean) -> Unit>()
    fun afterDisabledRestore(context: android.content.Context, complete: (Boolean) -> Unit) {
        if (defer) pending += complete else complete(true)
    }
}
