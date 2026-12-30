package t.mma.hooks.api.core
object WeChatApis {
    val fixtureAccount = t.mma.hooks.api.contact.WeChatAccountApi()
    @JvmStatic fun account() = fixtureAccount
    @JvmStatic fun contacts(): t.mma.hooks.api.contact.WeChatContactApi? = null
}
