/*
 * Adapted from Ujhhgtg/WeKit commit e09e52aabbfbf8370c1b149371821c76258c6c5d.
 * Licensed under GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
 */
package t.mma.hooks.items.monetengine

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.res.AssetManager
import android.content.res.Resources
import android.content.res.loader.ResourcesLoader
import android.content.res.loader.ResourcesProvider
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.core.OwnedHooks
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import t.mma.utils.KavaReflector.invokeOrThrow
import java.io.File
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** 微信 MMResources 未登记到 ResourcesManager，必须直接更新它与基础 Resources 共享的 AssetManager。 */
@RequiresApi(Build.VERSION_CODES.R)
internal class MonetAssetInjector(private val app: Application) : AutoCloseable {
    private val lock = Any()
    private val loader = ResourcesLoader()
    private val reported = AtomicBoolean()
    private val hooks = OwnedHooks(::report)
    private val managers = WeakHashMap<AssetManager, Unit>()
    private val impls = WeakHashMap<Any, Unit>()
    private val canonicalPaths = ConcurrentHashMap<String, String>()
    private var ownedPaths: Set<String> = emptySet()
    @Volatile private var closed = false

    // 与 WeKit 1970 一致：强持有在用 provider，换下的交给 GC，不能主动关掉仍有读者的 ApkAssets。
    private var currentProvider: ResourcesProvider? = null

    // 在框架声明类解析一次，兼容微信 Resources 子类和厂商 ResourcesImpl 子类。
    private fun Class<*>.method(name: String, vararg params: Class<*>) =
        checkNotNull(KavaReflector.findMethodRecursive(this, name, *params)) { "${this.name}.$name" }

    private val getImpl = Resources::class.java.method("getImpl")
    private val implClass = getImpl.returnType
    private val getAssets = implClass.method("getAssets")
    private val getApks = AssetManager::class.java.method("getApkAssets")
    private val apkClass = checkNotNull(getApks.returnType.componentType)
    private val isForLoader = apkClass.method("isForLoader")
    private val getPath = apkClass.method("getAssetPath")
    private val getLoaders = AssetManager::class.java.method("getLoaders")
    private val setLoaders = AssetManager::class.java.method("setLoaders", List::class.java)
    private val flushLayout = implClass.method("flushLayoutCache")
    private val caches = listOf(
        "mDrawableCache", "mColorDrawableCache", "mComplexColorCache", "mAnimatorCache", "mStateListAnimatorCache",
    ).map { name ->
        val field = checkNotNull(KavaReflector.findDeclaredField(implClass, name)) { "ResourcesImpl.$name" }
        field to field.type.method("clear")
    }

    private fun canonical(path: String) = canonicalPaths.getOrPut(path) { File(path).canonicalFile.invariantSeparatorsPath }

    private fun apkPaths(assets: AssetManager): Sequence<String> =
        (invokeOrThrow(getApks, assets) as Array<*>).asSequence().filterNotNull()
            .filterNot { invokeOrThrow(isForLoader, it) as Boolean }
            .mapNotNull { invokeOrThrow(getPath, it) as? String }

    /** 启用时固定原始装载顺序。后续 WebView、其它模块和本模块的 loader 不参与资源指纹。 */
    @get:SuppressLint("SdCardPath")
    private val snapshot by lazy {
        val info = app.applicationInfo
        require(info.packageName == "com.tencent.mm")
        val sources = (listOfNotNull(info.sourceDir) + info.splitSourceDirs.orEmpty()).mapTo(hashSetOf(), ::canonical)
        val roots = listOfNotNull(info.dataDir, "/data/data/${info.packageName}").map { "${canonical(it)}/tinker/" }
        apkPaths(app.assets).filter { path ->
            val key = canonical(path)
            key in sources || roots.any(key::startsWith) && key.endsWith("/res/resources.apk")
        }.toList()
    }

    fun hostResourceApks(): List<String> = snapshot.toList()

