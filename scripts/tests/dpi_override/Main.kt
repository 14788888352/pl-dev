package t.mma.hooks.items.dpioverride

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Bundle
import android.os.PersistableBundle
import android.util.DisplayMetrics
import java.util.Locale
import kotlin.math.abs
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.core.HookRegistry
import t.mma.preferences.HchatStorage

private var checks = 0

private fun expect(value: Boolean, message: String) {
    checks++
    check(value) { message }
}

private fun close(actual: Float, expected: Float, label: String) =
    expect(abs(actual - expected) < 0.0002f, "$label: expected $expected, got $actual")

private fun resource(dpi: Int, width: Int = 1080, height: Int = 2400, scale: Float = 1.25f): Resources {
    val configuration = Configuration().apply {
        densityDpi = dpi
        screenWidthDp = width * 160 / dpi
        screenHeightDp = height * 160 / dpi
        smallestScreenWidthDp = minOf(screenWidthDp, screenHeightDp)
        fontScale = scale
        orientation = 1
        locale = Locale.SIMPLIFIED_CHINESE
    }
    val metrics = DisplayMetrics().apply {
        densityDpi = dpi
        density = dpi / 160f
        scaledDensity = density * scale
        xdpi = 411.5f
        ydpi = 412.5f
        widthPixels = width
        heightPixels = height
    }
    return Resources().apply { seed(configuration, metrics) }
}

private fun target(context: Context, value: Int, enabled: Boolean = true) {
    DpiOverrideSettings.preferences(context).apply {
        putBoolean(DpiOverrideSettings.KEY_ENABLE, enabled)
        putInt(DpiOverrideSettings.KEY_DPI, value)
    }
}

private fun testSettings() {
    val context = Context()
    HchatStorage.reset()
    expect(!DpiOverrideSettings.isEnabled(context), "default settings must be disabled")
    for (value in listOf(Int.MIN_VALUE, -1, 1, 119, 120, 121, 333, 639, 640, 641, Int.MAX_VALUE)) {
        val normalized = DpiOverrideSettings.normalizeDpi(value)
        expect(normalized in 120..640, "normalized DPI outside supported bounds: $value")
        expect(normalized == value.coerceIn(120, 640), "DPI normalize changed valid custom input")
    }
    expect(DpiOverrideSettings.normalizeDpi(0) == 0, "system-density sentinel must remain zero")
    target(context, 0)
    expect(!DpiOverrideSettings.isEnabled(context), "system-density sentinel must be inactive")
    target(context, 333)
    expect(DpiOverrideSettings.isEnabled(context), "enabled custom DPI must be active")
    target(context, 333, false)
    expect(!DpiOverrideSettings.isEnabled(context), "disabled override must be inactive")
}

private fun testGeometry() {
    val original = resource(480, 1440, 3120, 1.3f)
    val configuration = original.configuration
    val metrics = original.displayMetrics
    for (dpi in 120..640) {
        val result = DpiOverrideGeometry.configuration(configuration, dpi)
        val display = DpiOverrideGeometry.metrics(metrics, dpi, configuration.fontScale)
        expect(result !== configuration, "configuration must be copied")
        expect(display !== metrics, "metrics must be copied")
        expect(result.densityDpi == dpi && display.densityDpi == dpi, "DPI mismatch")
        val expectedWidth = ((configuration.screenWidthDp.toLong() * 480 + dpi / 2) / dpi).toInt()
        val expectedHeight = ((configuration.screenHeightDp.toLong() * 480 + dpi / 2) / dpi).toInt()
        expect(result.screenWidthDp == expectedWidth, "screenWidthDp must preserve physical width")
        expect(result.screenHeightDp == expectedHeight, "screenHeightDp must preserve physical height")
        expect(result.smallestScreenWidthDp == expectedWidth, "smallest width must scale independently")
        expect(result.orientation == configuration.orientation && result.locale == configuration.locale,
            "orientation and locale must remain native")
        close(result.fontScale, 1.3f, "fontScale")
        close(display.density, dpi / 160f, "density")
        close(display.scaledDensity, dpi / 160f * 1.3f, "scaled density")
        close(display.xdpi, metrics.xdpi, "physical xdpi")
        close(display.ydpi, metrics.ydpi, "physical ydpi")
        expect(display.widthPixels == 1440 && display.heightPixels == 3120, "pixel dimensions must remain native")
    }
    expect(configuration.densityDpi == 480 && metrics.densityDpi == 480,
        "geometry must not mutate input objects")
    expect(configuration.screenWidthDp == 480 && configuration.screenHeightDp == 1040,
        "geometry mutated source screen dimensions")

    val unknown = Configuration().apply {
        densityDpi = 0
        screenWidthDp = 0
        screenHeightDp = -1
        smallestScreenWidthDp = 100
    }
    val unscaled = DpiOverrideGeometry.configuration(unknown, 320)
    expect(unscaled.screenWidthDp == 0 && unscaled.screenHeightDp == -1 && unscaled.smallestScreenWidthDp == 100,
        "unknown source density/dimensions must not be invented")
    val unusable = DisplayMetrics().apply { density = 0f; scaledDensity = 0f }
    close(DpiOverrideGeometry.metrics(unusable, 320, 1.6f).scaledDensity, 3.2f, "fontScale fallback")
    close(DpiOverrideGeometry.metrics(unusable, 320, 0f).scaledDensity, 2f, "invalid fontScale fallback")
    val customRatio = DisplayMetrics().apply { density = 3f; scaledDensity = 4.5f }
    close(DpiOverrideGeometry.metrics(customRatio, 320, 1.1f).scaledDensity, 3f, "native scaled-density ratio")
}

