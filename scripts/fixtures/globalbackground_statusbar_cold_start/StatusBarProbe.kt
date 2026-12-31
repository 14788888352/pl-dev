package t.mma.hooks.items.globalbackground

import android.app.Application
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.DrawBoundary
import android.view.View
import android.view.ViewGroup
import android.view.Window
import com.tencent.mm.ui.LauncherUI
import java.io.File
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.ui.WeChatCurrentActivityApi
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.hooks.core.Queue
import t.mma.hooks.items.backgroundbeauty.BackgroundBeautySettings as Beauty
import t.mma.hooks.items.backgroundbeauty.BackgroundBeautyStore
import t.mma.preferences.HchatStorage

private var assertions = 0
private var cases = 0
private fun expect(value: Boolean, id: String) {
    assertions++
    if (!value) {
        File("failure.json").writeText("{\"assertion\":\"$id\",\"assertions\":$assertions}")
        System.err.println("STATUS_BAR_ASSERT42 $id")
        kotlin.system.exitProcess(42)
    }
}
private fun passed(name: String) { cases++; println("PASS statusbar $name") }
private val settings = GlobalBackgroundSettings
private const val ICON_FLAGS = 8192 or 16
private val layoutFlags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
private fun View.maskColor() = (background as ColorDrawable).color
private fun ViewGroup.draw() = viewTreeObserver.draw()
private fun flushDelayed() {
    val tasks = Queue.delayed.toList(); Queue.delayed.clear()
    tasks.forEach { it.run() }; Queue.drain()
}

private class Scene(
    attached: Boolean = true, focus: Boolean = true,
    val version: String = "8.0.80", val code: Long = 3220L,
    val sdk: Int = 35, initialEnabled: Boolean = true, lateInstall: Boolean = false,
    readableFit: Boolean = true, initialContrast: Boolean = true
) {
    val app = Application()
    val launcher = LauncherUI()
    val feature = GlobalBackgroundFeature()
    val tracker = WeChatCurrentActivityApi { }
    val prefs = settings.preferences(app)
    val beauty = HchatStorage.preferences(app, Beauty.PREFS_NAME)
    val root get() = launcher.window.decorView
    val mask = View(app).apply { id = android.R.id.statusBarBackground; background = ColorDrawable(771); height = 24 }
    init {
        expect(Queue.workers.isEmpty() && Queue.ui.isEmpty() && Queue.delayed.isEmpty(), "CLEAN_START_QUEUES")
        LauncherUI.reset(); WeChatApis.name = version; WeChatApis.code = code
        Build.VERSION.SDK_INT = sdk; BackgroundBeautyStore.image = false
        HchatStorage.stores.clear()
        // The fields above retain the same store identity after resetting the registry.
        HchatStorage.stores[settings.PREFS_NAME] = prefs
        HchatStorage.stores[Beauty.PREFS_NAME] = beauty
        prefs.edit().putBoolean(settings.KEY_ENABLE, initialEnabled).putBoolean(settings.KEY_STATUS, true).apply()
        launcher.window.fitReadable = readableFit
        launcher.window.isStatusBarContrastEnforced = initialContrast
        root.systemUiVisibility = ICON_FLAGS
        root.isAttachedToWindow = attached; root.focused = focus; root.addView(mask)
        if (lateInstall) launcher.onResume()
        tracker.install(); WeChatApis.tracker = tracker
        if (!lateInstall) launcher.onResume()
        feature.onFeatureInit(FeatureContext(app)); feature.onFeatureInstall(FeatureContext(app))
        Queue.drain()
    }
    fun callbackResume() {
        launcher.onResume()
        app.callbacks.toList().forEach { it.onActivityResumed(launcher) }
        Queue.drain()
    }
    fun pause() {
        launcher.onPause()
        app.callbacks.toList().forEach { it.onActivityPaused(launcher) }
        Queue.drain()
    }
    fun enabled(value: Boolean) { prefs.edit().putBoolean(settings.KEY_ENABLE, value).apply(); Queue.drain() }
    fun transparent(value: Boolean) { prefs.edit().putBoolean(settings.KEY_STATUS, value).apply(); Queue.drain() }
    fun immersion(value: Boolean) {
        BackgroundBeautyStore.image = value
        beauty.edit().putBoolean(Beauty.KEY_ENABLE, value).apply(); Queue.drain()
    }
    fun close() {
        feature.close(); tracker.close(); WeChatApis.tracker = null; Queue.drain()
        expect(app.callbacks.isEmpty() && app.components.isEmpty(), "CLOSE_ACTIVITY_LISTENERS")
        expect(prefs.listeners.isEmpty() && beauty.listeners.isEmpty(), "CLOSE_PREF_LISTENERS")
        expect(HookRegistry.get().handles.isEmpty(), "CLOSE_TRACKER_HOOKS")
        expect(root.viewTreeObserver.preDraw.isEmpty() && root.viewTreeObserver.callbacks.isEmpty() && root.listeners.isEmpty(), "RELEASE_WATCHER")
        expect(Queue.ui.isEmpty() && Queue.delayed.isEmpty() && Queue.workers.isEmpty(), "CLOSE_QUEUES")
    }
}

