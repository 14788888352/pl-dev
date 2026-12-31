// Adapted from Ujhhgtg/WeKit commit e09e52aabbfbf8370c1b149371821c76258c6c5d.
// Licensed under GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
package t.mma.hooks.items.globalbackground

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.OwnedExecutor
import t.mma.hooks.core.OwnedHandler
import t.mma.hooks.items.backgroundbeauty.BackgroundBeautySettings
import t.mma.hooks.items.backgroundbeauty.BackgroundBeautyStore
import t.mma.preferences.HchatStorage
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** All window state lives on main; the only worker operation is one shared sampled bitmap decode. */
internal class GlobalBackgroundRuntime(private val context: FeatureContext) :
    Application.ActivityLifecycleCallbacks, ComponentCallbacks2, View.OnAttachStateChangeListener, AutoCloseable {
    private val app = context.hostContext().applicationContext as Application
    private val settings = GlobalBackgroundSettings
    private val prefs = settings.preferences(app)
    private val immersive = HchatStorage.preferences(app, BackgroundBeautySettings.PREFS_NAME)
    private val main = OwnedHandler(::report)
    private val worker = OwnedExecutor("Hchat-GlobalBackground", ::report, 1)
    private val hosts = WeakHashMap<Activity, Host>()
    private val previews = WeakHashMap<View, WeakReference<Activity>?>()
    private var previewEntry: BackgroundEntry? = null
    private var revision: Int? = null
    private var bitmap: Bitmap? = null
    private var loading = false
    private var loadingToken: Any? = null
    private var failed = false
    // A transient cold-start file/decoder miss may recover on the next real
    // Activity resume, but never turn into an unbounded decode loop.
    private var failedAttempts = 0
    private var retryScheduled = false
    private var coldGeneration = 0
    private var resumeRetriesRemaining = 2
    private var bootstrapTask: Runnable? = null
    private companion object {
        const val MAX_FAILED_ATTEMPTS = 2
        const val LAUNCHER_CLASS = "com.tencent.mm.ui.LauncherUI"
    }
    private var immersiveActive = false
    private var alpha = .1f
    private var transparent = false
    private var failureLogCount = 0
    @Volatile private var closed = false
    private val repairStatusBarBeforeDraw by lazy { isWechat8080Code3220() }

    private val change = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != settings.KEY_DIMMING) main.post { refresh() }
    }
    private val immersionChange = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == BackgroundBeautySettings.KEY_ENABLE || key == BackgroundBeautySettings.KEY_REVISION) {
            // Release our snapshot before the immersive renderer takes its own, not on a later frame.
            onMain { updateImmersion(); refresh() }
        }
    }

    fun start() {
        prefs.registerOnSharedPreferenceChangeListener(change)
        immersive.registerOnSharedPreferenceChangeListener(immersionChange)
        app.registerActivityLifecycleCallbacks(this)
        app.registerComponentCallbacks(this)
        onMain {
            updateImmersion()
            refresh()
            if (isWechat8080Code3220()) bootstrapHomepage()
            else WeChatApis.currentActivity()?.currentActivity()?.let { attach(it, resumed = true) }
        }
    }

    private fun stopBootstrap() {
        bootstrapTask?.let(main::remove)
        bootstrapTask = null
    }

    private fun bootstrapHomepage() {
        if (closed) return
        // CurrentActivityApi cannot replay a resume that preceded its install.
        // Resolve the verified 3220 accessor once, without adding another hook.
        val nativeAccessor by lazy {
            runCatching {
                val launcher = requireNotNull(KavaReflector.loadClass(LAUNCHER_CLASS, context.hostClassLoader()))
                requireNotNull(KavaReflector.findMethod(launcher, "getInstance")).also {
                    check(KavaReflector.isStatic(it)) { "$LAUNCHER_CLASS.getInstance must be static" }
                }
            }.onFailure(::report).getOrNull()
        }
        val task = object : Runnable {
            private var attempts = 0
            override fun run() {
                if (closed || bootstrapTask !== this) return
                attempts++
                val tracked = runCatching { WeChatApis.currentActivity()?.currentActivity() }
                    .onFailure(::report).getOrNull()
                    ?.takeUnless { it.isFinishing || it.isDestroyed }
                val native = if (tracked == null) nativeAccessor?.let { accessor ->
                    runCatching { KavaReflector.invokeOrThrow(accessor, null) as? Activity }
                        .onFailure(::report).getOrNull()?.takeIf {
                            // getInstance may retain a stopped Launcher. Only a live,
                            // attached foreground window can replace a missed resume.
                            it.javaClass.name == LAUNCHER_CLASS && !it.isFinishing && !it.isDestroyed &&
                                it.window?.decorView?.let { root -> root.isAttachedToWindow && root.hasWindowFocus() } == true
                        }
                } else null
                val activity = tracked ?: native
                if (activity != null) {
                    attach(activity, resumed = true)
                    HLog.i("[Hchat:全局背景] 3220 startup host=${if (tracked != null) "current" else "native"}" +
                        " attempt=$attempts hosts=${hosts.size} image=${hosts[activity]?.showImage == true} loading=$loading")
                    stopBootstrap()
                    return
                }
                if (attempts == 1) HLog.i("[Hchat:全局背景] 3220 startup waiting for foreground host; hosts=${hosts.size}")
                // Installation only: at most 40 attempts over 9.75 seconds. A real
                // resume ends this probe, and OwnedHandler.close cancels its queue.
                if (attempts < 40) main.postDelayed(this, 250L)
                else {
                    HLog.i("[Hchat:全局背景] 3220 startup host timeout; attempts=$attempts hosts=${hosts.size}")
                    stopBootstrap()
                }
            }
        }
        bootstrapTask = task
        task.run()
    }

    private fun updateImmersion() {
        immersiveActive = BackgroundBeautySettings.needsRendering(
            immersive.getBoolean(BackgroundBeautySettings.KEY_ENABLE, false)
        ) { BackgroundBeautyStore.hasImage(app, it) }
    }

    private fun refresh() {
        if (closed) return
        transparent = prefs.getBoolean(settings.KEY_STATUS, false) && !immersiveActive
        alpha = settings.opacity(prefs) / 100f
        val next = if (settings.configured(prefs)) settings.revision(prefs) else null
        if (revision != next) {
            revision = next
            bitmap = null
            failed = false
            failedAttempts = 0
            retryScheduled = false
            resumeRetriesRemaining = 2
            coldGeneration++
        }
        if (next == null) {
            stopPreviews()
        } else if (previewEntry == null) {
            lateinit var entry: BackgroundEntry
            entry = BackgroundEntry(context, BackgroundEntry.Target.PREVIEW) { receiver ->
                if (receiver is ImageView) onMain { if (previewEntry === entry) observePreview(receiver) }
            }
            previewEntry = entry
            entry.start()
        }
        for ((activity, host) in hosts.entries.toList()) {
            runCatching { host.render(activity) }.onFailure(::report)
        }
        requestBitmap()
    }

    private fun requestBitmap() {
        val requested = revision ?: return
        if (closed || loading || failed || bitmap != null || hosts.values.none { it.showImage }) return
        val generation = coldGeneration
        val token = Any()
        loadingToken = token
        loading = true
        val submitted = worker.submit {
            val result = runCatching { GlobalBackgroundStore.load(app) }.onFailure(::report).getOrNull()
            main.post {
                if (loadingToken !== token) return@post
                loadingToken = null
                loading = false
                if (closed) return@post
                if (generation != coldGeneration || revision != requested || settings.revision(prefs) != requested || !settings.configured(prefs)) {
                    refresh()
                } else if (hosts.values.any { it.showImage }) {
                    bitmap = result
                    failed = result == null
                    if (result == null) failedAttempts++ else failedAttempts = 0
                    if (result == null && failedAttempts < MAX_FAILED_ATTEMPTS) scheduleColdRetry(requested)
                    hosts.forEach { (activity, host) -> runCatching { host.paint(activity) }.onFailure(::report) }
                }
            }
        }
        if (!submitted && loadingToken === token) {
            loadingToken = null
            loading = false
        }
    }

    private fun scheduleColdRetry(requested: Int) {
        if (!isWechat8080Code3220() || retryScheduled || closed) return
        val generation = coldGeneration
        retryScheduled = true
        main.postDelayed({
            if (generation != coldGeneration) return@postDelayed
            retryScheduled = false
            if (closed || generation != coldGeneration || revision != requested || settings.revision(prefs) != requested ||
                !settings.configured(prefs) || hosts.values.none { it.showImage }) return@postDelayed
            failed = false
            requestBitmap()
        }, 80L)
    }

    private fun isWechat8080Code3220(): Boolean = runCatching {
        val api = WeChatApis.version() ?: return false
        val name = api.versionName()
        val code = api.versionCode()
        name == "8.0.80" && code == 3220L
    }.getOrDefault(false)

    private inner class Host : ViewTreeObserver.OnWindowFocusChangeListener,
        ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
        var showImage = false
        var resumed = false
        private var decor = WeakReference<ViewGroup>(null)
        private var overlay = WeakReference<ImageView>(null)
        private var bar: TransparentStatusBar? = null
        private var observingAttach = false
        private var drawingTree: ViewTreeObserver? = null
        private var focusTree: ViewTreeObserver? = null

        fun render(activity: Activity) {
            if (closed || activity.isFinishing || activity.isDestroyed) return
            val root = activity.window?.decorView as? ViewGroup ?: return
            if (decor.get() !== root) {
                dispose()
                decor = WeakReference(root)
                observeFocus(root)
            }
            if (transparent) {
                if (bar == null) bar = TransparentStatusBar(activity.window, main)
                if (repairStatusBarBeforeDraw) {
                    if (!observingAttach) {
                        observingAttach = true
                        root.addOnAttachStateChangeListener(this)
                    }
                    if (canRepairBar(root)) {
                        observeDraw(root)
                        runCatching { bar?.apply() }.onFailure(::report)
                    }
                } else runCatching { bar?.apply() }.onFailure(::report)
            } else releaseBar()
            paint(activity)
        }

        override fun onWindowFocusChanged(hasFocus: Boolean) {
            if (!closed && transparent) {
                if (!repairStatusBarBeforeDraw) runCatching { bar?.apply() }.onFailure(::report)
                else if (hasFocus) decor.get()?.takeIf(::canRepairBar)?.let { root ->
                    observeDraw(root)
                    runCatching { bar?.apply() }.onFailure(::report)
                } else suspendBar()
            }
        }

        private fun canRepairBar(root: ViewGroup) =
            !closed && transparent && resumed && root.isAttachedToWindow && root.hasWindowFocus()

        private fun observeFocus(root: ViewGroup) {
            val tree = root.viewTreeObserver
            if (focusTree === tree) return
            focusTree?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(this)
            focusTree = tree
            if (tree.isAlive) {
                // Android can merge the floating observer into the new tree on
                // attach. Remove that migrated registration before adding once.
                if (repairStatusBarBeforeDraw) tree.removeOnWindowFocusChangeListener(this)
                tree.addOnWindowFocusChangeListener(this)
            }
        }

        private fun observeDraw(root: ViewGroup) {
            val tree = root.viewTreeObserver
            if (drawingTree === tree) return
            stopDraw()
            if (tree.isAlive) {
                tree.removeOnPreDrawListener(this)
                tree.addOnPreDrawListener(this)
                drawingTree = tree
            }
        }

        private fun stopDraw() {
            drawingTree?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
            if (repairStatusBarBeforeDraw) decor.get()?.viewTreeObserver?.takeIf { it.isAlive && it !== drawingTree }
                ?.removeOnPreDrawListener(this)
            drawingTree = null
        }

        private fun suspendBar() {
            stopDraw()
            bar?.cancelPending()
        }

        fun pause() {
            resumed = false
            if (repairStatusBarBeforeDraw) suspendBar()
        }

        override fun onViewAttachedToWindow(v: View) {
            val root = decor.get() ?: return
            if (v !== root) return
            observeFocus(root)
            if (!canRepairBar(root)) return
            observeDraw(root)
            runCatching { bar?.apply() }.onFailure(::report)
        }

        override fun onViewDetachedFromWindow(v: View) {
            if (v === decor.get()) suspendBar()
        }

        override fun onPreDraw(): Boolean {
            val root = decor.get()
            if (root != null && canRepairBar(root)) {
                // The host can overwrite its window after resume/focus. Repair on
                // that window's next real draw, never enqueue or request a frame.
                runCatching { bar?.applyBeforeDraw() }.onFailure(::report)
            }
            return true
        }

        fun paint(activity: Activity) {
            if (closed || activity.isDestroyed || activity.isFinishing) return
            if (revision == null || !showImage || failed) {
                removeImage()
                return
            }
            val root = decor.get() ?: return
            val image = bitmap ?: return
            val view = overlay.get()?.takeIf { it.parent === root } ?: ImageView(activity).apply {
                background = null
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                scaleType = ImageView.ScaleType.CENTER_CROP
                elevation = 100f
                this@Host.overlay = WeakReference(this)
                root.addView(this, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
            view.animate().cancel()
            if ((view.drawable as? BitmapDrawable)?.bitmap !== image) {
                view.setImageBitmap(image)
                view.alpha = 0f
                view.animate().alpha(alpha).setDuration(180L).start()
            } else view.alpha = alpha
            if (root.getChildAt(root.childCount - 1) !== view) view.bringToFront()
            syncVisibility(activity)
        }

        fun syncVisibility(activity: Activity) {
            overlay.get()?.visibility = if (previews.values.any { it?.get() === activity }) View.GONE else View.VISIBLE
        }

        private fun releaseBar() {
            stopDraw()
            if (observingAttach) decor.get()?.removeOnAttachStateChangeListener(this)
            observingAttach = false
            val previous = bar ?: return
            bar = null
            runCatching { previous.restore() }.onFailure(::report)
        }

        private fun removeImage() {
            val view = overlay.get() ?: return
            overlay.clear()
            view.animate().cancel()
            view.setImageDrawable(null)
            (view.parent as? ViewGroup)?.removeView(view)
        }

        fun dispose() {
            focusTree?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(this)
            decor.get()?.viewTreeObserver?.takeIf { it.isAlive && it !== focusTree }
                ?.removeOnWindowFocusChangeListener(this)
            focusTree = null
            releaseBar()
            decor.clear()
            removeImage()
        }
    }

    private fun observePreview(view: View) {
        if (previews.containsKey(view)) return
        previews[view] = null
        view.addOnAttachStateChangeListener(this)
        if (view.isAttachedToWindow) onViewAttachedToWindow(view)
    }

    override fun onViewAttachedToWindow(v: View) {
        if (closed || !previews.containsKey(v)) return
        val activity = activityOf(v.context) ?: activityOf(v.rootView.context) ?: return
        previews[v] = WeakReference(activity)
        hosts[activity]?.syncVisibility(activity)
    }

    override fun onViewDetachedFromWindow(v: View) {
        val activity = previews[v]?.get() ?: return
        previews[v] = null
        hosts[activity]?.syncVisibility(activity)
    }

    private fun stopPreviews() {
        previewEntry?.close()
        previewEntry = null
        previews.keys.toList().forEach { it.removeOnAttachStateChangeListener(this) }
        previews.clear()
    }

    private fun attach(activity: Activity, resumed: Boolean = false) {
        if (closed || activity.isDestroyed || activity.isFinishing) return
        val host = hosts.getOrPut(activity) { Host() }
        if (resumed) {
            host.resumed = true
            host.showImage = BackgroundPolicy.acceptsImage(activity.javaClass.name)
            // Resume is a bounded, meaningful lifecycle signal: storage and
            // host windows are normally ready now, unlike the first install.
            val retryAfterResume = isWechat8080Code3220() && failed && host.showImage && resumeRetriesRemaining > 0
            if (retryAfterResume) {
                resumeRetriesRemaining--
                failedAttempts = 0
                failed = false
                retryScheduled = false
                coldGeneration++
            }
            if (retryAfterResume && activity.window?.decorView?.isAttachedToWindow == true) {
                val generation = coldGeneration
                main.post {
                    if (!closed && generation == coldGeneration && host.showImage && hosts[activity] === host) {
                        requestBitmap()
                    }
                }
            }
        }
        host.render(activity)
        requestBitmap()
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) = onMain {
        // super.onCreate can run before the host has requested its window features.
        if (activity.window?.peekDecorView() != null) attach(activity)
    }
    override fun onActivityStarted(activity: Activity) = onMain { attach(activity) }
    override fun onActivityResumed(activity: Activity) = onMain {
        stopBootstrap()
        attach(activity, resumed = true)
    }
    override fun onActivityPaused(activity: Activity) = onMain { hosts[activity]?.pause() }
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityStopped(activity: Activity) = onMain { hosts.remove(activity)?.dispose() }
    override fun onActivityDestroyed(activity: Activity) = onMain {
        hosts.remove(activity)?.dispose()
        previews.keys.toList().filter { previews[it]?.get() === activity || activityOf(it.context) === activity }.forEach {
            previews.remove(it)
            it.removeOnAttachStateChangeListener(this)
        }
        if (hosts.isEmpty()) bitmap = null
    }

    override fun onConfigurationChanged(config: Configuration) = onMain { refresh() }
    override fun onLowMemory() = onMain { if (hosts.values.none { it.showImage }) bitmap = null }
    override fun onTrimMemory(level: Int) = onLowMemory()

    private fun onMain(action: () -> Unit) {
        if (closed) return
        if (Looper.myLooper() === Looper.getMainLooper()) runCatching(action).onFailure(::report)
        else main.post { if (!closed) action() }
    }

    private fun report(error: Throwable) {
        val count = synchronized(this) { ++failureLogCount }
        if (count <= 3 || count % 10 == 0) {
            HLog.e("[Hchat:全局背景] 更新背景失败#$count", error)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        bootstrapTask = null
        main.close()
        worker.close()
        runCatching { prefs.unregisterOnSharedPreferenceChangeListener(change) }.onFailure(::report)
        runCatching { immersive.unregisterOnSharedPreferenceChangeListener(immersionChange) }.onFailure(::report)
        runCatching { app.unregisterActivityLifecycleCallbacks(this) }.onFailure(::report)
        runCatching { app.unregisterComponentCallbacks(this) }.onFailure(::report)
        val dispose = Runnable {
            runCatching { stopPreviews() }.onFailure(::report)
            hosts.values.toList().forEach { runCatching { it.dispose() }.onFailure(::report) }
            hosts.clear()
            bitmap = null
        }
        if (Looper.myLooper() === Looper.getMainLooper()) dispose.run() else Handler(Looper.getMainLooper()).post(dispose)
    }
}

internal fun activityOf(context: Context): Activity? {
    var cursor = context
    repeat(32) {
        (cursor as? Activity)?.let { return it }
        val next = (cursor as? ContextWrapper)?.baseContext ?: return null
        if (next === cursor) return null
        cursor = next
    }
    return null
}
