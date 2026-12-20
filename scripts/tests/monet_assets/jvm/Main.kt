package t.mma.hooks.items.monetengine

import android.app.*
import android.content.res.*
import android.content.res.loader.ResourcesLoader
import android.content.res.loader.ResourcesProvider
import android.os.Handler
import de.robv.android.xposed.XC_MethodHook.MethodHookParam
import de.robv.android.xposed.XposedBridge
import t.mma.hooks.core.HookRegistry
import t.mma.utils.HLog
import java.io.File
import java.lang.ref.WeakReference
import java.lang.reflect.Constructor
import java.lang.reflect.Method

fun main(args: Array<String>) {
    val root = File(args.single()).invariantSeparatorsPath
    val base = "$root/apks/base.apk"
    val split = "$root/apks/split.apk"
    val data = "$root/data"
    val patch = "$data/tinker/patch-e09e52aa/res/resources.apk"
    val web = "$root/webview.apk"
    val info = Info(base, arrayOf(split), data)
    val assets = AssetManager(ApkAssets(web), ApkAssets(base), ApkAssets(split), ApkAssets(patch),
        ApkAssets(patch, true), ApkAssets("$data/tinker/../../other/patch-1/res/resources.apk"),
        ApkAssets("$data/module/res/resources.apk"), ApkAssets("${data}2/tinker/patch-1/res/resources.apk"))
    val other = ResourcesLoader()
    assets.loaders = listOf(other)
    val old = VendorImpl(assets)
    val app = Application(info, MMResources(old))
    val manager = ResourcesManager.instance
    val existing = ResourcesImpl(AssetManager(ApkAssets(split)))
    val foreign = ResourcesImpl(AssetManager(ApkAssets(web), ApkAssets(base, true)))
    listOf(old, existing, foreign).forEachIndexed { i, impl -> manager.mResourceImpls[i] = WeakReference(impl) }

    info.packageName = "other.package"
    check(runCatching { MonetAssetInjector(app).hostResourceApks() }.isFailure)
    info.packageName = "com.tencent.mm"
    val engine = MonetAssetInjector(app)
    val paths = engine.hostResourceApks()
    check(paths == listOf(base, split, patch))
    check(runCatching { engine.install(paths + web) }.isFailure)
    engine.install(paths)
    old.assertFlushed(1)
    existing.assertFlushed(1)
    foreign.assertFlushed(0)
    check(foreign.assets.loaders.isEmpty())
    val loader = assets.loaders.last()
    check(assets.loaders == listOf(other, loader) && existing.assets.loaders == listOf(loader))
    check(HookRegistry.get().size() == 3)
    val constructor = XposedBridge.hooks.entries.single { it.key is Constructor<*> }.value
    val made = VendorImpl(AssetManager(ApkAssets("$root/apks/./base.apk")))
    constructor.callAfterHookedMethod(MethodHookParam().apply { thisObject = made; throwable = Exception() })
    check(made.assets.loaders.isEmpty())
    constructor.callAfterHookedMethod(MethodHookParam().apply { thisObject = made })
    check(made.assets.loaders.single() === loader)
    made.assertFlushed(0)
    val wrapper = VendorImpl(assets)
    val context = VendorImpl(AssetManager(ApkAssets(patch)))
    val activity = Activity(MMResources(wrapper), Application(info, Resources(context)))
    XposedBridge.hooks.forEach { (method, callback) ->
        if (method is Method) callback.callBeforeHookedMethod(MethodHookParam().apply {
            this.args = arrayOfNulls<Any>(method.parameterCount).also { it[0] = activity }
        })
    }
    wrapper.assertFlushed(1)
    context.assertFlushed(1)
    check(assets.loaders == listOf(other, loader))
    val original = ResourcesProvider()
    val next = ResourcesProvider()
    val rejected = ResourcesProvider()
    val late = ResourcesLoader()
    assets.loaders += late
    val retired = existing.assets
    existing.assets = AssetManager(ApkAssets(patch))
    retired.apkAssets = emptyArray()
    engine.swap(original)
    listOf(old, existing, made, wrapper, context).forEach { check(it.assets.applied == listOf(original)) }
    listOf(old, existing, wrapper, context).forEach { it.assertFlushed(2) }
    made.assertFlushed(1)
    check(assets.loaders == listOf(other, loader, late))
    wrapper.assets.fail = true
    check(runCatching { engine.swap(rejected) }.isFailure)
    listOf(old, existing, made, wrapper, context).forEach { check(it.assets.applied == listOf(original)) }
    engine.swap(next)
    check(assets.applied == listOf(next))
    engine.swap(null)
    check(assets.applied.isEmpty() && loader.active.isEmpty())
    engine.swap(next)
    check(HLog.errors.isEmpty())
    val offMain = ResourcesProvider()
    Thread { runCatching { engine.swap(offMain) }; engine.close() }.also { it.start(); it.join() }
    check(offMain.closes == 1 && XposedBridge.hooks.isEmpty() && HookRegistry.get().size() == 0)
    val stale = VendorImpl(AssetManager(ApkAssets(base)))
    constructor.callAfterHookedMethod(MethodHookParam().apply { thisObject = stale })
    check(stale.assets.loaders.isEmpty())
    val after = ResourcesProvider()
    check(runCatching { engine.swap(after) }.isFailure && after.closes == 1)
    Handler.pending.single().run()
    engine.close()
    check(loader.active.isEmpty() && assets.loaders == listOf(other, late))
    check(listOf(original, rejected, next).all { it.closes == 0 })
    check(listOf(old, existing, made, wrapper, context).all { it.assets.applied.isEmpty() && loader !in it.assets.loaders })
    foreign.assertFlushed(0)
    manager.mLock = null
    XposedBridge.reject = "callActivityOnCreate"
    val broken = MonetAssetInjector(app)
    check(runCatching { broken.install(paths) }.isFailure)
    check(XposedBridge.hooks.isEmpty() && HookRegistry.get().size() == 0 && HLog.errors.size == 1)
    XposedBridge.reject = null
    MonetAssetInjector(app).use { it.install(paths) }
    check(assets.loaders == listOf(other, late) && XposedBridge.hooks.isEmpty())
    println("PASS Monet assets: host order & bounds, existing/created implementations, both Activity overloads, " +
        "cache flush, Tinker, rollback, provider lifetime, main-thread and late/partial teardown")
}
