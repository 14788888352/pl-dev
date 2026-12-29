package t.mma.hooks.api.runtime
object WeChatVersionApi {
    var runtimeReads = 0
    fun buildCacheKey(context: android.content.Context, loader: ClassLoader): String {
        runtimeReads++
        val info = context.packageManager.info
        return "${context.packageName}|${info.versionName}|${info.longVersionCode}|${context.fixtureApkStamp}|client-1|${context.fixturePatchTag}|${System.identityHashCode(loader)}"
    }
}
