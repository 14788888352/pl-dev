package t.mma.hooks.items.monetengine

import android.app.Application
import android.content.SharedPreferences
import android.content.res.loader.ResourcesProvider
import com.example.OtherActivity
import com.tencent.mm.ui.LauncherUI
import kotlinx.coroutines.Job
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.items.monetengine.engine.MonetBindings
import t.mma.hooks.items.monetengine.engine.MonetResourceResolver
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private class CheckFailure(message: String) : RuntimeException(message)

private fun check(condition: Boolean, message: String) { if (!condition) throw CheckFailure(message) }

private fun pump(app: Application, runtime: MonetRuntime, until: () -> Boolean, timeoutMs: Long = 6_000) {
    val handler = runtimeHandler(runtime)
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (!until() && System.nanoTime() < deadline) {
        RuntimeMainDispatcher.drain()
        handler.drain(includeDelayed = false)
        Thread.sleep(5)
    }
    RuntimeMainDispatcher.drain()
    handler.drain(includeDelayed = false)
    check(until(), "condition timed out; status=${MonetRuntime.status}")
}

private fun runtimeHandler(runtime: MonetRuntime): android.os.Handler {
    val field = MonetRuntime::class.java.getDeclaredField("main")
    field.isAccessible = true
    return field.get(runtime) as android.os.Handler
}

private fun appliedKey(runtime: MonetRuntime): String? {
    val field = MonetRuntime::class.java.getDeclaredField("appliedKey")
    field.isAccessible = true
    return field.get(runtime) as String?
}

private fun currentWork(runtime: MonetRuntime): Job? {
    val field = MonetRuntime::class.java.getDeclaredField("work")
    field.isAccessible = true
    return field.get(runtime) as Job?
}

private fun freshRuntime(enabled: Boolean = false): Pair<Application, MonetRuntime> {
    RuntimeConfig.reset()
    MonetResourceResolver.reset()
    MonetRuntimeTables.reset()
    MonetAssetInjector.reset()
    MonetSurfaces.publishCount = 0
    MonetSurfaces.currentValue = null
    ResourcesProvider.failLoad = false
    val app = Application()
    val prefs = MonetEngineSettings.preferences(app)
    prefs.edit().clear().apply()
    if (enabled) prefs.edit().putBoolean(MonetEngineSettings.KEY_ENABLED, true).apply()
    val runtime = MonetRuntime(app, FeatureContext())
    runtime.start()
    RuntimeMainDispatcher.drain()
    return app to runtime
}

private fun requestAndWait(app: Application, runtime: MonetRuntime, enabled: Boolean) {
    MonetRuntime.requestEnabled(app, enabled)
    if (enabled) pump(app, runtime, { !MonetRuntime.status.resolving }) else pump(app, runtime, { !MonetRuntime.status.resolving })
}

private fun success(runtime: MonetRuntime) {
    check(MonetRuntime.status.applied, "expected applied runtime, got ${MonetRuntime.status}")
    check(MonetRuntime.status.failure == null, "unexpected failure: ${MonetRuntime.status.failure}")
}

private fun testFirstEnableAndDiscard() {
    val (app, runtime) = freshRuntime()
    ResourcesProvider.failLoad = true
    requestAndWait(app, runtime, true)
    val prefs = MonetEngineSettings.preferences(app)
    check(!prefs.getBoolean(MonetEngineSettings.KEY_ENABLED, false), "loadFromApk failure wrote enabled=true")
    check(MonetRuntimeTables.discardCount == 1, "loadFromApk failure did not discard exactly once")
    check(MonetRuntime.status.failure != null, "loadFromApk failure did not surface failure")
    ResourcesProvider.failLoad = false
    requestAndWait(app, runtime, true)
    success(runtime)
    check(prefs.getBoolean(MonetEngineSettings.KEY_ENABLED, false), "successful apply did not persist enabled=true")
    val before = MonetRuntimeTables.discardCount
    RuntimeConfig.swapFailure = true
    MonetRuntime.reanalyze(app)
    pump(app, runtime, { !MonetRuntime.status.resolving })
    check(MonetRuntimeTables.discardCount == before, "swap failure incorrectly discarded table")
    runtime.close(); runtime.close(); RuntimeMainDispatcher.drain()
    println("PASS first-enable defer, loadFromApk discard, recovery, swap-no-discard")
}

private fun testStartupDeferredLauncherOnly() {
    val (app, runtime) = freshRuntime(enabled = true)
    check(MonetResourceResolver.resolveCount == 0, "startup resolved before resumed LauncherUI")
    val other = OtherActivity(app)
    app.resume(other)
    check(MonetResourceResolver.resolveCount == 0, "other Activity triggered deferred resolve")
    val launcher = LauncherUI(app)
    app.resume(launcher)
    check(launcher.window.decorView.pendingPosted() == 1, "LauncherUI resume did not post deferred resolve")
    check(MonetResourceResolver.resolveCount == 0, "resolve ran before decor.post drain")
    launcher.window.decorView.drainPosted()
    pump(app, runtime, { !MonetRuntime.status.resolving })
    success(runtime)
    println("PASS enabled startup waits for resumed LauncherUI decor.post")
    runtime.close(); RuntimeMainDispatcher.drain()
}

