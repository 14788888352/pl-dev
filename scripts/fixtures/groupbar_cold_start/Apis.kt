package t.mma.hooks.api.core

object WeChatApis {
    var tracker: t.mma.hooks.api.ui.WeChatCurrentActivityApi? = null
    @JvmStatic fun currentActivity() = tracker
    @JvmStatic fun conversationChanges(): t.mma.hooks.api.conversation.WeChatConversationChangeApi? = null
    @JvmStatic fun databaseChanges(): t.mma.hooks.api.runtime.WeChatDatabaseListenerApi? = null
}
