package t.mma.hooks.items.backgroundbeauty

import java.lang.reflect.Member
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.core.*
import t.mma.hooks.items.globalbackground.ChatBackgroundInit
import t.mma.preferences.HchatStorage
import t.mma.utils.HLog

private class TaskQueue {
    val tasks = mutableListOf<() -> Unit>()
    fun execute(block: () -> Unit) { tasks.add(block) }
    fun post(block: () -> Unit) { tasks.add(block) }
    fun drain() { while (tasks.isNotEmpty()) tasks.removeAt(0)() }
}
private class Targets {
    fun activity() {}; fun tabs() {}; fun fragment() {}; fun surface() {}; fun write() {}; fun verified() {}
}
private class ExtractedBeauty(val context: FeatureContext) {
    companion object { const val TAG = "BeautyTest" }
    val prefs = HchatStorage.preferences(context.hostContext(), BackgroundBeautySettings.PREFS_NAME)
    val loader = TaskQueue(); val main = TaskQueue()
    var destroyed = false
    var configuredBackgroundSlots = emptySet<BackgroundBeautySettings.Slot>()
    var backgroundRenderingEnabled = false; var backgroundHooksInstalled = false
    var hookFailureLogCount = 0
    var chatBackgroundObserver: AutoCloseable? = null
    val preferenceListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> }
    data class LoadedBitmap(val revision: Int, val bitmap: android.graphics.Bitmap)
    var preloadedHome: LoadedBitmap? = null
    val hookedMembers = mutableSetOf<Member>()
    val hookResources = FeatureResourceScope { throw it }
    val attempts = IntArray(6)
    var available = setOf(0)
    var throwing = -1
    var refreshes = 0
    fun bindNativeChatBackground(component: Any) {}
    fun refreshAll() { refreshes++ }
    fun installChatChromeLifecycle() {}
    fun resume() { if (isWechat8080Code3220()) updateBackgroundHooks() }
    private fun boundary(index: Int): Boolean {
        attempts[index]++
        if (index == throwing) error("installer boundary failure")
        if (index !in available) return false
        return hookOnce(Targets::class.java.declaredMethods.single { it.name == listOf("activity", "tabs", "fragment", "surface", "write", "verified")[index] })
    }
    private fun installActivityHooks() = boundary(0)
    private fun installTabHooks() = boundary(1)
    private fun installFragmentHooks() = boundary(2)
    private fun installSurfaceHooks() = boundary(3)
    private fun installBackgroundWriteHook() = boundary(4)
    private fun installWechatVerifiedPaths() = boundary(5)
    /* PRODUCTION_METHODS */
}

private fun scene(name: String = "8.0.80", code: Long = 3220L): ExtractedBeauty {
    HchatStorage.stores.clear(); HookRegistry.get().members.clear()
    WeChatApis.name = name; WeChatApis.code = code
    BackgroundBeautyStore.image = true; BackgroundBeautyStore.afterLoad = null
    return ExtractedBeauty(FeatureContext(android.app.Application())).also {
        it.prefs.edit().putBoolean(BackgroundBeautySettings.KEY_ENABLE, true).apply()
    }
}

fun main() {
    val partial = scene()
    partial.install()
    check(partial.attempts.all { it == 1 }) { "first true installer short-circuited later installers" }
    check(HookRegistry.get().members.size == 1)
    partial.available = (0..5).toSet()
    partial.resume(); partial.resume()
    check(HookRegistry.get().members.size == 6) { "partial 3220 resume did not supplement all members" }
    check(partial.hookedMembers.size == 6) { "hookOnce failed member deduplication" }
    partial.hookResources.close()
    check(HookRegistry.get().members.isEmpty())
    println("PASS Beauty extracted methods: six installers evaluated despite first success, partial resume supplementation, real hookOnce member dedup and resource release")

    val failure = scene()
    failure.available = (0..5).toSet(); failure.throwing = 1
    failure.install()
    check(failure.attempts.all { it == 1 } && HookRegistry.get().members.size == 5) { "installer exception blocked unrelated hook paths" }
    failure.throwing = -1; failure.resume()
    check(HookRegistry.get().members.size == 6)
    println("PASS Beauty extracted methods: throwing installer isolated and recoverable")

    for ((name, code) in listOf("8.0.78" to 3180L, "8.0.80" to 3180L)) {
        val old = scene(name, code)
        old.install(); old.available = (0..5).toSet(); old.resume()
        old.loader.drain(); old.main.drain()
        check(old.attempts.all { it == 1 } && HookRegistry.get().members.size == 1) { "negative version gained supplement" }
    }
    println("PASS Beauty extracted methods: old and wrong-code versions retain one install round")

    for ((name, code) in listOf("8.0.78" to 3180L, "8.0.80" to 3180L)) {
        val old = scene(name, code)
        old.available = (0..5).toSet(); old.throwing = 1
        check(runCatching { old.install() }.exceptionOrNull()?.message == "installer boundary failure") {
            "legacy installer exception was swallowed"
        }
        check(old.backgroundHooksInstalled && old.attempts.toList() == listOf(1, 1, 0, 0, 0, 0)) {
            "legacy flag or installer exception order changed"
        }
        old.throwing = -1
        old.install()
        check(old.attempts.toList() == listOf(1, 1, 0, 0, 0, 0)) { "legacy failure incorrectly reopened one-shot gate" }
    }
    println("PASS Beauty extracted methods: legacy throw propagates, consumes gate first and stops later installers")

    val preload = scene()
    BackgroundBeautyStore.image = false
    preload.available = (0..5).toSet()
    preload.install()
    check(preload.attempts.all { it == 0 })
    BackgroundBeautyStore.afterLoad = { BackgroundBeautyStore.image = true }
    preload.loader.drain(); preload.main.drain()
    check(preload.preloadedHome != null && HookRegistry.get().members.size == 6) { "preload receipt did not reopen asset visibility gate" }
    val closed = scene()
    BackgroundBeautyStore.image = false
    closed.install(); closed.destroyed = true
    BackgroundBeautyStore.afterLoad = { BackgroundBeautyStore.image = true }
    closed.loader.drain(); closed.main.drain()
    check(closed.preloadedHome == null && closed.attempts.all { it == 0 }) { "late preload resurrected destroyed instance" }
    println("PASS Beauty extracted methods: preload asset-visibility receipt and destroyed-owner late result")
}