private fun overwriteAndIdle() {
    val s = Scene(lateInstall = true)
    expect(s.tracker.currentActivity() == null && LauncherUI.calls == 1, "REAL_MISSED_RESUME_NATIVE_RECOVERY")
    expect(s.launcher.window.statusBarColor == 0 && s.mask.maskColor() == 0, "COLD_TRANSPARENT_CONTROL")
    flushDelayed()
    // Same launcher and same lifecycle: host writes strictly after both focus/resume and old 80ms work.
    s.launcher.window.statusBarColor = 456
    s.launcher.window.isStatusBarContrastEnforced = true
    s.launcher.window.fit = true
    val latest = ColorDrawable(883); s.mask.background = latest
    val visits = DrawBoundary.findVisits
    s.root.draw()
    expect(s.launcher.window.statusBarColor == 0 && !s.launcher.window.isStatusBarContrastEnforced && !s.launcher.window.fit,
        "REPAIR_AFTER_HOST_WRITE")
    expect(s.mask.maskColor() == 0 && DrawBoundary.findVisits == visits, "CACHED_MASK_NO_TREE_SEARCH")
    // Neither next draw nor idle repair may enqueue frames, cancel a draw, or mutate stable values.
    DrawBoundary.reset()
    repeat(2000) { s.root.draw() }
    expect(DrawBoundary.writes == 0 && DrawBoundary.requestedFrames == 0 && DrawBoundary.findVisits == 0, "IDLE_ZERO_WRITES_FRAMES_SEARCH")
    expect(Queue.delayed.isEmpty() && Queue.ui.isEmpty(), "NO_DRAW_TIMERS")
    expect(s.root.systemUiVisibility == ICON_FLAGS, "API35_ICON_FLAGS_PRESERVED")
    val oldDraw = s.root.viewTreeObserver.preDraw.single()
    s.close()
    expect(s.launcher.window.statusBarColor == 456 && s.launcher.window.isStatusBarContrastEnforced && s.launcher.window.fit,
        "RESTORE_LATEST_WINDOW_VALUES")
    expect(s.mask.background === latest, "RESTORE_LATEST_MASK")
    s.launcher.window.statusBarColor = 457; oldDraw.onPreDraw()
    expect(s.launcher.window.statusBarColor == 457 && Queue.delayed.isEmpty(), "CLOSED_STALE_CALLBACK_INERT")
    passed("late install + host overwrite + 2000 idempotent real draw events")
}

