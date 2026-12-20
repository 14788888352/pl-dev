package t.mma.hooks.items.dpioverride

import android.content.Context
import android.util.DisplayMetrics
import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.tencent.mm.ui.TabIconView
import t.mma.hooks.api.runtime.WeChatVersionApi
import t.mma.hooks.core.BridgeManager
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.preferences.HchatStorage
import t.mma.utils.HLog

class DensityHost {
    fun m() = DisplayMetrics()
    fun wrong() = true
}

private var count = 0
private fun expect(value: Boolean, message: String) { check(value) { message }; count++ }
private val loader = requireNotNull(DensityHost::class.java.classLoader)
private val host = Context()
private val context = FeatureContext(host, loader)
private val prefs = DpiOverrideSettings.preferences(host)
private val registry = HookRegistry.get()
private val metricsMethod = DensityHost::class.java.getMethod("m")
private val tabMethod = TabIconView::class.java.getMethod("b", Integer.TYPE, Integer.TYPE, Integer.TYPE, java.lang.Boolean.TYPE)
private fun save(dpi: Int, enabled: Boolean = true) = check(DpiOverrideSettings.save(prefs, enabled, dpi.toString()))
private fun early() = DpiOverrideFeature.installEarly(host, loader)
private fun newFeature() = DpiOverrideFeature().also { it.install(context) }
private fun checkHooks(dpi: Int) {
    val metrics = DisplayMetrics().apply { scaledDensity = 2.5f }
    val result = HookRegistry.dispatch(metricsMethod, DensityHost(), emptyArray()) {
        expect(metrics.densityDpi == 320, "density must be changed only after return")
        metrics
    }
    expect(result === metrics, "the WeChat result must be mutated in place")
    expect(metrics.densityDpi == dpi && metrics.density == dpi / 160f, "density/dpi conversion")
    expect(metrics.scaledDensity == dpi / 160f * 1.25f, "preserve font scale")
    expect(metrics.widthPixels == 1080 && metrics.heightPixels == 2400 && metrics.xdpi == 411.5f && metrics.ydpi == 412.5f,
        "physical metrics must be untouched")
    expect(HookRegistry.dispatch(metricsMethod, DensityHost(), emptyArray()) { null } == null, "handle null results")
    val tab = TabIconView()
    HookRegistry.dispatch(tabMethod, tab, arrayOf<Any>(1, 2, 3, true)) {
        expect(tab.icon() == dpi * 1.1666666f / 400.0f, "icon scale before method body")
        expect(tab.other() == 13f && TabIconView.global == 17f, "only the first instance float may change")
        null
    }
}

private fun settings() {
    val provider = DpiOverrideSettingsProvider()
    expect(provider.featureId() == "dpi_override" && provider.title() == "微信 DPI 修改", "existing provider identity")
    expect(prefs === HchatStorage.preferences(host, "Hchat_dpi_override_config"), "storage identity")
    expect(!early() && !DpiOverrideSettings.isEnabled(host), "off by default")
    prefs.edit().putBoolean("dpi_override_enable", true).apply()
    expect(DpiOverrideSettings.activeDpi(prefs) == 360, "default 360")
    prefs.edit().putInt("dpi_override_value", 0).apply()
    expect(!early() && !DpiOverrideSettings.isEnabled(host), "legacy zero means follow system")
    prefs.edit().putInt("dpi_override_value", 440).apply()
    expect(DpiOverrideSettings.activeDpi(prefs) == 440, "read pre-existing positive value")
    for (invalid in listOf("", " ", "0", "-1", "+7", "3.5", "x", "2147483648")) {
        expect(!DpiOverrideSettings.save(prefs, false, invalid), "reject $invalid")
        expect(DpiOverrideSettings.activeDpi(prefs) == 440, "invalid edits must be atomic")
    }
    save(Int.MAX_VALUE)
    expect(prefs.getInt("dpi_override_value", 0) == Int.MAX_VALUE, "no arbitrary upper clamp")
    save(360)
}

