package t.mma.hooks.items.monetengine

import android.app.Application
import android.content.res.Resources
import android.content.res.loader.ResourcesProvider

internal class MonetAssetInjector(app: Application) : AutoCloseable {
    companion object { @Volatile var swapCount = 0 }
    fun hostResourceApks(): List<String> = emptyList()
    fun install(apks: List<String>) = Unit
    fun swap(provider: ResourcesProvider?) { swapCount++ }
    override fun close() = Unit
}