private fun testRuntimeLifecycle() {
    HchatStorage.reset()
    HookRegistry.get().reset()
    val hostResources = resource(400)
    val currentResources = resource(480)
    val host = Context("com.tencent.mm", hostResources)
    WeChatApis.current.activity = Activity("com.tencent.mm", currentResources)
    target(host, 320)
    val errors = ArrayList<Pair<String, Throwable?>>()
    val runtime = DpiOverrideRuntime(host) { message, error -> errors.add(message to error) }
    runtime.install()
    expect(HookRegistry.get().size() == 4, "runtime must install exact SDK Hooks including both create overloads")
    expect(hostResources.configuration.densityDpi == 320, "host resources must be overridden")
    expect(currentResources.configuration.densityDpi == 320, "current Activity resources must be overridden")
    expect(hostResources.configuration.screenWidthDp == 540, "host screen width did not rescale")
    expect(hostResources.maximumNesting <= 2, "runtime update recursed")
    close(hostResources.displayMetrics.xdpi, 411.5f, "runtime physical xdpi")

    val newResources = resource(440)
    val newActivity = Activity("com.tencent.mm", newResources)
    Instrumentation().callActivityOnCreate(newActivity, Bundle())
    expect(newResources.configuration.densityDpi == 320, "new Activity resources must be overridden before create")
    val persistentResources = resource(360)
    Instrumentation().callActivityOnCreate(Activity("com.tencent.mm", persistentResources), Bundle(), PersistableBundle())
    expect(persistentResources.configuration.densityDpi == 320, "persistable create overload must be covered")
    val resumedResources = resource(420)
    Activity("com.tencent.mm", resumedResources).resumeForTest()
    expect(resumedResources.configuration.densityDpi == 320, "Activity resume must apply new resources")
    val foreignResources = resource(560)
    val foreignActivity = Activity("other.package", foreignResources)
    Instrumentation().callActivityOnCreate(foreignActivity, Bundle())
    foreignActivity.resumeForTest()
    expect(foreignResources.configuration.densityDpi == 560, "foreign package resources must remain untouched")

    val nativeConfig = Configuration(hostResources.configuration).apply {
        densityDpi = 480
        screenWidthDp = 800
        screenHeightDp = 360
        smallestScreenWidthDp = 360
        orientation = 2
        locale = Locale.FRANCE
        fontScale = 1.4f
    }
    val nativeMetrics = DisplayMetrics().also { it.setTo(hostResources.displayMetrics) }.apply {
        densityDpi = 480
        density = 3f
        scaledDensity = 4.2f
        widthPixels = 2400
        heightPixels = 1080
    }
    hostResources.updateConfiguration(nativeConfig, nativeMetrics)
    expect(nativeConfig.densityDpi == 480 && nativeConfig.screenWidthDp == 800,
        "Hook must not mutate native configuration argument")
    expect(nativeMetrics.densityDpi == 480, "Hook must not mutate native metrics argument")
    expect(hostResources.configuration.densityDpi == 320, "native refresh must retain target DPI")
    expect(hostResources.configuration.orientation == 2 && hostResources.configuration.locale == Locale.FRANCE,
        "native orientation/locale must survive override")
    close(hostResources.displayMetrics.scaledDensity, 2.8f, "native refresh font scaling")
    expect(hostResources.maximumNesting <= 2, "native configuration update recursed")
    val hooksBefore = HookRegistry.get().size()
    runtime.install()
    expect(HookRegistry.get().size() == hooksBefore, "repeated install must be idempotent")

    runtime.destroy()
    expect(HookRegistry.get().size() == 0, "destroy must release all Hooks")
    expect(hostResources.configuration.densityDpi == 480, "destroy must restore latest native density")
    expect(hostResources.configuration.orientation == 2 && hostResources.configuration.locale == Locale.FRANCE,
        "destroy must not roll back orientation or locale")
    close(hostResources.configuration.fontScale, 1.4f, "destroy fontScale")
    close(hostResources.displayMetrics.scaledDensity, 4.2f, "destroy scaled density")
    expect(currentResources.configuration.densityDpi == 480 && newResources.configuration.densityDpi == 440 &&
        persistentResources.configuration.densityDpi == 360 && resumedResources.configuration.densityDpi == 420,
        "destroy must restore every owned Resources independently")
    expect(errors.isEmpty(), "normal lifecycle emitted failures: $errors")
    val afterDestroy = hostResources.updateCalls
    runtime.destroy()
    runtime.install()
    expect(HookRegistry.get().size() == 0 && hostResources.updateCalls == afterDestroy,
        "closed runtime must not reactivate or mutate resources")
    Instrumentation().callActivityOnCreate(Activity("com.tencent.mm", newResources), Bundle())
    expect(newResources.configuration.densityDpi == 440, "closed callbacks must not modify resources")
    WeChatApis.current.activity = null
}

