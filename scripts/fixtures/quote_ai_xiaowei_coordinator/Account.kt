package t.mma.hooks.api.contact

object AccountState {
    @Volatile var value = "account-A"
    @Volatile var reads = 0
    @Volatile var beforeRead: (() -> Unit)? = null
}
class WeChatAccountApi {
    fun getSelfProfileField(field: Int): String {
        AccountState.reads++
        AccountState.beforeRead?.invoke()
        return AccountState.value
    }
    companion object { const val FIELD_WXID = 2 }
}
