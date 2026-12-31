package t.mma.hooks.api.core

/** Account access is a compile port, never a claim of real WeChat discovery. */
class AccountApi {
    fun refreshSelfWxId() = "wxid_startup"
}
object WeChatApis {
    private val api = AccountApi()
    fun account(): AccountApi? = api
}
