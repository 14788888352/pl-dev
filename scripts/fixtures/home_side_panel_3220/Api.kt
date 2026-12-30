package t.mma.hooks.api.core
object WeChatApis {
    var current: android.app.Activity? = null
    var currentError: Throwable? = null
    val chat = t.mma.hooks.api.ui.WeChatChatPageApi()
    fun currentActivity() = Current()
    fun chatPage() = chat
    fun account(): Account? = null
    fun contacts(): Contacts? = null
}
class Current { fun currentActivity(): android.app.Activity? { WeChatApis.currentError?.let { throw it }; return WeChatApis.current } }
class Account { fun selfWxId() = ""; fun selfName() = "" }
class Contacts { fun getContact(id: String): Contact? = null }
class Contact { val avatarUrl = "" }