private fun testDisableCancelClearAndLateInstance() {
    val (app, runtime) = freshRuntime()
    val gate = CountDownLatch(1)
    val started = CountDownLatch(1)
    RuntimeConfig.resolveGate = gate
    RuntimeConfig.resolveStarted = started
    MonetRuntime.requestEnabled(app, true)
    check(started.await(3, TimeUnit.SECONDS), "resolver did not enter cancellation test")
    check(MonetRuntime.status.resolving, "resolver state was not resolving")
    MonetRuntime.requestEnabled(app, false)
    check(!MonetEngineSettings.preferences(app).getBoolean(MonetEngineSettings.KEY_ENABLED, true), "disable wrote enabled=true")
    gate.countDown()
    pump(app, runtime, { !MonetRuntime.status.resolving })
    check(!MonetRuntime.status.applied, "cancel/disable left runtime applied")
    runtime.close(); runtime.close(); RuntimeMainDispatcher.drain()

    val (clearApp, clearRuntime) = freshRuntime()
    requestAndWait(clearApp, clearRuntime, true)
    success(clearRuntime)
    MonetEngineSettings.preferences(clearApp).edit().clear().apply()
    RuntimeMainDispatcher.drain()
    check(!MonetRuntime.status.applied, "prefs.clear key=null did not disable applied runtime")
    check(MonetSurfaces.currentValue == null, "prefs.clear key=null left published surfaces")
    clearRuntime.close(); RuntimeMainDispatcher.drain()

    val (oldApp, oldRuntime) = freshRuntime()
    val oldGate = CountDownLatch(1)
    val oldStarted = CountDownLatch(1)
    RuntimeConfig.resolveGate = oldGate
    RuntimeConfig.resolveStarted = oldStarted
    MonetRuntime.requestEnabled(oldApp, true)
    check(oldStarted.await(3, TimeUnit.SECONDS), "old runtime did not start slow resolve")
    oldRuntime.close(); oldRuntime.close()
    val (newApp, newRuntime) = freshRuntime()
    oldGate.countDown()
    requestAndWait(newApp, newRuntime, true)
    success(newRuntime)
    val surfaces = MonetSurfaces.currentValue
    val publishes = MonetSurfaces.publishCount
    RuntimeMainDispatcher.drain()
    check(MonetSurfaces.currentValue === surfaces, "late old runtime changed new surfaces")
    check(MonetSurfaces.publishCount == publishes, "late old runtime published after replacement")
    newRuntime.close(); RuntimeMainDispatcher.drain()
    println("PASS disable/prefs false/cancel/close idempotence and old-instance late-result isolation")
}

private fun testABARace() {
    val (app, runtime) = freshRuntime()
    requestAndWait(app, runtime, true)
    success(runtime)
    val initialAppliedKey = appliedKey(runtime)
    val initialPrimary = MonetSurfaces.currentValue?.first?.primary
    val prefs = MonetEngineSettings.preferences(app)
    val handler = runtimeHandler(runtime)
    val buildStarted = CountDownLatch(1)
    val buildGate = CountDownLatch(1)
    RuntimeConfig.tableBuildStarted = buildStarted
    RuntimeConfig.tableBuildGate = buildGate
    val initialBuilds = MonetRuntimeTables.buildCount
    prefs.edit().putInt(MonetEngineSettings.KEY_SEED_COLOR, 0xFF336699.toInt()).apply()
    handler.drain(includeDelayed = true)
    check(buildStarted.await(3, TimeUnit.SECONDS), "B theme build did not start")
    check(MonetRuntimeTables.buildCount == initialBuilds + 1, "B theme did not build exactly once")
    val bWork = currentWork(runtime)
    check(bWork != null, "B theme build did not expose an in-flight Job")
    prefs.edit().putInt(MonetEngineSettings.KEY_SEED_COLOR, 0xFF07C160.toInt()).apply()
    handler.drain(includeDelayed = true)
    buildGate.countDown()
    pump(app, runtime, { bWork!!.isCompleted })
    check(MonetRuntimeTables.buildCount == initialBuilds + 1, "A-B-A rebuilt A instead of cancelling B and rendering same key")
    check(MonetSurfaces.publishCount >= 2, "A-B-A same-key request did not render surfaces")
    check(appliedKey(runtime) == initialAppliedKey, "A-B-A late B replaced A after same-key preference change")
    check(MonetSurfaces.currentValue?.first?.primary == initialPrimary, "A-B-A final published surface is B instead of A")
    success(runtime)
    runtime.close(); RuntimeMainDispatcher.drain()
    println("PASS real A-B-A in-flight race cancels B and renders same appliedKey")
}

fun main() {
    testFirstEnableAndDiscard()
    testStartupDeferredLauncherOnly()
    testDisableCancelClearAndLateInstance()
    testABARace()
    println("PASS MonetRuntime real JVM state-machine behavior: 4 scenarios")
}
