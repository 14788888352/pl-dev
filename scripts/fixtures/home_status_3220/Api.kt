package t.mma.hooks.api.core

class AccountApi {
    var id = "wxid_a"
    fun refreshSelfWxId() = id
    fun selfName() = "name"
    fun province() = ""
    fun city() = ""
}
data class Contact(val nickname: String = "name", val avatarUrl: String = "avatar")
class ContactsApi {
    var failure: Throwable? = null
    fun getContact(id: String): Contact { failure?.let { throw it }; return Contact() }
}
object WeChatApis {
    val accountApi = AccountApi()
    val contactsApi = ContactsApi()
    fun account() = accountApi
    fun contacts() = contactsApi
}
