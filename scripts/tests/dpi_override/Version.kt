package t.mma.hooks.api.runtime

import android.content.Context

object WeChatVersionApi {
    var version = "fixture-1"
    var reads = 0
    fun buildCacheKey(context: Context, classLoader: ClassLoader): String {
        reads++
        return "$version|$classLoader"
    }
}
