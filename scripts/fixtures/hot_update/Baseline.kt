package t.mma.hooks.items.hotupdate

import android.content.Context
import java.io.File
import java.lang.reflect.Method
import t.mma.hooks.core.HookRegistry
import t.mma.preferences.HchatStorage
import org.luckypray.dexkit.DexKitBridge

private const val RESPONSE = "com.tencent.mm.plugin.hp.util.TinkerSyncResponse"
private fun enabled(context: Context, value: Boolean) {
    HchatStorage.preferences(context, DisableHotUpdateSettings.PREFS_NAME).edit()
        .putBoolean(DisableHotUpdateSettings.KEY_ENABLE, value).commit()
}

internal fun legacyPipeline(loader: ClassLoader): List<Method> = listOf(
    loader.loadClass("com.tencent.mm.plugin.hp.fixture.Consumer").getDeclaredMethod("consume", loader.loadClass(RESPONSE)),
    loader.loadClass("com.tencent.mm.plugin.hp.fixture.Upgrade").getDeclaredMethod("apply", File::class.java),
    loader.loadClass("com.tencent.mm.plugin.hp.fixture.Manual").getDeclaredMethod("run", String::class.java, loader.loadClass(RESPONSE)),
    loader.loadClass("com.tencent.mm.hotpatch.LegacyTinkerCore\$PatchService").getDeclaredMethod("complete", loader.loadClass("com.tencent.tinker.lib.service.PatchResult"))
)

private fun invoke(method: Method, loader: ClassLoader, original: () -> Any?): Any? {
    val args = method.parameterTypes.map { type ->
        when (type) {
            File::class.java -> File("fixture-patch.apk")
            String::class.java -> "fixture-patch.apk"
            else -> type.getDeclaredConstructor().newInstance()
        }
    }.toTypedArray()
    val receiver = method.declaringClass.getDeclaredConstructor().newInstance()
    return HookRegistry.fire(method, receiver, *args, original = original)
}

internal fun baseline(case: String) {
    val context = Context()
    val loader = MainMarker::class.java.classLoader!!
    val bridge = DexKitBridge()
    val methods = legacyPipeline(loader)
    when (case) {
        "enabled" -> {
            enabled(context, true)
            DisableHotUpdateFeature.install(context, loader, bridge)
            check(methods.all { HookRegistry.active(it) == 1 }) { "Enabled hot-update pipeline not fully installed" }
            var originals = 0
            methods.forEach { invoke(it, loader) { originals++; null } }
            check(originals == 0) { "Enabled pipeline executed $originals originals" }
            println("PASS enabled: four pipeline hooks suppress their original calls")
        }
        "disabled" -> {
            check(!DisableHotUpdateFeature.isEnabled(context)) { "Default changed" }
            DisableHotUpdateFeature.installEarly(context, loader)
            DisableHotUpdateFeature.install(context, loader, bridge)
            check(HookRegistry.active() == 0 && bridge.queries == 0) { "Disabled feature installed or queried DexKit" }
            var originals = 0
            methods.forEach { invoke(it, loader) { originals++; null } }
            check(originals == 4)
            println("PASS disabled: default off, zero hooks/queries, four originals preserved")
        }
        "dynamic-off" -> {
            enabled(context, true)
            DisableHotUpdateFeature.install(context, loader, bridge)
            enabled(context, false)
            var originals = 0
            methods.forEach { invoke(it, loader) { originals++; null } }
            println("OBSERVE installed=${HookRegistry.active()} originalsAfterDisable=$originals expected=4")
            check(originals == 4) { "Turning off the 8.0.80 feature leaves $originals/4 original calls reachable" }
            enabled(context, true)
            methods.forEach { invoke(it, loader) { originals++; null } }
            check(originals == 4) { "Re-enable failed to resume blocking" }
            println("PASS live on/off/on: callbacks read current preference")
        }
        "late-retry" -> {
            enabled(context, true)
            val failed = methods[2]
            HookRegistry.failures[failed] = 1
            DisableHotUpdateFeature.install(context, loader, bridge)
            check(HookRegistry.active(failed) == 0) { "Failure injection not observed" }
            val others = methods.filter { it != failed }.associateWith { HookRegistry.active(it) }
            DisableHotUpdateFeature.install(context, loader, bridge)
            println("OBSERVE failedMethodHooks=${HookRegistry.active(failed)} expected=1 attempts=${HookRegistry.attempts[failed]}")
            check(HookRegistry.active(failed) == 1) { "A failed late hook was marked installed and never retried" }
            check(others.all { (method, count) -> HookRegistry.active(method) == count }) { "Retry duplicated successful hooks" }
            DisableHotUpdateFeature.install(context, loader, bridge)
            check(methods.all { HookRegistry.active(it) == 1 }) { "Repeated install duplicated pipeline hooks" }
            println("PASS partial install: failed Method retried, successful Methods remain single")
        }
        "legacy" -> {
            context.packageManager.info.versionName = "8.0.78"
            context.packageManager.info.versionCode = 3180
            context.packageManager.info.longVersionCode = 3180L
            enabled(context, true)
            DisableHotUpdateFeature.installEarly(context, loader)
            check(HookRegistry.active() == 0) { "Legacy early behavior changed" }
            DisableHotUpdateFeature.install(context, loader, bridge)
            check(methods.all { HookRegistry.active(it) == 1 }) { "Legacy late behavior removed" }
            enabled(context, false)
            var originals = 0
            methods.forEach { invoke(it, loader) { originals++; null } }
            check(originals == 0) { "Legacy callback behavior changed outside target build" }
            println("PASS 8.0.78 legacy empty early and previous late callback semantics preserved")
        }
        else -> error("Unknown case $case")
    }
}
private class MainMarker
