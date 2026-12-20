package t.mma.hooks.api.core

import t.mma.hooks.api.contact.WeChatAccountApi
import t.mma.hooks.api.contact.WeChatChatroomChangeApi
import t.mma.hooks.api.model.WeChatVersionInfo
import t.mma.hooks.api.ui.WeChatLifecycleApi

class ChatroomsApi {
    var snapshot: (() -> List<String>?) = { emptyList() }
    var reads = 0
    fun getChatroomIdsSnapshot(): List<String>? { reads++; return snapshot() }
}

class ConversationsApi {
    val calls = arrayListOf<String>()
    var submit: (String, Boolean) -> Boolean = { _, _ -> true }
    fun setWechatDoNotDisturb(group: String, enabled: Boolean): Boolean {
        check(enabled)
        calls.add(group)
        return submit(group, enabled)
    }
}

class ContactGroup {
    fun account(): WeChatAccountApi? = WeChatApis.accountApi
    fun chatrooms(): ChatroomsApi? = WeChatApis.roomsApi
    fun chatroomChanges(): WeChatChatroomChangeApi? = WeChatApis.changesApi
}
class MessageGroup {
    fun conversations(): ConversationsApi? = WeChatApis.conversationsApi
}
class RuntimeGroup {
    fun version(): VersionApi? = WeChatApis.versionApi
}
class VersionApi {
    var value = WeChatVersionInfo("8.0.78", 3180L)
    fun current(): WeChatVersionInfo = value
}

object WeChatApis {
    var accountApi: WeChatAccountApi? = WeChatAccountApi()
    var roomsApi: ChatroomsApi? = ChatroomsApi()
    var changesApi: WeChatChatroomChangeApi? = WeChatChatroomChangeApi()
    var conversationsApi: ConversationsApi? = ConversationsApi()
    var versionApi: VersionApi? = VersionApi()
    var lifecycleApi: WeChatLifecycleApi? = WeChatLifecycleApi()
    var ready = true
    private val contact = ContactGroup()
    private val message = MessageGroup()
    private val runtime = RuntimeGroup()
    @JvmStatic fun contact(): ContactGroup = contact
    @JvmStatic fun message(): MessageGroup = message
    @JvmStatic fun runtime(): RuntimeGroup = runtime
    @JvmStatic fun chatroomChanges(): WeChatChatroomChangeApi? = changesApi
    @JvmStatic fun lifecycle(): WeChatLifecycleApi? = lifecycleApi
    @JvmStatic fun hasAccount(): Boolean = ready && accountApi != null
    @JvmStatic fun hasContacts(): Boolean = ready
    @JvmStatic fun hasChatrooms(): Boolean = ready && roomsApi != null
    @JvmStatic fun hasConversations(): Boolean = ready && conversationsApi != null
    @JvmStatic fun hasChatroomChanges(): Boolean = ready && changesApi?.isAvailable() == true
}
