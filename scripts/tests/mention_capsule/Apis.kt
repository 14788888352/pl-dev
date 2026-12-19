package t.mma.hooks.api.core

import t.mma.hooks.api.model.WeChatMessage

object WeChatApis {
    fun version() = Version()
    class Version { fun versionName() = "8.0.78"; fun versionCode() = 3180L }
    var contactReads = 0
    fun contacts() = Contacts()
    class Contacts {
        fun getContact(user: String): Contact? { contactReads++; return Contact(user, user) }
        fun getGroupMemberDisplayName(room: String, user: String): String? { contactReads++; return user }
        fun getGroupMemberRoomDisplayName(room: String, user: String): String? { contactReads++; return user }
    }
    class Contact(val nickname: String, val remarkName: String)
    fun messageStore() = Store()
    class Store { fun getMessageById(id: Long): WeChatMessage? = null }
    fun chatPage() = Page()
    class Page { fun currentTalker() = "room@chatroom" }
    fun account() = Account()
    class Account { fun selfWxId() = "self" }
}
