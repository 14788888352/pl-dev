/*
 * Adapted from Ujhhgtg/WeKit commit e09e52aabbfbf8370c1b149371821c76258c6c5d.
 * Licensed under GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
 */
package t.mma.hooks.items.monetengine

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.ComponentCallbacks
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.res.Configuration
import android.content.res.loader.ResourcesProvider
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import t.mma.dexkit.DexMethodCache
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.items.monetengine.engine.MonetBindings
import t.mma.hooks.items.monetengine.engine.MonetDexEvidenceCollector
import t.mma.hooks.items.monetengine.engine.MonetResolveProgress
import t.mma.hooks.items.monetengine.engine.MonetResolveStage
import t.mma.hooks.items.monetengine.engine.MonetResourceResolver
import t.mma.hooks.items.monetengine.engine.MonetThemeRenderer
import t.mma.utils.HLog
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean

internal data class MonetRuntimeStatus(
    val resolving: Boolean = false,
    val resolved: Int = 0,
    val total: Int = 0,
    val applied: Boolean = false,
    val progress: MonetResolveProgress? = null,
    val failure: String? = null,
)

/** 1970 的资源表运行期；只把偏好、DexKit 串行门和资源所有权适配到 Hchat。 */
@RequiresApi(Build.VERSION_CODES.R)
internal class MonetRuntime private constructor(
    private val app: Application,
    private val hostLoader: ClassLoader,
    private var context: FeatureContext?,
) : AutoCloseable {
    constructor(app: Application, context: FeatureContext) : this(app, context.hostClassLoader(), context)
    private data class Host(val apks: List<File>, val fingerprint: String)
    private val main = Handler(Looper.getMainLooper())
    private val prefs = MonetEngineSettings.preferences(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val cacheDir = File(app.cacheDir, "Hchat_monet_runtime_1970")
    private val reported = AtomicBoolean()
    @Volatile private var closed = false
    @Volatile private var generation = 0L
    private var disposed = false
    private var started = false
    private var delegated: MonetRuntime? = null
    private var state by mutableStateOf(MonetRuntimeStatus())
    private var work: Job? = null
    private var injector: MonetAssetInjector? = null
    private var host: Host? = null
    private var bindings: MonetBindings? = null
    private var installed = false
    private var enabledRuntime = false
    private var pendingResolve = false
    private var callbacksRegistered = false
    private var appliedKey: String? = null
    private var dialog: AlertDialog? = null
    private var dialogOwner: WeakReference<Activity>? = null
    private var progressText: TextView? = null
    private var progressBar: ProgressBar? = null

    private val refresh = Runnable {
        if (!closed && enabledRuntime && !state.resolving) requestRender()
    }
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        onMain {
            if (closed) return@onMain
            if (context == null) {
                if (!MonetEngineSettings.isEnabled(app)) disable()
                return@onMain
            }
            if (key == MonetEngineSettings.KEY_ENABLED || key == null) {
                if (MonetEngineSettings.isEnabled(app)) {
                    if (!enabledRuntime && !state.resolving) activate()
                } else if (enabledRuntime || state.resolving) disable()
            }
            main.removeCallbacks(refresh)
            main.postDelayed(refresh, 250)
        }
    }
    private val configurationCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            main.removeCallbacks(refresh)
            main.postDelayed(refresh, 250)
        }
        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = Unit
    }
    private val activityCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) {
            postPendingResolve(activity)
            if (state.resolving && dialog == null && activity.javaClass.name == LAUNCHER) showProgress(activity)
        }
        override fun onActivityDestroyed(activity: Activity) {
            if (dialogOwner?.get() === activity) dismissProgress()
            releaseCallbacksIfIdle()
        }
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    }

    fun start() = onMain {
        if (closed) return@onMain
        if (started || delegated != null) return@onMain
        val old = live
        if (old != null && old !== this && old.context == null && !old.closed &&
            old.app === app && old.hostLoader === hostLoader &&
            runCatching { old.host?.fingerprint == session().fingerprint }.getOrDefault(false)) {
            old.context = context
            delegated = old
            // The temporary facade never acquired resources or callbacks; retain only its close lease.
            injector = null
            host = null
            scope.cancel()
            if (MonetEngineSettings.isEnabled(app)) {
                if (old.enabledRuntime) old.requestRender() else old.activate()
            } else old.disable()
            currentActivity()?.let(old::postPendingResolve)
            return@onMain
        }
        live?.takeIf { it !== this }?.let { old -> old.close(); old.disposeOnMain() }
        live = this
        started = true
        state = MonetRuntimeStatus()
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        if (MonetEngineSettings.isEnabled(app)) activate()
    }

    private fun session(): Host {
        host?.let { return it }
        val assets = injector ?: MonetAssetInjector(app).also { injector = it }
        val apks = assets.hostResourceApks().map(::File)
        require(apks.isNotEmpty()) { "未找到当前微信资源 APK" }
        val fingerprint = MonetResourceResolver.fingerprint(apks, DexMethodCache.runtimeKey(app, hostLoader))
        return Host(apks, fingerprint).also { host = it }
    }

    private fun install() {
        if (installed) return
        val current = session()
        checkNotNull(injector).install(current.apks.map(File::getPath))
        installed = true
        registerCallbacks()
    }

    /** 有缓存时同步首屏换表；版本或 Tinker 变化后等待已 resumed 的 LauncherUI。 */
    private fun activate() {
        runCatching {
            val current = session()
            install()
            enabledRuntime = true
            MonetRuntimeTables.prune(cacheDir, current.fingerprint)
            val cached = MonetResourceResolver.load(cacheDir, current.fingerprint)
            if (cached != null) {
                bindings = cached
                val theme = MonetPaletteResolver.currentState(app, MonetEngineSettings.read(prefs))
                apply(cached, theme, MonetRuntimeTables.build(cacheDir, cached, theme))
            } else {
                bindings = null
                state = MonetRuntimeStatus()
                pendingResolve = true
                currentActivity()?.let(::postPendingResolve)
            }
        }.onFailure {
            disable()
            prefs.edit().putBoolean(MonetEngineSettings.KEY_ENABLED, false).apply()
            fail(MonetResolveProgress(MonetResolveStage.BUILDING_PACKAGE, "装载微信资源表", null, null), it)
        }
    }

    private fun setEnabled(enabled: Boolean, activity: Activity?) {
        if (closed) return
        if (!enabled) {
            prefs.edit().putBoolean(MonetEngineSettings.KEY_ENABLED, false).apply()
            disable()
            return
        }
        if (context == null) return
        if (enabledRuntime || state.resolving) return
        try {
            val current = session()
            val cached = MonetResourceResolver.load(cacheDir, current.fingerprint)
            if (cached == null) {
                resolve(activity, enableWhenDone = true, force = false)
            } else {
                activate()
                if (enabledRuntime) {
                    prefs.edit().putBoolean(MonetEngineSettings.KEY_ENABLED, true).apply()
                    notifyRestart()
                }
            }
        } catch (error: Throwable) {
            disable()
            fail(MonetResolveProgress(MonetResolveStage.LOADING_APKS, "准备分析", null, null), error)
            Toast.makeText(app, state.failure, Toast.LENGTH_LONG).show()
        }
    }

    private fun postPendingResolve(activity: Activity) {
        if (context == null || !pendingResolve || activity.javaClass.name != LAUNCHER) return
        activity.window?.decorView?.post {
            if (!closed && enabledRuntime && pendingResolve && !state.resolving &&
                !activity.isFinishing && !activity.isDestroyed) {
                pendingResolve = false
                resolve(activity, enableWhenDone = false, force = false)
            }
        }
    }

    private fun resolve(activity: Activity?, enableWhenDone: Boolean, force: Boolean) {
        if (closed || state.resolving) return
        val context = context ?: return
        val current = session()
        pendingResolve = false
        cancelWork()
        val ticket = generation
        var progress = MonetResolveProgress(MonetResolveStage.LOADING_APKS, "准备分析", 0, 1)
        state = state.copy(resolving = true, progress = progress, failure = null)
        registerCallbacks()
        activity?.let(::showProgress)
        work = scope.launch {
            try {
                val resolved = withContext(Dispatchers.IO) {
                    worker.withLock {
                        val jobContext = currentCoroutineContext()
                        val result = MonetResourceResolver.resolve(current.apks, current.fingerprint, { candidates ->
                            jobContext.ensureActive()
                            context.dexKitManager().withCurrentBridge { bridge -> MonetDexEvidenceCollector.collect(bridge, candidates) }
                        }) { next ->
                            jobContext.ensureActive()
                            progress = next
                            main.post {
                                if (valid(ticket)) {
                                    state = state.copy(progress = next)
                                    updateProgress()
                                }
                            }
                        }
                        jobContext.ensureActive()
                        MonetResourceResolver.store(cacheDir, result)
                        if (force) MonetRuntimeTables.prune(cacheDir, current.fingerprint, invalidateTables = true)
                        result
                    }
                }
                if (!valid(ticket)) return@launch
                progress = MonetResolveProgress(MonetResolveStage.BUILDING_PACKAGE, "生成日夜主题资源表", null, null)
                state = state.copy(progress = progress)
                updateProgress()
                val theme = MonetPaletteResolver.currentState(app, MonetEngineSettings.read(prefs))
                val file = withContext(Dispatchers.IO) {
                    worker.withLock { MonetRuntimeTables.build(cacheDir, resolved, theme, force) }
                }
                if (!valid(ticket)) return@launch
                install()
                apply(resolved, theme, file)
                bindings = resolved
                enabledRuntime = true
                state = state.copy(resolving = false, progress = null, failure = null)
                if (enableWhenDone) prefs.edit().putBoolean(MonetEngineSettings.KEY_ENABLED, true).apply()
                dismissProgress()
                notifyRestart()
                // 分析期间的参数可能再次变化，下一轮只重绘，不重新扫描。
                main.removeCallbacks(refresh)
                main.postDelayed(refresh, 250)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (valid(ticket)) {
                    if (enableWhenDone) {
                        enabledRuntime = false
                        injector?.close()
                        injector = null
                        host = null
                        installed = false
                    }
                    fail(progress, error)
                    updateProgress()
                    releaseCallbacksIfIdle()
                }
            }
        }
    }

    private fun requestRender() {
        if (context == null) return // Early owner is cache-only until the normal feature context arrives.
        val bound = bindings ?: return
        val theme = runCatching { MonetPaletteResolver.currentState(app, MonetEngineSettings.read(prefs)) }
            .getOrElse { report(it); return }
        // 即使用户改回已装载的配色，也必须使途中旧配色的构建失效。
        cancelWork()
        if ("${bound.fingerprint}-${theme.key}" == appliedKey) {
            runCatching { publishSurfaces(theme) }.onFailure(::report)
            return
        }
        val ticket = generation
        work = scope.launch {
            try {
                val file = withContext(Dispatchers.IO) { worker.withLock { MonetRuntimeTables.build(cacheDir, bound, theme) } }
                if (valid(ticket) && enabledRuntime) apply(bound, theme, file)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (valid(ticket)) {
                    fail(MonetResolveProgress(MonetResolveStage.BUILDING_PACKAGE, "更新主题资源表", null, null), error)
                    Toast.makeText(app, state.failure, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun apply(bound: MonetBindings, theme: MonetPaletteResolver.ThemeState, file: File, prune: Boolean = true) {
        check(Looper.myLooper() === Looper.getMainLooper() && !closed && live === this)
        // 先计算自绘配色；只有资源表换入成功后才一起发布。
        val color = MonetPaletteResolver.colorSource(theme)
        val surfaces = MonetPaletteResolver.surfaces(color, MonetThemeRenderer.palette(color))
        val provider = try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { ResourcesProvider.loadFromApk(it) }
        } catch (error: Throwable) {
            MonetRuntimeTables.discard(cacheDir, file)
            throw error
        }
        checkNotNull(injector).swap(provider) // swap 接管 provider；已交付 loader 的对象不主动 close。
        appliedKey = "${bound.fingerprint}-${theme.key}"
        MonetSurfaces.publish(surfaces)
        state = state.copy(resolved = bound.roles.size, total = bound.roles.size + bound.unresolved.size, applied = true, failure = null)
        if (prune) MonetRuntimeTables.prune(cacheDir, bound.fingerprint)
    }

    private fun publishSurfaces(state: MonetPaletteResolver.ThemeState) {
        val color = MonetPaletteResolver.colorSource(state)
        MonetSurfaces.publish(MonetPaletteResolver.surfaces(color, MonetThemeRenderer.palette(color)))
    }

    private fun cancelWork() { generation++; work?.cancel(); work = null }
    private fun valid(ticket: Long) = !closed && live === this && generation == ticket

    private fun disable() {
        pendingResolve = false
        cancelWork()
        main.removeCallbacks(refresh)
        enabledRuntime = false
        injector?.close()
        injector = null
        installed = false
        host = null
        appliedKey = null
        if (live === this) MonetSurfaces.publish(null)
        state = state.copy(resolving = false, applied = false, progress = null, failure = null)
        dismissProgress()
        releaseCallbacksIfIdle()
    }

    private fun registerCallbacks() {
        if (callbacksRegistered) return
        app.registerActivityLifecycleCallbacks(activityCallbacks)
        app.registerComponentCallbacks(configurationCallbacks)
        callbacksRegistered = true
    }

    private fun releaseCallbacksIfIdle() {
        if (!callbacksRegistered || enabledRuntime || state.resolving || dialog != null) return
        app.unregisterActivityLifecycleCallbacks(activityCallbacks)
        app.unregisterComponentCallbacks(configurationCallbacks)
        callbacksRegistered = false
    }

    private fun showProgress(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed || dialog != null || !state.resolving) return
        val padding = (24 * activity.resources.displayMetrics.density).toInt()
        val text = TextView(activity)
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal)
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, padding)
            addView(text, LinearLayout.LayoutParams(-1, -2))
            addView(bar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = padding / 2 })
        }
        val alert = AlertDialog.Builder(activity).setTitle("正在分析微信资源").setView(layout)
            .setNegativeButton("取消") { _, _ -> cancelAnalysis() }.create()
        alert.setCanceledOnTouchOutside(false)
        alert.setOnCancelListener { cancelAnalysis() }
        alert.setOnDismissListener {
            dialog = null; dialogOwner = null; progressText = null; progressBar = null
            releaseCallbacksIfIdle()
        }
        dialog = alert
        dialogOwner = WeakReference(activity)
        progressText = text
        progressBar = bar
        runCatching { alert.show(); updateProgress() }.onFailure { dismissProgress(); report(it) }
    }

    private fun updateProgress() {
        val value = state
        val progress = value.progress
        progressText?.text = value.failure ?: progress?.let {
            "${stageLabel(it.stage)}\n${it.detail}" + if (it.completed != null) "\n${it.completed}/${it.total}" else ""
        }.orEmpty()
        progressBar?.apply {
            visibility = if (value.failure == null) View.VISIBLE else View.GONE
            isIndeterminate = progress?.total == null
            max = progress?.total ?: 1
            setProgress(progress?.completed ?: 0)
        }
        dialog?.getButton(AlertDialog.BUTTON_NEGATIVE)?.text = if (value.resolving) "取消" else "关闭"
    }

    private fun cancelAnalysis() {
        if (state.resolving) {
            cancelWork()
            state = state.copy(resolving = false, progress = null, failure = null)
            if (!enabledRuntime) {
                injector?.close(); injector = null; host = null; installed = false
            }
        }
        dismissProgress()
        releaseCallbacksIfIdle()
    }

    private fun dismissProgress() {
        val old = dialog
        dialog = null; dialogOwner = null; progressText = null; progressBar = null
        old?.setOnDismissListener(null)
        old?.dismiss()
    }

    private fun fail(progress: MonetResolveProgress, error: Throwable) {
        state = state.copy(resolving = false, progress = progress,
            failure = "在${stageLabel(progress.stage)}阶段分析失败：${error.message ?: error.javaClass.simpleName}")
        report(error)
    }

    private fun notifyRestart() = Toast.makeText(app, "重启微信以使已打开页面生效", Toast.LENGTH_LONG).show()
    private fun report(error: Throwable) {
        if (reported.compareAndSet(false, true)) HLog.e("[Hchat:monet_engine] 资源分析或换表失败", error)
    }
    private fun onMain(action: () -> Unit) { if (Looper.myLooper() === Looper.getMainLooper()) action() else main.post(action) }

    override fun close() {
        delegated?.let { it.close(); return }
        if (!closed) {
            closed = true
            generation++
        }
        onMain(::disposeOnMain)
    }

    private fun disposeOnMain() {
        if (disposed) return
        disposed = true
        if (started) prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        disable()
        scope.cancel()
        if (live === this) live = null
    }

    companion object {
        private const val LAUNCHER = "com.tencent.mm.ui.LauncherUI"
        private val worker = Mutex()
        @Volatile private var live: MonetRuntime? = null
        val status: MonetRuntimeStatus get() = live?.state ?: MonetRuntimeStatus()

        /** Called synchronously after host Application.onCreate, before the background feature queue. */
        fun installEarly(app: Application, loader: ClassLoader) {
            check(Looper.myLooper() === Looper.getMainLooper())
            if (!MonetEngineSettings.isEnabled(app)) return
            val candidate = MonetRuntime(app, loader, null)
            try {
                val current = candidate.session()
                live?.let { old ->
                    if (!old.closed && old.app === app && old.hostLoader === loader &&
                        old.host?.fingerprint == current.fingerprint) return
                }
                val bound = MonetResourceResolver.load(candidate.cacheDir, current.fingerprint) ?: return
                val theme = MonetPaletteResolver.currentState(app, MonetEngineSettings.read(candidate.prefs))
                val file = MonetRuntimeTables.cached(candidate.cacheDir, bound, theme) ?: return
                live?.let { it.close(); it.disposeOnMain() }
                live = candidate
                candidate.started = true
                candidate.prefs.registerOnSharedPreferenceChangeListener(candidate.preferenceListener)
                candidate.install()
                candidate.apply(bound, theme, file, prune = false)
                candidate.bindings = bound
                candidate.enabledRuntime = true
            } catch (error: Throwable) {
                candidate.report(error)
                candidate.close()
            }
        }

        fun requestEnabled(context: Context, enabled: Boolean) {
            val runtime = live
            if (runtime == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                Toast.makeText(context, "请在 Android 11 及以上的微信内打开此设置", Toast.LENGTH_LONG).show()
                return
            }
            runtime.onMain { runtime.setEnabled(enabled, findActivity(context)) }
        }

        fun reanalyze(context: Context) {
            val runtime = live ?: return
            runtime.onMain {
                if (!runtime.closed && runtime.enabledRuntime && !runtime.state.resolving) {
                    runCatching { runtime.resolve(findActivity(context), enableWhenDone = false, force = true) }
                        .onFailure {
                            runtime.fail(MonetResolveProgress(MonetResolveStage.LOADING_APKS, "准备分析", null, null), it)
                            Toast.makeText(runtime.app, runtime.state.failure, Toast.LENGTH_LONG).show()
                        }
                }
            }
        }

        private fun currentActivity(): Activity? = runCatching { WeChatApis.currentActivity()?.currentActivity() }.getOrNull()
        private fun findActivity(context: Context): Activity? {
            var cursor = context
            repeat(16) {
                if (cursor is Activity) return cursor as Activity
                val next = (cursor as? ContextWrapper)?.baseContext ?: return currentActivity()
                if (next === cursor) return currentActivity()
                cursor = next
            }
            return currentActivity()
        }

        private fun stageLabel(stage: MonetResolveStage) = when (stage) {
            MonetResolveStage.LOADING_APKS -> "读取 APK"
            MonetResolveStage.BUILDING_RESOURCE_GRAPH -> "构建资源图"
            MonetResolveStage.RESOLVING_ROLES -> "匹配资源角色"
            MonetResolveStage.BUILDING_PACKAGE -> "生成资源表"
        }
    }
}
