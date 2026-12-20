package t.mma.hooks.api.contact

class WeChatAccountApi {
    var live = "account-A"
    var reads = 0
    fun getSelfProfileField(field: Int): String {
        check(field == FIELD_WXID)
        reads++
        return live
    }
    fun selfWxId(): String = error("cached identity must never be used")
    companion object { const val FIELD_WXID = 2 }
}