private fun lateAttachAndFocus() {
    val s = Scene(attached = false, focus = false)
    expect(s.launcher.window.statusBarColor == 123 && s.root.viewTreeObserver.preDraw.isEmpty(), "BEFORE_ATTACH_NO_WRITE")
    val oldTree = s.root.viewTreeObserver
    s.root.attach()
    expect(!oldTree.isAlive && s.root.viewTreeObserver.callbacks.size == 1, "LATE_ATTACH_MIGRATES_FOCUS_OBSERVER")
    s.root.draw()
    expect(s.launcher.window.statusBarColor == 123 && s.root.viewTreeObserver.preDraw.isEmpty(), "BEFORE_FOCUS_NO_WRITE")
    s.root.focus(true)
    expect(s.root.viewTreeObserver.preDraw.size == 1, "FOCUS_ARMS_REAL_DRAW")
    s.launcher.window.statusBarColor = 610; s.root.draw()
    expect(s.launcher.window.statusBarColor == 0, "LATE_ATTACH_FIRST_DRAW_REPAIRS")
    val saved = s.root.viewTreeObserver.preDraw.single()
    s.root.detach()
    expect(s.root.viewTreeObserver.preDraw.isEmpty() && Queue.delayed.isEmpty(), "DETACH_CLEARS_DRAW_AND_80MS")
    s.launcher.window.statusBarColor = 611; saved.onPreDraw()
    expect(s.launcher.window.statusBarColor == 611, "DETACHED_STALE_DRAW_INERT")
    s.root.attach(); s.root.draw()
    expect(s.root.viewTreeObserver.preDraw.size == 1 && s.launcher.window.statusBarColor == 0, "REATTACH_NEW_OBSERVER")
    s.close(); passed("before focus + late attach + replacement observer + stale draw")
}

private fun lifecycleGates() {
    val s = Scene()
    val saved = s.root.viewTreeObserver.preDraw.single()
    s.pause()
    expect(s.root.viewTreeObserver.preDraw.isEmpty() && Queue.delayed.isEmpty(), "PAUSE_CLEARS_DRAW_AND_80MS")
    s.launcher.window.statusBarColor = 700
    saved.onPreDraw()
    expect(s.launcher.window.statusBarColor == 700, "PAUSED_STALE_DRAW_INERT")
    s.callbackResume(); s.root.draw()
    expect(s.launcher.window.statusBarColor == 0, "RESUME_REARMS")
    s.root.focus(false)
    expect(s.root.viewTreeObserver.preDraw.isEmpty() && Queue.delayed.isEmpty(), "BLUR_CLEARS_DRAW_AND_80MS")
    s.launcher.window.statusBarColor = 701
    saved.onPreDraw()
    expect(s.launcher.window.statusBarColor == 701, "BLURRED_STALE_DRAW_INERT")
    s.root.focus(true); s.root.draw()
    expect(s.launcher.window.statusBarColor == 0, "FOCUS_REARMS")
    appStop@ run {
        s.app.callbacks.toList().forEach { it.onActivityStopped(s.launcher) }
        expect(s.root.viewTreeObserver.preDraw.isEmpty(), "STOP_RELEASE_WATCHER")
        s.launcher.window.statusBarColor = 702; saved.onPreDraw()
        expect(s.launcher.window.statusBarColor == 702, "STOPPED_OLD_DRAW_INERT")
    }
    s.close(); passed("pause/focus/stop cancellation, stale callbacks, bounded resume recovery")
}

private fun createdBeforeResume() {
    val s = Scene()
    s.pause()
    val other = android.app.Activity().apply {
        window.decorView.isAttachedToWindow = true; window.decorView.focused = false
    }
    s.app.callbacks.toList().forEach {
        it.onActivityCreated(other, android.os.Bundle()); it.onActivityStarted(other)
    }
    expect(other.window.statusBarColor == 123 && other.window.decorView.viewTreeObserver.preDraw.isEmpty(), "CREATED_NO_WINDOW_WRITE")
    s.app.callbacks.toList().forEach { it.onActivityResumed(other) }
    expect(other.window.statusBarColor == 123 && other.window.decorView.viewTreeObserver.preDraw.isEmpty(), "RESUMED_NO_FOCUS_NO_WRITE")
    other.window.decorView.focus(true)
    other.window.statusBarColor = 729; other.window.decorView.draw()
    expect(other.window.statusBarColor == 0, "SECOND_ACTIVITY_FOCUS_RECOVERY")
    s.app.callbacks.toList().forEach { it.onActivityDestroyed(other) }
    expect(other.window.decorView.listeners.isEmpty() && other.window.decorView.viewTreeObserver.preDraw.isEmpty(), "DESTROY_SECOND_ACTIVITY_RELEASES")
    s.close(); passed("created/started before resume and resumed-before-focus")
}

