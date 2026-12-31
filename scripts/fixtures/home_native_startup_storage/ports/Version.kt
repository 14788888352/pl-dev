package t.mma.hooks.api.runtime

/** A nonempty host runtime key is supplied; production runtime-key discovery is outside this test. */
object WeChatVersionApi {
    fun buildCacheKey(context: android.content.Context, loader: ClassLoader) =
        "com.tencent.mm|8.0.80|3220|startup-fixture|" + System.identityHashCode(loader)
}