private fun coldAndLive() {
    expect(!early() && BridgeManager.attempts == 0, "early cache miss never opens DexKit")
    expect(registry.size() == 0, "no partial icon modification on missing density method")
    val feature = newFeature()
    expect(!DexInstallScheduler.runAttempt(), "empty results should retry")
    BridgeManager.matches = listOf(metricsMethod, metricsMethod)
    expect(!DexInstallScheduler.runAttempt() && registry.size() == 0, "ambiguous results should not install")
    BridgeManager.matches = listOf(metricsMethod)
    registry.failNext = tabMethod
    expect(!DexInstallScheduler.runAttempt() && registry.size() == 1, "failure of only icon installation")
    expect(DexInstallScheduler.runAttempt() && registry.size() == 2 && BridgeManager.attempts == 3,
        "retry only missing icon without querying or installing density again: ${HLog.errors}")
    val versionReads = WeChatVersionApi.reads
    checkHooks(360)
    val installed = registry.installed
    save(1); checkHooks(1)
    save(920); checkHooks(920)
    expect(WeChatVersionApi.reads == versionReads, "metrics and icon callbacks must not query host metadata")
    expect(!early() && registry.installed == installed, "no reinstall on hot changes or late attach")
    save(920, false)
    expect(registry.size() == 0, "disable releases both hooks")
    save(430)
    expect(registry.size() == 2 && DexInstallScheduler.pending == null, "hot enable from real method cache")
    checkHooks(430)
    prefs.edit().putInt("dpi_override_value", 0).apply()
    expect(registry.size() == 0, "restored legacy zero removes hooks")
    feature.destroy()
    save(450)
    expect(registry.size() == 0, "feature destruction removes preferences listener")
}

private fun startup() {
    expect(early() && registry.size() == 2, "early cache hit")
    checkHooks(450)
    val installed = registry.installed
    expect(early() && registry.installed == installed, "duplicate early attach is idempotent")
    val feature = newFeature()
    DpiOverrideFeature.destroyEarlyRuntimes()
    expect(registry.size() == 2 && registry.installed == installed && DexInstallScheduler.pending == null,
        "full lifecycle takes over early hooks once")
    feature.destroy()
    expect(early(), "early standalone installation")
    DpiOverrideFeature.destroyEarlyRuntimes()
    expect(registry.size() == 0, "standalone cleanup")
    expect(early(), "early installation prior to disable")
    save(450, false)
    val disabled = newFeature()
    expect(registry.size() == 0, "settings changed before full feature manager startup")
    disabled.destroy()
    save(450)
    WeChatVersionApi.version = "fixture-2"
    expect(!early() && registry.size() == 0, "invalidate old host version")
    val changing = newFeature()
    BridgeManager.onScan = { save(450, false) }
    expect(!DexInstallScheduler.runAttempt() && registry.size() == 0, "disable during query prevents late installation")
    BridgeManager.onScan = null
    save(451)
    val stale = checkNotNull(DexInstallScheduler.pending)
    changing.destroy()
    expect(DexInstallScheduler.pending == null && !stale() && registry.size() == 0, "cancel stale work on teardown")
}

private fun mutableRuntimeKey() {
    expect(!early(), "no cache for the new host")
    WeChatVersionApi.version = "before-manager"
    val reads = WeChatVersionApi.reads
    val feature = newFeature()
    expect(WeChatVersionApi.reads > reads, "early runtime refreshes the host key on cache lookup at takeover")
    WeChatVersionApi.version = "before-query"
    BridgeManager.onScan = { WeChatVersionApi.version = "after-patch" }
    expect(!DexInstallScheduler.runAttempt() && registry.size() == 0, "drop a stale query if the host changes during it")
    BridgeManager.onScan = null
    expect(DexInstallScheduler.runAttempt() && registry.size() == 2, "retry with current host metadata")
    feature.destroy()
    expect(early() && registry.size() == 2, "save descriptor under the host key in effect at successful resolution")
    DpiOverrideFeature.destroyEarlyRuntimes()
}

fun main() {
    check(TabIconView::class.java.resolve().method { }.any { it.self == tabMethod })
    check(TabIconView::class.java.resolve().field { }.any { it.self.name == "icon" })
    settings(); coldAndLive(); startup(); mutableRuntimeKey()
    println("PASS DPI: $count assertions, preferences, live metrics, tab scale, cold/cache/early ownership and teardown")
}
