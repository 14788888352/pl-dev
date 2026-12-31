package t.mma.hooks.api.core

class AccountPort {
    var identity = "account-A"
    var failure: Throwable? = null
    var reads = 0
    fun refreshSelfWxId(): String {
        reads++
        failure?.let { throw it }
        return identity
    }
}
object WeChatApis {
    var accountPort: AccountPort? = AccountPort()
    fun account(): AccountPort? = accountPort
}
