package t.mma.hooks.items.monetengine

import android.app.Application
import android.content.pm.PackageManager
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.items.monetengine.engine.MonetResourceResolver
import t.mma.hooks.items.monetengine.engine.MonetThemeRenderer
import t.mma.preferences.TermsGate
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private val loader = FeatureContext::class.java.classLoader
private fun live(): MonetRuntime? {
    val f = MonetRuntime::class.java.getDeclaredField("live"); f.isAccessible = true
    return f.get(null) as? MonetRuntime
}
private fun fresh(): Application {
    live()?.close()
    RuntimeMainDispatcher.drain()
    MonetAssetInjector.reset(); MonetResourceResolver.reset(); RuntimeConfig.reset()
    PackageManager.version = "8.0.80"; PackageManager.code = 3220L
    TermsGate.accepted = true; Application.process = "com.tencent.mm"
    android.os.Build.VERSION.SDK_INT = 35
    return Application().also { MonetEngineSettings.preferences(it).edit().putBoolean("enabled", true).apply() }
}
private fun seed(app: Application): File {
    val dir = File(app.cacheDir, "Hchat_monet_runtime_1970").apply { mkdirs() }
    val fingerprint = MonetResourceResolver.fingerprint(MonetAssetInjector.hosts.map(::File), "runtime-test")
    val bound = RuntimeConfig.resolverBindings.copy(fingerprint = fingerprint)
    MonetResourceResolver.store(dir, bound)
    val state = MonetPaletteResolver.currentState(app, MonetEngineSettings.read(MonetEngineSettings.preferences(app)))
    val file = File(dir, "runtime-${fingerprint}-${state.key}.apk")
    ZipOutputStream(file.outputStream()).use { it.putNextEntry(ZipEntry("resources.arsc")); it.write(byteArrayOf(1)); it.closeEntry() }
    return file
}
private fun early(app: Application) = MonetEngineFeature.installEarly8080(app, loader)
private fun enabled(app: Application) = MonetEngineSettings.isEnabled(app)
private class ColdBehaviorFailure(val scenario: String) : AssertionError(scenario)
private fun behavior(condition: Boolean, scenario: String) {
    if (!condition) throw ColdBehaviorFailure(scenario)
}
fun main() {
    try {
        runChecks()
    } catch (failure: ColdBehaviorFailure) {
        println("COLD_BEHAVIOR_ASSERT:${failure.scenario}")
        kotlin.system.exitProcess(42)
    }
}
private fun runChecks() {
    var app = fresh(); val file = seed(app)
    val sentinel = File(file.parentFile, "bindings-deadbeef.json").apply { writeText("keep") }
    early(app); val owner = live(); behavior(owner != null && MonetRuntime.status.applied, "early-cache-applied")
    check(sentinel.isFile) // Production prune would remove a different-fingerprint owned file.
    check(MonetAssetInjector.installCount == 1 && MonetAssetInjector.swapCount == 1)
    early(app); check(live() === owner && MonetAssetInjector.installCount == 1)
    val formal = MonetRuntime(app, FeatureContext(app)); formal.start(); formal.start()
    behavior(live() === owner && app.lifecycleCallbackCount() == 1, "formal-adopts-same-owner")
    check(MonetAssetInjector.installCount == 1 && MonetAssetInjector.swapCount == 1)
    check(MonetResourceResolver.resolveCount == 0 && MonetThemeRenderer.renderCount == 0 && file.isFile)
    formal.close(); check(live() == null)
    println("PASS cold cached early -> repeated early -> formal adoption: one install/swap/callback, zero resolve/render")

    for (kind in listOf("missing-binding", "deleted", "corrupt", "key-mismatch")) {
        app = fresh()
        if (kind != "missing-binding") {
            val table = seed(app)
            when(kind) {
                "deleted" -> table.delete()
                "corrupt" -> table.writeText("bad zip")
                "key-mismatch" -> MonetAssetInjector.hosts = listOf("other.apk")
            }
        }
        early(app)
        check(live() == null && enabled(app) && MonetAssetInjector.installCount == 0)
        behavior(MonetResourceResolver.resolveCount == 0 && MonetThemeRenderer.renderCount == 0,
            "early-cache-only-$kind")
    }
    println("PASS four early cache misses preserve enabled preference, zero install/Dex/render")

    for (kind in listOf("terms", "version", "code", "process", "disabled", "api")) {
        app = fresh(); seed(app)
        when(kind) {
            "terms" -> TermsGate.accepted = false
            "version" -> PackageManager.version = "8.0.78"
            "code" -> PackageManager.code = 3221L
            "process" -> Application.process = "com.tencent.mm:tools"
            "disabled" -> MonetEngineSettings.preferences(app).edit().putBoolean("enabled", false).apply()
            "api" -> android.os.Build.VERSION.SDK_INT = 29
        }
        early(app); check(live() == null && MonetAssetInjector.installCount == 0)
    }
    println("PASS Terms/version/code/process/disabled/API isolation")

    app = fresh(); seed(app); early(app); val old = live()!!
    MonetAssetInjector.hosts = listOf("changed.apk")
    val replacement = MonetRuntime(app, FeatureContext(app)); replacement.start()
    check(live() === replacement && !MonetRuntime.status.applied)
    val surface = MonetSurfaces.currentValue
    old.close(); check(live() === replacement && MonetSurfaces.currentValue === surface)
    replacement.close()
    println("PASS changed host rejects adoption; late old close preserves replacement")

    app = fresh(); seed(app); early(app); val previous = live()!!
    val differentLoader = object : ClassLoader(loader) {}
    val changedLoaderRuntime = MonetRuntime(app, FeatureContext(app, differentLoader)); changedLoaderRuntime.start()
    check(live() === changedLoaderRuntime && live() !== previous)
    changedLoaderRuntime.close()
    println("PASS loader identity mismatch rejects adoption")

    app = fresh(); seed(app)
    android.content.res.loader.ResourcesProvider.failLoad = true
    early(app)
    check(live() == null && enabled(app))
    android.content.res.loader.ResourcesProvider.failLoad = false
    early(app); check(MonetRuntime.status.applied)
    live()!!.close()
    println("PASS early provider failure preserves enabled preference and supports retry")

    app = fresh(); seed(app); PackageManager.version = "8.0.78"; PackageManager.code = 3180L
    early(app); check(live() == null)
    val legacy = MonetRuntime(app, FeatureContext(app)); legacy.start()
    check(MonetRuntime.status.applied && live() === legacy)
    legacy.close()
    println("PASS legacy version retains normal feature installation")

    app = fresh(); seed(app); early(app)
    val prefs = MonetEngineSettings.preferences(app)
    prefs.edit().putBoolean("enabled", false).apply()
    prefs.edit().putBoolean("enabled", true).apply()
    check(MonetAssetInjector.installCount == 1 && !MonetRuntime.status.applied && enabled(app))
    val resumed = MonetRuntime(app, FeatureContext(app)); resumed.start()
    check(MonetRuntime.status.applied && MonetAssetInjector.installCount == 2)
    resumed.close()
    println("PASS disabled early owner cannot reactivate/build until formal context adoption")

    app = fresh(); seed(app)
    Thread { early(app) }.also { it.start(); it.join() }
    check(live() == null && enabled(app) && MonetAssetInjector.installCount == 0)
    println("PASS off-main early call has zero hooks and preserves enabled preference")

    app = fresh(); seed(app); early(app)
    val facade = MonetRuntime(app, FeatureContext(app)); facade.start()
    val retiredOwner = live()!!
    Thread { facade.close() }.also { it.start(); it.join() }
    val nextOwner = MonetRuntime(app, FeatureContext(app)); nextOwner.start()
    val nextSurface = MonetSurfaces.currentValue
    val mainField = MonetRuntime::class.java.getDeclaredField("main").apply { isAccessible = true }
    (mainField.get(retiredOwner) as android.os.Handler).drain()
    facade.close()
    check(live() === nextOwner && MonetRuntime.status.applied && MonetSurfaces.currentValue === nextSurface)
    nextOwner.close()
    println("PASS queued old facade close and repeated release cannot clear new owner surfaces")
    println("PASS 18 deterministic production Runtime/Tables/Feature cold-start scenarios")
}
