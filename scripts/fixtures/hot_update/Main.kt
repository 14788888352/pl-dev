package t.mma.hooks.items.hotupdate

import android.content.Context
import android.content.Intent
import com.tencent.tinker.loader.TinkerLoader
import com.tencent.tinker.loader.app.TinkerApplication
import com.tencent.tinker.loader.shareutil.Guard
import com.tencent.tinker.loader.shareutil.ShareIntentUtil
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import org.luckypray.dexkit.DexKitBridge
import t.mma.hooks.api.runtime.WeChatVersionApi
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.preferences.HchatStorage
import t.mma.preferences.MemoryPreferences

private val parentLoader = TinkerLoader::class.java.classLoader!!
private fun setEnabled(context: Context, value: Boolean) {
    HchatStorage.preferences(context, DisableHotUpdateSettings.PREFS_NAME).edit()
        .putBoolean(DisableHotUpdateSettings.KEY_ENABLE, value).commit()
}
private fun preferences(context: Context) = HchatStorage.preferences(context, DisableHotUpdateSettings.PREFS_NAME) as MemoryPreferences
// Invoke public production APIs so the same fixtures also compile old Git sources.
private fun target(context: Context?, loader: ClassLoader?): Boolean =
    DisableHotUpdateFeature::class.java.getMethod("installTarget", Context::class.java, ClassLoader::class.java)
        .invoke(null, context, loader) == true
private fun isTarget(context: Context?): Boolean =
    DisableHotUpdateFeature::class.java.getMethod("isTargetBuild", Context::class.java).invoke(null, context) == true
private fun early(context: Context?, loader: ClassLoader?): Boolean =
    DisableHotUpdateFeature::class.java.getMethod("installEarly", Context::class.java, ClassLoader::class.java)
        .invoke(null, context, loader) == true

private fun loaderMethod(loader: ClassLoader): Method = loader.loadClass("com.tencent.tinker.loader.TinkerLoader")
    .declaredMethods.single { it.name == "tryLoadPatchFilesInternal" && it.parameterCount == 3 &&
        it.parameterTypes[2].name == "[Lcom.tencent.tinker.loader.shareutil.Guard;" }
private fun submitMethod(loader: ClassLoader): Method = loader.loadClass("f56.b").getDeclaredMethod("b", String::class.java, String::class.java)
private fun originals(method: Method, vararg args: Any?, result: Any? = null): Pair<Any?, Int> {
    var calls = 0
    val receiver = if (Modifier.isStatic(method.modifiers)) null else method.declaringClass.getDeclaredConstructor().newInstance()
    val value = HookRegistry.fire(method, receiver, *args) { calls++; result }
    return value to calls
}
private fun normalEarlyArgs(): Array<Any?> = arrayOf(TinkerApplication(), Intent(), arrayOf(Guard()))

private class HostLoader(private val variant: File? = null, private val missing: Set<String> = emptySet()) : ClassLoader(parentLoader) {
    override fun loadClass(name: String, resolve: Boolean): Class<*> = synchronized(this) {
        if (name in missing) throw ClassNotFoundException("Fixture missing $name")
        if (name.startsWith("com.tencent.tinker.") || name.startsWith("sn0.") || name.startsWith("f56.") || name.startsWith("hw4.") ||
            name.startsWith("xf3.") || name.startsWith("com.tencent.mm.")) {
            val loaded = findLoadedClass(name) ?: run {
                val relative = name.replace('.', '/') + ".class"
                val changed = variant?.resolve(relative)
                val bytes = if (changed != null && changed.isFile) changed.readBytes()
                    else parentLoader.getResourceAsStream(relative)?.use { it.readBytes() } ?: throw ClassNotFoundException(name)
                defineClass(name, bytes, 0, bytes.size)
            }
            if (resolve) resolveClass(loaded)
            loaded
        } else super.loadClass(name, resolve)
    }
}

private fun verifyTargetOnly(loader: ClassLoader) {
    check(HookRegistry.active(loaderMethod(loader)) == 1)
    check(HookRegistry.active(submitMethod(loader)) == 1)
    check(HookRegistry.handles.filter { it.active && it.method.declaringClass.classLoader === loader }.size == 2) {
        "Target profile hooked an unrelated method"
    }
}

