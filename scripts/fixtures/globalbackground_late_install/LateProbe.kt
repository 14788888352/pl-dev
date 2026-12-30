package t.mma.hooks.items.globalbackground

import android.app.Application
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.widget.ImageView
import com.tencent.mm.ui.LauncherUI
import java.io.File
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.ui.WeChatCurrentActivityApi
import t.mma.hooks.core.*
import t.mma.preferences.HchatStorage

private class Scene {
    val app = Application()
    val launcher = LauncherUI().apply { window.decorView.isAttachedToWindow = true }
    val feature = GlobalBackgroundFeature()
    var api: WeChatCurrentActivityApi? = null
    init {
        LauncherUI.reset(); WeChatApis.name = "8.0.80"; WeChatApis.code = 3220L
        check(Queue.workers.isEmpty() && Queue.ui.isEmpty() && Queue.delayed.isEmpty())
        HchatStorage.stores.clear(); BitmapFactory.results.clear()
        GlobalBackgroundSettings.preferences(app).edit()
            .putBoolean(GlobalBackgroundSettings.KEY_ENABLE, true)
            .putString(GlobalBackgroundSettings.KEY_IMAGE, GlobalBackgroundSettings.FILE_NAME)
            .putInt(GlobalBackgroundSettings.KEY_REVISION, 1).apply()
        File(GlobalBackgroundSettings.DIRECTORY).mkdirs()
        File(GlobalBackgroundSettings.DIRECTORY, GlobalBackgroundSettings.FILE_NAME).writeBytes(byteArrayOf(1,2,3))
    }
    fun installApi() {
        val tracker = WeChatCurrentActivityApi { println("API $it") }
        tracker.install()
        check(tracker.isAvailable && HookRegistry.get().handles.size == 3) { "real Java API hook installation failed" }
        api = tracker; WeChatApis.tracker = tracker
    }
    fun installFeature() { feature.onFeatureInit(FeatureContext(app)); feature.onFeatureInstall(FeatureContext(app)) }
    fun resume() { launcher.onResume(); app.callbacks.toList().forEach { it.onActivityResumed(launcher) } }
    fun pause() { launcher.onPause(); app.callbacks.toList().forEach { it.onActivityPaused(launcher) } }
    fun drain() {
        repeat(100) {
            Queue.drain()
            if (Queue.workers.isNotEmpty()) Queue.decode()
            if (Queue.delayed.isNotEmpty()) { val tasks=Queue.delayed.toList(); Queue.delayed.clear(); tasks.forEach { it.run() } }
            if (Queue.ui.isEmpty() && Queue.workers.isEmpty() && Queue.delayed.isEmpty()) return
        }
        error("unbounded queue")
    }
    fun painted() = launcher.window.decorView.children.filterIsInstance<ImageView>().any { it.drawable is BitmapDrawable }
    fun close() {
        feature.close(); api?.close(); WeChatApis.tracker = null; drain()
        check(app.callbacks.isEmpty() && app.components.isEmpty() && HookRegistry.get().handles.isEmpty())
        check(!painted())
    }
}

