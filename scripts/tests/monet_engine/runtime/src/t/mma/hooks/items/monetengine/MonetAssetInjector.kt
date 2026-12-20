package t.mma.hooks.items.monetengine

import android.app.Application
import android.content.res.loader.ResourcesProvider

internal class MonetAssetInjector(app: Application) : AutoCloseable {
    companion object {
        @JvmField var hosts: List<String> = listOf("wechat.apk")
        @JvmField var installCount: Int = 0
        @JvmField var swapCount: Int = 0
        @JvmField var closeCount: Int = 0
        fun reset() { hosts = listOf("wechat.apk"); installCount = 0; swapCount = 0; closeCount = 0 }
    }
    fun hostResourceApks(): List<String> = hosts
    fun install(apks: List<String>) { installCount++ }
    fun swap(provider: ResourcesProvider?) { swapCount++; if (RuntimeConfig.swapFailure) throw IllegalStateException("swap failed") }
    override fun close() { closeCount++ }
}