private fun testFailureRestore() {
    HchatStorage.reset()
    HookRegistry.get().reset()
    val resources = resource(400)
    val host = Context("com.tencent.mm", resources)
    target(host, 320)
    val errors = ArrayList<String>()
    val first = DpiOverrideRuntime(host) { message, _ -> errors.add(message) }
    first.install()
    resources.failUpdates = 1
    first.destroy()
    expect(errors.size == 1, "restore failure must be reported")
    expect(resources.configuration.densityDpi == 320, "injected restore failure must leave old override")
    expect(HookRegistry.get().size() == 0, "restore failure must still release Hooks")
    target(host, 360)
    val second = DpiOverrideRuntime(host) { message, _ -> errors.add(message) }
    second.install()
    expect(resources.configuration.densityDpi == 360, "reenable after failed restore must apply new target")
    second.destroy()
    expect(resources.configuration.densityDpi == 400, "failed restore snapshot must survive until successful retry")

    target(host, 320)
    val third = DpiOverrideRuntime(host) { message, _ -> errors.add(message) }
    third.install()
    val failedActivityResources = resource(440).apply { failUpdates = 1 }
    Instrumentation().callActivityOnCreate(Activity("com.tencent.mm", failedActivityResources), Bundle())
    expect(failedActivityResources.configuration.densityDpi == 440, "failed create hook must leave native resources")
    Activity("com.tencent.mm", failedActivityResources).resumeForTest()
    expect(failedActivityResources.configuration.densityDpi == 320, "resume must retry failed page update")
    third.destroy()
    expect(failedActivityResources.configuration.densityDpi == 440, "retried resources must restore their native density")
    expect(HookRegistry.get().size() == 0, "failure tests leaked Hooks")
}

private fun testInstallFailureAndSystemIsolation() {
    HchatStorage.reset()
    HookRegistry.get().reset()
    val resources = resource(460).apply { failUpdates = 1 }
    val host = Context("com.tencent.mm", resources)
    target(host, 320)
    val errors = ArrayList<String>()
    val failed = DpiOverrideRuntime(host) { message, _ -> errors.add(message) }
    var threw = false
    try { failed.install() } catch (_: IllegalStateException) { threw = true }
    expect(threw, "initial update failure must propagate to runtime owner")
    expect(HookRegistry.get().size() == 0, "initial update failure must release already installed Hooks")
    expect(resources.configuration.densityDpi == 460, "initial failure cleanup must preserve native DPI")
    val count = resources.updateCalls
    failed.install()
    expect(resources.updateCalls == count && HookRegistry.get().size() == 0,
        "failed closed runtime must not install itself again")

    val system = Resources.getSystem()
    val originalDpi = system.configuration.densityDpi
    val originalCalls = system.updateCalls
    target(host, 320)
    val safe = DpiOverrideRuntime(host) { message, _ -> errors.add(message) }
    safe.install()
    Instrumentation().callActivityOnCreate(Activity("com.tencent.mm", system), Bundle())
    Activity("com.tencent.mm", system).resumeForTest()
    expect(system.configuration.densityDpi == originalDpi && system.updateCalls == originalCalls,
        "global system Resources must never be modified or tracked")
    safe.destroy()
    expect(system.configuration.densityDpi == originalDpi && system.updateCalls == originalCalls,
        "destroy must not attempt a system Resources restore")
    expect(HookRegistry.get().size() == 0, "system isolation test leaked Hooks")

    target(host, 0)
    val invalid = DpiOverrideRuntime(host) { _, _ -> }
    var invalidThrew = false
    try { invalid.install() } catch (_: IllegalStateException) { invalidThrew = true }
    expect(invalidThrew && HookRegistry.get().size() == 0,
        "zero target must fail before any Hook installation")
    invalid.destroy()
}

fun main() {
    testSettings()
    testGeometry()
    testRuntimeLifecycle()
    testFailureRestore()
    testInstallFailureAndSystemIsolation()
    println("PASS DPI override: $checks assertions; complete production settings/geometry/runtime compiled and executed")
}