private fun configurationAndOwnership() {
    val s = Scene()
    flushDelayed()
    s.launcher.window.statusBarColor = 801; s.root.draw()
    s.immersion(true)
    expect(s.launcher.window.statusBarColor == 801 && s.root.viewTreeObserver.preDraw.isEmpty() && s.root.listeners.isEmpty(), "IMMERSION_HANDOFF_RESTORES")
    s.launcher.window.statusBarColor = 802; s.root.draw()
    expect(s.launcher.window.statusBarColor == 802, "IMMERSION_NOT_OVERRIDDEN")
    s.immersion(false); s.root.draw()
    expect(s.launcher.window.statusBarColor == 0, "IMMERSION_RELEASE_REACQUIRE")
    s.launcher.window.statusBarColor = 803; s.root.draw()
    s.transparent(false)
    expect(s.launcher.window.statusBarColor == 803 && s.root.viewTreeObserver.preDraw.isEmpty(), "STATUS_TOGGLE_RELEASE")
    s.transparent(true); s.root.draw()
    expect(s.launcher.window.statusBarColor == 0, "STATUS_TOGGLE_REACQUIRE")
    s.launcher.window.statusBarColor = 804; s.root.draw(); s.enabled(false)
    expect(s.launcher.window.statusBarColor == 804 && s.root.viewTreeObserver.preDraw.isEmpty(), "DISABLE_RESTORE")
    s.enabled(true); s.root.draw()
    expect(s.launcher.window.statusBarColor == 0, "ENABLE_REACQUIRE")
    // A newer host value is foreign unless it has actually been repaired by this owner.
    s.launcher.window.statusBarColor = 899
    val foreignMask = ColorDrawable(898); s.mask.background = foreignMask
    s.close()
    expect(s.launcher.window.statusBarColor == 899 && s.mask.background === foreignMask, "FOREIGN_HOST_WRITES_SURVIVE_CLOSE")
    passed("transparent/config/disabled/immersion ownership and foreign values")
}

private fun decorReplacement() {
    val s = Scene()
    val oldRoot = s.root
    val oldTree = oldRoot.viewTreeObserver
    val newWindow = Window(s.app).apply { decorView.isAttachedToWindow = true; decorView.focused = true; statusBarColor = 922 }
    s.launcher.window = newWindow
    s.app.components.toList().forEach { it.onConfigurationChanged(android.content.res.Configuration()) }; Queue.drain()
    expect(oldRoot.viewTreeObserver.preDraw.isEmpty() && oldRoot.viewTreeObserver.callbacks.isEmpty() && oldRoot.listeners.isEmpty(), "OLD_DECOR_LISTENERS_REMOVED")
    expect(s.root.viewTreeObserver.preDraw.size == 1 && newWindow.statusBarColor == 0, "NEW_WINDOW_OWNED")
    val oldMask = ColorDrawable(933); s.mask.background = oldMask
    newWindow.statusBarColor = 934; oldTree.draw()
    expect(s.mask.background === oldMask && newWindow.statusBarColor == 934, "OLD_DECOR_NOT_TOUCHED")
    s.root.draw(); expect(newWindow.statusBarColor == 0, "NEW_WINDOW_NEXT_DRAW")
    s.close(); passed("window/decor replacement removes all old observers")
}

private fun masksAndBounds() {
    val s = Scene()
    flushDelayed()
    val content = ViewGroup(s.app).apply { repeat(500) { addView(ViewGroup(s.app)) } }
    val nav = View(s.app).apply { id = android.R.id.navigationBarBackground; height = 24; background = ColorDrawable(11) }
    val button = View(s.app).apply { height = 24; isClickable = true; background = ColorDrawable(12) }
    val strip = View(s.app).apply { height = 24; background = ColorDrawable(13) }
    s.root.addView(content); s.root.addView(nav); s.root.addView(button); s.root.addView(strip)
    DrawBoundary.reset(); s.root.draw()
    expect(strip.maskColor() == 0 && nav.maskColor() == 11 && button.maskColor() == 12, "ONLY_SAFE_TOP_STRIP")
    expect(DrawBoundary.findVisits == 0 && DrawBoundary.requestedFrames == 0, "BOUNDED_MASK_DISCOVERY")
    s.close(); passed("known system mask and bounded top-three OEM fallback")
}