fun main(args: Array<String>) {
    val case = args.first()
    if (case.startsWith("baseline-")) { baseline(case.removePrefix("baseline-")); return }
    if (case == "legacy") { baseline("legacy"); return }
    val context = Context()
    val bridge = DexKitBridge()
    val loader = parentLoader
    when (case) {
        "enabled" -> {
            setEnabled(context, true)
            check(isTarget(context))
            check(early(context, loader) && HookRegistry.active() == 1)
            DisableHotUpdateFeature.install(context, loader, null)
            verifyTargetOnly(loader)
            check(target(context, loader))
            verifyTargetOnly(loader)
            DisableHotUpdateFeature.install(context, loader, bridge)
            verifyTargetOnly(loader)
            check(bridge.queries == 0 && WeChatVersionApi.runtimeReads == 0) { "Exact target used DexKit or cache" }
            val submit = originals(submitMethod(loader), "fixture-patch.apk", "fixture-md5", result = 0)
            check(submit == (-1 to 0)) { "Native patch submission must fail with -1, not success 0/null" }
            val earlyResult = originals(loaderMethod(loader), *normalEarlyArgs())
            check(earlyResult == (null to 0))
            println("PASS enabled exact 8.0.80/3220: only private void loader + public instance int receiver check; no DexKit/cache; native -1 result")
        }
        "disabled" -> {
            check(!DisableHotUpdateFeature.isEnabled(context))
            check(!early(context, loader) && !target(context, loader))
            DisableHotUpdateFeature.install(context, loader, bridge)
            check(HookRegistry.active() == 0 && bridge.queries == 0)
            check(originals(submitMethod(loader), "fixture-patch.apk", "fixture-md5", result = 0) == (0 to 1))
            val values = normalEarlyArgs()
            check(originals(loaderMethod(loader), *values) == (null to 1))
            check((values[1] as Intent).getIntExtra("intent_return_code", 99) == 99)
            check(!early(null, loader) && !early(context, null) && !target(null, loader) && !target(context, null))
            check(!isTarget(null))
            println("PASS default off/null inputs: zero hooks/queries, native calls and Intent untouched")
        }
        "early-contract" -> {
            setEnabled(context, true)
            check(early(context, loader)) { "Early target hook absent: actualHooks=${HookRegistry.active()} expected=1" }
            val engine = TinkerLoader()
            val app = TinkerApplication()
            val intent = Intent().putExtra("existing_extra", 73)
            val returned = engine.fixtureOuterTryLoad(app, intent)
            check(returned === intent && engine.outerCalls == 1 && engine.internalCalls == 0)
            check(intent.getIntExtra("intent_return_code", 99) == -1)
            check(intent.getIntExtra("existing_extra", 0) == 73 && intent.getIntExtra("fixture_outer_cost", 0) == 42)
            check(intent.getIntExtra("fixture_patch_loaded", 0) == 0)
            check(ShareIntentUtil.intents.single() === intent)
            check(Modifier.isPrivate(loaderMethod(loader).modifiers) && !Modifier.isStatic(loaderMethod(loader).modifiers))
            check(loaderMethod(loader).returnType == Void.TYPE)
            val flags = TinkerApplication::class.java.getDeclaredMethod("getTinkerFlags")
            check(HookRegistry.active(flags) == 0 && originals(flags, result = 7) == (7 to 1))
            println("PASS early ABI: existing Intent identity/extras retained, return code -1, void/null short circuit; outer timing and global flags preserved")
        }
        "dynamic-off" -> {
            setEnabled(context, true)
            check(target(context, loader))
            check(originals(submitMethod(loader), "x", "md5", result = 0) == (-1 to 0))
            check(originals(loaderMethod(loader), *normalEarlyArgs()) == (null to 0))
            setEnabled(context, false)
            val values = normalEarlyArgs()
            check(originals(submitMethod(loader), "x", "md5", result = 0) == (0 to 1))
            check(originals(loaderMethod(loader), *values) == (null to 1))
            check((values[1] as Intent).getIntExtra("intent_return_code", 99) == 99)
            setEnabled(context, true)
            check(originals(submitMethod(loader), "x", "md5", result = 0) == (-1 to 0))
            check(originals(loaderMethod(loader), *normalEarlyArgs()) == (null to 0))
            verifyTargetOnly(loader)
            println("PASS live on/off/on: both installed callbacks read current preference, off preserves originals/Intent without reinstall")
        }
        "late-retry", "early-retry" -> {
            setEnabled(context, true)
            val failed = if (case == "late-retry") submitMethod(loader) else loaderMethod(loader)
            val successful = if (case == "late-retry") loaderMethod(loader) else submitMethod(loader)
            HookRegistry.failures[failed] = 1
            check(!target(context, loader))
            check(HookRegistry.active(failed) == 0 && HookRegistry.active(successful) == 1)
            check(target(context, loader))
            check(HookRegistry.attempts[failed] == 2 && HookRegistry.attempts[successful] == 1)
            check(target(context, loader))
            verifyTargetOnly(loader)
            check(HookRegistry.attempts[failed] == 2 && HookRegistry.attempts[successful] == 1)
            println("PASS $case: aggregate false on one failure, other path still installs, retry repairs only failed Method, no duplicate")
        }
        "submission-lifecycle" -> {
            val receiver = sn0.v()
            val asInterface: f56.c = receiver
            check(asInterface.a("allowed-patch.apk") == 0)
            check(receiver.oldServiceStops == 1 && receiver.md5Computations == 1 && receiver.validations == 1)
            check(receiver.reportCycles == 1 && receiver.binds == 1 && receiver.serviceStarts == 1 && receiver.rejections.isEmpty())
            setEnabled(context, true)
            check(target(context, loader))
            check(asInterface.a("blocked-patch.apk") == -1)
            check(receiver.oldServiceStops == 2 && receiver.md5Computations == 2 && receiver.validations == 1)
            check(receiver.reportCycles == 2 && receiver.binds == 1 && receiver.serviceStarts == 1)
            check(receiver.rejections.single() == ("blocked-patch.apk" to -1))
            // Direct interface/base receiver route bypasses sn0.n but reaches the same check.
            val bypass: f56.c = f56.b()
            check(bypass.a("direct-patch.apk") == -1)
            check((bypass as f56.b).rejections.single() == ("direct-patch.apk" to -1) && bypass.serviceStarts == 0)
            setEnabled(context, false)
            check(asInterface.a("reenabled-native-patch.apk") == 0)
            check(receiver.validations == 2 && receiver.reportCycles == 3 && receiver.serviceStarts == 2)
            check(HookRegistry.active(sn0.v::class.java.getDeclaredMethod("a", String::class.java)) == 0)
            check(HookRegistry.active(sn0.v::class.java.getDeclaredMethod("b", String::class.java, String::class.java)) == 0)
            check(HookRegistry.active(f56.b::class.java.getDeclaredMethod("a", String::class.java)) == 0)
            println("PASS receiver lifecycle: interface -> subclass a -> base a -> override b -> super b; -1 skips validation/bind/start but preserves MD5, old-service stop, report and rejection callback; zero/native restores service")
        }
        "version-gate" -> {
            check(isTarget(context))
            for ((name, code) in listOf("8.0.80" to 3221L, "8.0.78" to 3220L, "8.0.800" to 3220L, null to 3220L)) {
                val wrong = Context().apply { packageManager.info.versionName = name; packageManager.info.longVersionCode = code }
                setEnabled(wrong, true)
                check(!isTarget(wrong) && !early(wrong, loader) && !target(wrong, loader))
            }
            val missing = Context().apply { packageManager.missing = true }
            setEnabled(missing, true)
            check(!isTarget(missing) && !target(missing, loader))
            android.os.Build.VERSION.SDK_INT = 27
            val oldApi = Context().apply { packageManager.info.versionCode = 3220; packageManager.info.longVersionCode = 9999L }
            check(isTarget(oldApi))
            oldApi.packageManager.info.versionCode = 3221
            check(!isTarget(oldApi))
            check(HookRegistry.active() == 0)
            println("PASS exact versionName/versionCode, missing PM and pre-28 versionCode branch; mismatches install no target hooks")
        }
        "clone-package" -> {
            val clone = Context("com.tencent.mm.clone")
            setEnabled(clone, true)
            check(isTarget(clone) && target(clone, loader))
            verifyTargetOnly(loader)
            check(clone.packageManager.queries.isNotEmpty() && clone.packageManager.queries.all { it == clone.packageName })
            val external = Context("org.example.wechat")
            setEnabled(external, true)
            check(!isTarget(external) && !early(external, HostLoader()) && !target(external, HostLoader()))
            val badClone = Context("com.tencent.mm.second").apply { packageManager.info.longVersionCode = 3221 }
            setEnabled(badClone, true)
            check(!isTarget(badClone) && !target(badClone, HostLoader()))
            check(badClone.packageManager.queries.all { it == badClone.packageName })
            check(HookRegistry.active() == 2)
            println("PASS same-host clone package uses its own precise PM identity; external package/wrong clone build rejected, never queries official main package")
        }
        "classloaders" -> {
            setEnabled(context, true)
            val first = HostLoader()
            val second = HostLoader()
            check(target(context, first) && target(context, second))
            verifyTargetOnly(first); verifyTargetOnly(second)
            check(loaderMethod(first) != loaderMethod(second) && submitMethod(first) != submitMethod(second))
            check(target(context, first) && HookRegistry.active() == 4)
            check(originals(submitMethod(first), "a", "md5", result = 0) == (-1 to 0))
            check(originals(submitMethod(second), "b", "md5", result = 0) == (-1 to 0))
            println("PASS rebuilt ClassLoaders each receive exactly their two real Methods; repeated original loader install remains idempotent")
        }
        "negative-controls" -> {
            setEnabled(context, true)
            check(target(context, loader))
            val owners = listOf("com.tencent.mm.plugin.hp.fixture.OtherUpdates", "com.tencent.mm.plugin.hp.fixture.Consumer",
                "com.tencent.mm.plugin.hp.fixture.Upgrade", "com.tencent.mm.plugin.hp.fixture.Manual",
                "com.tencent.mm.hotpatch.LegacyTinkerCore\$PatchService", "hw4.x", "xf3.d0", "xf3.p", "sn0.n")
            var count = 0
            for (name in owners) for (method in loader.loadClass(name).declaredMethods) {
                if (method.isSynthetic) continue
                check(HookRegistry.active(method) == 0) { "Unrelated updater/network/helper/result callback intercepted: $method" }
                check(originals(method, *arrayOfNulls<Any?>(method.parameterCount), result = "native") == ("native" to 1))
                count++
            }
            for (method in TinkerLoader::class.java.declaredMethods.filter { it.name == "tryLoadPatchFilesInternal" && it != loaderMethod(loader) }) {
                check(HookRegistry.active(method) == 0)
                count++
            }
            for (method in f56.b::class.java.declaredMethods.filter { it.name == "b" && it != submitMethod(loader) }) {
                check(HookRegistry.active(method) == 0)
                count++
            }
            val flags = TinkerApplication::class.java.getDeclaredMethod("getTinkerFlags")
            check(HookRegistry.active(flags) == 0 && originals(flags, result = 7) == (7 to 1))
            println("PASS $count negative controls: ordinary File/updater/rollback, onGYNetEnd/onSceneEnd, MD5 helper, legacy result and wrong overloads stay native; global flags unchanged")
        }
        "feature-live", "feature-retry", "feature-lifecycle" -> {
            val host = FeatureContext(context, loader, null)
            val feature = DisableHotUpdateFeature()
            feature.onInit(host)
            feature.install(host)
            check(preferences(context).listeners.size == 1) { "Feature started off without preference subscription" }
            check(HookRegistry.active() == 0 && host.dexKitManager().reads == 0)
            check(DexInstallScheduler.tickets.none { !it.closed && it.installer != null })
            if (case == "feature-retry") HookRegistry.failures[submitMethod(loader)] = 1
            setEnabled(context, true)
            check(DexInstallScheduler.tickets.any { !it.closed && it.stage == DexInstallScheduler.Stage.EARLY }) {
                "No early non-Dex installation ticket for off->on"
            }
            DexInstallScheduler.pump()
            if (case == "feature-retry") {
                check(HookRegistry.active(loaderMethod(loader)) == 1 && HookRegistry.active(submitMethod(loader)) == 0)
                check(DexInstallScheduler.tickets.any { !it.closed && !it.installed })
                DexInstallScheduler.pump()
            }
            verifyTargetOnly(loader)
            val oldHandles = HookRegistry.handles.filter { it.active }.toList()
            val oldTicket = DexInstallScheduler.tickets.last { !it.closed }
            setEnabled(context, false)
            check(oldTicket.closed)
            check(originals(submitMethod(loader), "x", "md5", result = 0) == (0 to 1))
            setEnabled(context, true)
            DexInstallScheduler.pump()
            verifyTargetOnly(loader)
            check(host.dexKitManager().reads == 0 && WeChatVersionApi.runtimeReads == 0)
            feature.onDestroy(host)
            check(preferences(context).listeners.isEmpty())
            check(DexInstallScheduler.tickets.all { it.closed })
            check(HookRegistry.active() == 0)
            for (handle in oldHandles) {
                val param = de.robv.android.xposed.XC_MethodHook.MethodHookParam(null, handle.method,
                    if (handle.method.name == "b") arrayOf("x", "md5") else normalEarlyArgs())
                handle.callback.beforeHookedMethod(param)
                check(!param.hasResult) { "Destroyed runtime's captured callback still intercepts" }
            }
            if (case == "feature-lifecycle") {
                val next = DisableHotUpdateFeature()
                next.onInit(host); next.install(host)
                DexInstallScheduler.pump()
                verifyTargetOnly(loader)
                next.onDestroy(host)
                check(HookRegistry.active() == 0 && preferences(context).listeners.isEmpty())
            }
            println("PASS $case: startup-off subscription, early bounded ticket, off cancels, on resumes, no bridge/cache; destroy releases hooks/listener/ticket and rejects stale callbacks")
        }
        "feature-unhook-failure" -> {
            setEnabled(context, true)
            val host = FeatureContext(context, loader, null)
            val feature = DisableHotUpdateFeature()
            feature.onInit(host); feature.install(host); DexInstallScheduler.pump()
            verifyTargetOnly(loader)
            val failed = submitMethod(loader)
            val stale = HookRegistry.handles.single { it.active && it.method == failed }
            HookRegistry.unhookFailures[failed] = 1
            feature.onDestroy(host)
            check(stale.active && HookRegistry.active() == 1)
            check(originals(failed, "x", "md5", result = 0) == (0 to 1)) { "Unhook exception left an active blocking callback" }
            check(t.mma.utils.HLog.messages.any { "stage=destroy" in it })
            check(t.mma.utils.HLog.errors.any { it?.message?.contains("Injected unhook failure") == true })
            val next = DisableHotUpdateFeature()
            next.onInit(host); next.install(host); DexInstallScheduler.pump()
            check(HookRegistry.active(failed) == 2 && HookRegistry.active(loaderMethod(loader)) == 1)
            check(originals(failed, "x", "md5", result = 0) == (-1 to 0))
            next.onDestroy(host)
            check(HookRegistry.active() == 1 && originals(failed, "x", "md5", result = 0) == (0 to 1))
            println("PASS unhook exception: original cause logged, stale physical hook becomes inert by epoch, new runtime installs effective callback then releases it")
        }
        "feature-pending-cancel" -> {
            val host = FeatureContext(context, loader, null)
            val feature = DisableHotUpdateFeature()
            feature.onInit(host); feature.install(host)
            setEnabled(context, true)
            val oldTicket = DexInstallScheduler.tickets.single()
            val captured = requireNotNull(oldTicket.installer)
            setEnabled(context, false)
            DexInstallScheduler.pump()
            check(oldTicket.closed && oldTicket.attempts == 0 && HookRegistry.active() == 0)
            check(!captured() && HookRegistry.active() == 0) { "Cancelled installation closure still installs" }
            setEnabled(context, true)
            check(!captured() && HookRegistry.active() == 0) { "Old interval closure installs in new interval" }
            DexInstallScheduler.pump()
            verifyTargetOnly(loader)
            val live = requireNotNull(DexInstallScheduler.tickets.last().installer)
            feature.onDestroy(host)
            check(!live() && !captured() && HookRegistry.active() == 0)
            println("PASS pending cancellation: off-before-run revokes ticket and captured closure, next interval rejects old work, destroy rejects late work")
        }
        "feature-exhaustion" -> {
            val host = FeatureContext(context, loader, null)
            val feature = DisableHotUpdateFeature()
            feature.onInit(host); feature.install(host)
            HookRegistry.failures[submitMethod(loader)] = 100
            setEnabled(context, true)
            repeat(20) { DexInstallScheduler.pump() }
            check(DexInstallScheduler.tickets.single().attempts == 7)
            check(HookRegistry.attempts[submitMethod(loader)] == 7 && HookRegistry.attempts[loaderMethod(loader)] == 1)
            setEnabled(context, false)
            check(DexInstallScheduler.tickets.single().closed)
            HookRegistry.failures[submitMethod(loader)] = 0
            setEnabled(context, true)
            DexInstallScheduler.pump()
            verifyTargetOnly(loader)
            check(DexInstallScheduler.tickets.size == 2 && DexInstallScheduler.tickets.last().attempts == 1)
            feature.onDestroy(host)
            check(HookRegistry.active() == 0)
            println("PASS bounded retry exhaustion: scheduler double stops at seven attempts; toggle creates a fresh finite ticket and only repairs missing hook")
        }
        "callback-errors" -> {
            setEnabled(context, true)
            check(target(context, loader))
            ShareIntentUtil.failures = 2
            repeat(2) {
                val values = normalEarlyArgs()
                check(originals(loaderMethod(loader), *values) == (null to 1))
                check((values[1] as Intent).getIntExtra("intent_return_code", 99) == 99)
            }
            check(t.mma.utils.HLog.messages.count { "stage=early_callback" in it } == 1)
            check(t.mma.utils.HLog.errors.any { error -> generateSequence(error) { it.cause }.any { it.message?.contains("Injected native") == true } })
            repeat(2) { check(originals(loaderMethod(loader), TinkerApplication(), null, arrayOf(Guard())) == (null to 1)) }
            check(t.mma.utils.HLog.messages.count { "stage=early_intent" in it } == 1)
            check(originals(loaderMethod(loader), *normalEarlyArgs()) == (null to 0))
            println("PASS callback faults: setter exception/null Intent preserve original, stage+descriptor+cause log once, next valid call recovers")
        }
        "legacy-cache" -> {
            context.packageManager.info.versionName = "8.0.78"
            context.packageManager.info.longVersionCode = 3180
            context.packageManager.info.versionCode = 3180
            setEnabled(context, true)
            DisableHotUpdateFeature.install(context, loader, bridge)
            check(bridge.queries == 3)
            val second = HostLoader()
            val cache = t.mma.dexkit.DexMethodCache.prefs(context, "Hchat_hot_update_method_cache")
            val key = t.mma.dexkit.DexMethodCache.runtimeKey(context, second)
            // Real cache cross-process resolution must restore the new loader's Method.
            val cross = t.mma.dexkit.DexMethodCache.loadCrossProcess(cache, key, second, "manual_updater")
            check(cross?.declaringClass?.classLoader === second)
            val consumer = t.mma.dexkit.DexMethodCache.loadListCrossProcess(cache, key, second, "sync_response_consumer")
            check(consumer.size == 1 && consumer.single().declaringClass.classLoader === second)
            context.fixturePatchTag = "patch-changed"
            val changed = t.mma.dexkit.DexMethodCache.runtimeKey(context, second)
            check(t.mma.dexkit.DexMethodCache.loadCrossProcess(cache, changed, second, "manual_updater") == null)
            check(t.mma.dexkit.DexMethodCache.load(cache, changed, second, "manual_updater") == null)
            check(cache.getString("cache.key", "") == changed && cache.getString("manual_updater", null) == null)
            println("PASS real legacy DexMethodCache: runtime metadata invalidation, cross-process Method re-resolution and old pipeline unchanged")
        }
        "strict-abi" -> {
            setEnabled(context, true)
            val root = File(args[1])
            val variants = root.listFiles()!!.filter { it.isDirectory }.sortedBy { it.name }
            check(variants.size == 11)
            for (variant in variants) {
                val child = HostLoader(variant.resolve("classes"))
                val before = HookRegistry.active()
                check(!target(context, child)) { "Malformed ${variant.name} ABI reported complete" }
                val installed = HookRegistry.handles.filter { it.active && it.method.declaringClass.classLoader === child }
                check(installed.size == 1) { "Malformed ${variant.name} installed ${installed.map { it.method }}; only the independent valid hook should remain" }
                check(installed.single().method.name == if (variant.name.startsWith("submit")) "tryLoadPatchFilesInternal" else "b")
                check(HookRegistry.active() == before + 1)
                println("PASS malformed host ${variant.name}: rejected exact ABI, independent hook retained")
            }
            for (missing in listOf("f56.b", "com.tencent.tinker.loader.TinkerLoader", "com.tencent.tinker.loader.shareutil.ShareIntentUtil")) {
                val child = HostLoader(missing = setOf(missing))
                check(!target(context, child)) { "Missing $missing reported complete" }
                check(HookRegistry.handles.count { it.active && it.method.declaringClass.classLoader === child } == 1)
            }
            check(bridge.queries == 0)
            println("PASS 11 malformed same-name Java ABIs + 3 missing classes: strict signature/access/static/return validation, no scan fallback, aggregate failure")
        }
        else -> error("Unknown target case $case")
    }
}
