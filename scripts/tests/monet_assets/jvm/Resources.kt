package android.content.res

import android.content.res.loader.ResourcesLoader
import android.content.res.loader.ResourcesProvider

class ApkAssets(val assetPath: String, val isForLoader: Boolean = false)
class AssetManager(vararg sources: ApkAssets) {
    var apkAssets = sources
    var loaders = listOf<ResourcesLoader>()
        set(value) {
            check(apkAssets.isNotEmpty()) { "manager closed" }
            field = value.toList()
            applied = value.flatMap { it.active }
            if (fail) {
                fail = false
                error("setLoaders failed after publication")
            }
        }
    var fail = false
    var applied = listOf<ResourcesProvider>()
}
open class CacheBase {
    var count = 0
    fun clear() { count++ }
}
class Cache : CacheBase()
open class ResourcesImpl(var assets: AssetManager) {
    private val mDrawableCache = Cache()
    private val mColorDrawableCache = Cache()
    private val mComplexColorCache = Cache()
    private val mAnimatorCache = Cache()
    private val mStateListAnimatorCache = Cache()
    private var layouts = 0
    fun flushLayoutCache() { layouts++ }
    fun assertFlushed(count: Int) {
        check(layouts == count)
        check(listOf(mDrawableCache, mColorDrawableCache, mComplexColorCache, mAnimatorCache,
            mStateListAnimatorCache).all { it.count == count })
    }
}
open class Resources(val impl: ResourcesImpl)
class VendorImpl(assets: AssetManager) : ResourcesImpl(assets)
class MMResources(impl: ResourcesImpl) : Resources(impl)