private fun sdkAndLegacy() {
    for (sdk in listOf(29, 30, 35, 36)) {
        for (readable in listOf(true, false)) {
            val s = Scene(sdk = sdk, readableFit = readable, initialContrast = false)
            val expectedFlags = if (sdk < 30 || !readable) ICON_FLAGS or layoutFlags else ICON_FLAGS
            expect(s.root.systemUiVisibility == expectedFlags && !s.launcher.window.isStatusBarContrastEnforced, "SDK_FLAGS_CONTRAST_$sdk")
            flushDelayed(); s.launcher.window.statusBarColor = 1000 + sdk; s.root.draw()
            expect(s.launcher.window.statusBarColor == 0, "SDK_DRAW_REPAIR_$sdk")
            s.close()
            expect(s.root.systemUiVisibility == ICON_FLAGS && !s.launcher.window.isStatusBarContrastEnforced, "SDK_RESTORE_ORIGINAL_$sdk")
            passed("SDK$sdk readableFit=$readable icon/contrast restoration")
        }
    }
    for ((name, code) in listOf("8.0.78" to 3180L, "8.0.80" to 3180L, "8.0.79" to 3220L)) {
        val s = Scene(version = name, code = code)
        s.callbackResume(); flushDelayed()
        expect(s.launcher.window.statusBarColor == 0, "LEGACY_LIFECYCLE_CONTROL")
        expect(s.root.viewTreeObserver.preDraw.isEmpty() && s.root.listeners.isEmpty(), "VERSION_ISOLATION")
        s.launcher.window.statusBarColor = 1100; s.root.draw()
        expect(s.launcher.window.statusBarColor == 1100, "LEGACY_UNCHANGED_DRAW")
        s.close(); passed("legacy $name/$code original lifecycle only")
    }
    val icons = Scene(sdk = 29)
    icons.root.systemUiVisibility = 16 or 4096
    icons.root.draw()
    expect(icons.root.systemUiVisibility == (16 or 4096 or layoutFlags), "LIVE_HOST_ICON_FLAGS_RETAINED")
    icons.close()
    expect(icons.root.systemUiVisibility == (16 or 4096), "CLOSE_RETAINS_NEW_HOST_ICON_FLAGS")
    passed("live host light/dark icon policy and unrelated flags retained")
    val legacyAttach = Scene(attached = false, focus = false, version = "8.0.79", code = 3200L)
    legacyAttach.root.attach()
    expect(legacyAttach.root.viewTreeObserver.callbacks.size == 1 && legacyAttach.root.listeners.isEmpty(), "LEGACY_MERGED_FOCUS_CONTROL")
    legacyAttach.close(); passed("legacy late attach merges and clears original focus watcher")
    val off = Scene(initialEnabled = false)
    expect(off.app.callbacks.isEmpty() && off.launcher.window.statusBarColor == 123, "DISABLED_COLD_START")
    off.root.draw(); off.close(); passed("disabled persisted configuration stays inactive")
}

fun main(args: Array<String>) {
    when (args.singleOrNull()) {
        "legacy" -> sdkAndLegacy()
        "lifecycle" -> lifecycleGates()
        "ownership" -> configurationAndOwnership()
        else -> {
            overwriteAndIdle(); lateAttachAndFocus(); lifecycleGates(); createdBeforeResume(); configurationAndOwnership()
            decorReplacement(); masksAndBounds(); sdkAndLegacy()
        }
    }
    File("probe-result.json").writeText("{\"passed\":true,\"cases\":$cases,\"assertions\":$assertions,\"idleDrawEvents\":2000}")
    println("PASS GLOBAL_STATUSBAR_COLD cases=$cases assertions=$assertions")
}
