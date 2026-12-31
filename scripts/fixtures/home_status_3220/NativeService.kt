package fi5

interface m
class n0 {
    companion object {
        var lookups = 0
        var failure: Throwable? = null
        @JvmStatic fun c(type: Class<*>): m? {
            lookups++
            failure?.let { throw it }
            return t.mma.hooks.api.media.WeChatInternalServices.service?.let { type.cast(it) as m }
        }
    }
}