    fun install(hostApks: List<String>) {
        require(hostApks.isNotEmpty() && hostApks == snapshot) { "微信资源 APK 快照无效" }
        synchronized(lock) {
            check(!closed && ownedPaths.isEmpty())
            ownedPaths = snapshot.mapTo(hashSetOf(), ::canonical)
        }
        try {
            val constructors = KavaReflector.declaredConstructors(implClass)
            val onCreate = KavaReflector.declaredMethods(Instrumentation::class.java).filter {
                it.name == "callActivityOnCreate" && it.parameterTypes.firstOrNull() == Activity::class.java
            }
            check(constructors.isNotEmpty() && onCreate.isNotEmpty()) { "缺少资源初始化入口" }
            val created = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (closed || param.hasThrowable()) return
                    val impl = param.thisObject ?: return
                    runCatching { register(impl, flush = false) }.onFailure(::report)
                }
            }
            val opening = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (closed) return
                    val activity = param.args.firstOrNull() as? Activity ?: return
                    runCatching { register(activity.resources) }.onFailure(::report)
                    runCatching { register(activity.baseContext.resources) }.onFailure(::report)
                }
            }
            constructors.forEach { checkNotNull(hooks.hook(it, created)) }
            onCreate.forEach { checkNotNull(hooks.hook(it, opening)) }
            register(app.resources)
            managedImpls().forEach { register(it, flush = true) }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    private fun managedImpls(): List<Any> {
        val type = checkNotNull(KavaReflector.loadClass("android.app.ResourcesManager", Application::class.java.classLoader))
        val manager = checkNotNull(invokeOrThrow(type.method("getInstance"), null))
        // Android 11 用 manager，12 起改用 mLock；框架锁内只取快照，避免与构造回调反向加锁。
        val monitor = KavaReflector.readField(manager, "mLock") ?: manager
        return synchronized(monitor) {
            val map = KavaReflector.readField(manager, "mResourceImpls") as Map<*, *>
            map.values.mapNotNull { (it as? WeakReference<*>)?.get() }
        }
    }

    private fun assets(impl: Any) = invokeOrThrow(getAssets, impl) as AssetManager
    private fun owned(manager: AssetManager) = apkPaths(manager).any { canonical(it) in ownedPaths }

    private fun register(resources: Resources) = register(checkNotNull(invokeOrThrow(getImpl, resources)), flush = true)

    private fun register(impl: Any, flush: Boolean): Unit = synchronized(lock) {
        if (closed) return
        val manager = assets(impl)
        if (!owned(manager)) return
        managers[manager] = Unit
        updateLoaders(manager, attach = true)
        val known = impls.put(impl, Unit) != null
        if (flush && !known) flush(impl)
    }

    /** 每次读当前列表，保留其它 loader 的位置；换表必须重新 setLoaders 以重建 native ApkAssets。 */
    private fun updateLoaders(manager: AssetManager, attach: Boolean, refresh: Boolean = false) {
        // getApkAssets() 在已关闭的 AssetManager 上返回空数组，不能再调用 setLoaders。
        if (!attach && (invokeOrThrow(getApks, manager) as Array<*>).isEmpty()) return
        val current = invokeOrThrow(getLoaders, manager) as List<*>
        val present = current.any { it === loader }
        val next = when {
            !attach && present -> current.filterNot { it === loader }
            attach && !present -> current + loader
            attach && refresh -> current
            else -> return
        }
        invokeOrThrow(setLoaders, manager, next)
    }

    private fun flush(impl: Any) {
        caches.forEach { (field, clear) -> invokeOrThrow(clear, checkNotNull(KavaReflector.readField(field, impl))) }
        invokeOrThrow(flushLayout, impl)
    }

    /** 先跟进 Tinker 替换的 AssetManager，再刷新整组共享实现。回滚时单项失败不阻断其余恢复。 */
    private fun refresh(onFailure: (Throwable) -> Unit) {
        val live = impls.keys.toList()
        live.forEach { impl ->
            runCatching {
                val manager = assets(impl)
                if (manager !in managers && owned(manager)) managers[manager] = Unit
            }.onFailure(onFailure)
        }
        managers.keys.toList().forEach { manager ->
            runCatching {
                val keep = owned(manager)
                updateLoaders(manager, attach = keep, refresh = true)
                if (!keep) managers.remove(manager)
            }.onFailure(onFailure)
        }
        live.forEach { impl ->
            runCatching { if (assets(impl) in managers) flush(impl) }.onFailure(onFailure)
        }
    }

    @MainThread
    fun swap(provider: ResourcesProvider?) = synchronized(lock) {
        if (closed || ownedPaths.isEmpty() || Looper.myLooper() !== Looper.getMainLooper()) {
            // 尚未交付给 loader 的迟到任务由本代直接回收。
            if (provider != null && provider !== currentProvider) runCatching { provider.close() }.onFailure(::report)
            error("莫奈资源仅能在已安装的主线程运行期换表")
        }
        try {
            loader.setProviders(listOfNotNull(provider))
            refresh { throw it }
            currentProvider = provider
        } catch (failure: Throwable) {
            runCatching { loader.setProviders(listOfNotNull(currentProvider)) }.onFailure(failure::addSuppressed)
            refresh(failure::addSuppressed)
            throw failure
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
        }
        hooks.close()
        val main = Looper.getMainLooper()
        if (Looper.myLooper() === main || !Handler(main).post(::detach)) detach()
    }

    private fun detach() = synchronized(lock) {
        runCatching { loader.clearProviders() }.onFailure(::report)
        managers.keys.toList().forEach { manager ->
            runCatching { updateLoaders(manager, attach = false) }.onFailure(::report)
        }
        impls.keys.toList().forEach { impl ->
            runCatching { if (assets(impl) in managers) flush(impl) }.onFailure(::report)
        }
        currentProvider = null
        managers.clear()
        impls.clear()
        ownedPaths = emptySet()
        canonicalPaths.clear()
    }

    private fun report(error: Throwable) {
        if (reported.compareAndSet(false, true)) HLog.e("[莫奈引擎] 微信资源注册或回收失败", error)
    }
}