fun main(args: Array<String>) {
    // Control: Current API receives a real method event before Feature installation.
    Scene().let { s ->
        s.installApi(); s.resume()
        check(s.api!!.currentActivity() === s.launcher)
        s.installFeature(); s.drain()
        check(s.painted() && BitmapFactory.results.size == 1) { "API-first control did not load and paint" }
        check(LauncherUI.calls == 0) { "Current-first path must not query native" }
        println("PASS API-first: real Java callback remembered Launcher; real Feature loaded and painted")
        s.close()
    }
    // Control: Application registration precedes first resume, no Current replay needed.
    Scene().let { s ->
        s.installApi(); s.installFeature()
        val retiredProbe = if (args.contains("mutant")) null else Queue.delayed.single()
        s.resume()
        check(Queue.delayed.isEmpty()) { "real resume must cancel installation probe" }
        val nativeCalls = LauncherUI.calls
        retiredProbe?.run()
        check(LauncherUI.calls == nativeCalls) { "retired probe ran after real resume" }
        s.drain()
        check(s.painted() && BitmapFactory.results.size == 1) { "runtime-first control did not load and paint" }
        println("PASS Runtime-first: real Application callback loaded and painted")
        s.close()
    }
    val s = Scene()
    s.resume() // No tracker/hook/Runtime exists yet. This is not a fake null getter.
    check(LauncherUI.getInstance() === s.launcher)
    s.installApi()
    check(s.api!!.currentActivity() == null) { "late API unexpectedly replayed past resume" }
    s.installFeature(); s.drain() // Deliberately no synthetic/second resume here.
    val firstPaint = s.painted()
    val firstLoads = BitmapFactory.results.size
    println("LATE baseline current=${s.api!!.currentActivity()} native=${LauncherUI.getInstance() === s.launcher} loads=$firstLoads painted=$firstPaint")
    // Recovery control proves the same valid file/feature can work on a real later lifecycle.
    s.pause(); check(s.api!!.currentActivity() == null)
    s.resume(); s.drain()
    check(s.api!!.currentActivity() === s.launcher && s.painted()) { "pause-resume recovery control failed" }
    check(BitmapFactory.results.size == 1) { "recovery should perform exactly one successful decode" }
    println("PASS actual pause-resume recovery: same Feature/Store/owner paints")
    s.close()
    if (!firstPaint || firstLoads != 1) {
        System.err.println("EXPECTED LATE-INSTALL ASSERTION: valid native Launcher must load and paint without another resume")
        kotlin.system.exitProcess(42)
    }
    println("PASS late-install native bootstrap without extra lifecycle")
    if (args.contains("mutant")) error("mutant survived late-install assertion")

    Scene().let { late ->
        late.installApi(); late.installFeature()
        check(LauncherUI.calls == 1 && Queue.delayed.size == 1)
        late.launcher.onResume() // Real Java tracker callback; Application resume is deliberately not replayed.
        late.drain()
        check(late.painted() && BitmapFactory.results.size == 1)
        late.close()
        println("PASS native/Current late visibility without Application replay")
    }
    Scene().let { late ->
        late.installApi(); late.installFeature()
        LauncherUI.candidate = late.launcher
        late.drain()
        check(late.painted() && BitmapFactory.results.size == 1 && LauncherUI.calls == 2)
        late.close()
        println("PASS native accessor becomes available on second attempt")
    }
    for (kind in listOf("null", "wrongclass", "finishing", "destroyed", "unfocused", "unattached")) {
        Scene().let { rejected ->
            when (kind) {
                "wrongclass" -> LauncherUI.candidate = android.app.Activity()
                "finishing" -> { rejected.launcher.isFinishing = true; LauncherUI.candidate = rejected.launcher }
                "destroyed" -> { rejected.launcher.isDestroyed = true; LauncherUI.candidate = rejected.launcher }
                "unfocused" -> { rejected.launcher.window.decorView.focused = false; LauncherUI.candidate = rejected.launcher }
                "unattached" -> { rejected.launcher.window.decorView.isAttachedToWindow = false; LauncherUI.candidate = rejected.launcher }
            }
            rejected.installApi(); rejected.installFeature(); rejected.drain()
            check(LauncherUI.calls == 40 && Queue.delayed.isEmpty() && BitmapFactory.results.isEmpty() && !rejected.painted()) { "invalid native host $kind escaped 40-attempt bound" }
            rejected.close()
        }
        println("PASS rejected $kind: exactly40 native attempts, zero decode")
    }
    Scene().let { closed ->
        closed.installApi(); closed.installFeature()
        val saved = Queue.delayed.single()
        closed.close()
        val calls = LauncherUI.calls
        LauncherUI.candidate = closed.launcher
        saved.run(); closed.drain()
        check(LauncherUI.calls == calls && !closed.painted() && BitmapFactory.results.isEmpty())
        println("PASS close cancels queue and force-delivered late callback stays inert")
    }
    for ((name, code) in listOf("8.0.78" to 3180L, "8.0.80" to 3180L)) {
        Scene().let { legacy ->
            WeChatApis.name = name; WeChatApis.code = code
            legacy.resume(); legacy.installApi(); legacy.installFeature(); legacy.drain()
            check(LauncherUI.calls == 0 && BitmapFactory.results.isEmpty() && Queue.delayed.isEmpty())
            legacy.pause(); legacy.resume(); legacy.drain()
            check(legacy.painted() && BitmapFactory.results.size == 1 && LauncherUI.calls == 0)
            legacy.close()
        }
        println("PASS legacy $name/$code: zero native calls, original resume recovery")
    }
}
