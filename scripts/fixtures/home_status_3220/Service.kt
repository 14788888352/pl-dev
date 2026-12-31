package t.mma.hooks.api.media

/** Existing shared API returns null until DexFinder.serviceGetterMethod has been resolved. */
object WeChatInternalServices {
    var ready = false
    var calls = 0
    var service: Any? = null
    fun getService(finder: Any?, owner: Class<*>?): Any? {
        calls++
        return service?.takeIf { ready && owner?.isInstance(it) == true }
    }
}
