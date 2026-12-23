package t.mma.hooks.api.core
object WeChatApis {
    private val instance = t.mma.hooks.api.contact.WeChatAccountApi()
    fun account() = instance
}
