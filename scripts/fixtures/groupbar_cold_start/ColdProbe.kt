package t.mma.hooks.items.groupbar

import android.os.Queue
import android.view.ViewGroup
import androidx.compose.ui.platform.ComposeView
import com.tencent.mm.ui.LauncherUI
import java.io.File
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.ui.WeChatCurrentActivityApi
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.hooks.items.conversationgroup.ConversationGroupRuntime
import t.mma.utils.HLog

private lateinit var marker: File
private var expected = ""
private fun verify(value: Boolean, id: String, detail: String) {
    if (value) return
    System.err.println("BEHAVIOR ASSERTION [$id]: $detail")
    marker.writeText(id)
    kotlin.system.exitProcess(42)
}
private class Scene(val modern: Boolean = true, val recycler: Boolean = false) {
    val app = android.content.Context()
    val launcher = LauncherUI()
    val pager = Pager(launcher)
    val source: ViewGroup = if (recycler) ConversationRecycler(launcher) else ConversationList(launcher)
    val owner = MainUI(source)
    val feature = GroupBarFeature()
    var api: WeChatCurrentActivityApi? = null
    init {
        check(HookRegistry.get().handles.isEmpty() && ConversationGrouping.runtime == null)
        Queue.reset(); LauncherUI.reset(); HLog.errors.clear(); HLog.messages.clear()
        ConversationGroupTabsHost.installations = 0; ConversationGroupTabsHost.disposals = 0
        ComposeView.created = 0; ComposeView.disposed = 0
        ConversationGroupRuntime.defer = false; ConversationGroupRuntime.pending.clear()
        if (!modern) { app.packageManager.info.versionName = "8.0.78"; app.packageManager.info.versionCode = 3180 }
        app.prefs.data[GroupBarStore.ENABLE] = true
        launcher.window.decorView.addView(pager); pager.addView(source)
    }
    fun installApi() {
        api = WeChatCurrentActivityApi { println(it) }.also { it.install(); WeChatApis.tracker = it }
        check(api!!.isAvailable)
    }
    fun install() { feature.onFeatureInstall(FeatureContext(app)); check(ConversationGrouping.runtime != null) }
    fun resume() { launcher.onResume(); owner.onResume() }
    fun mounted() = ConversationGroupTabsHost.live == 1 && pager.children.any { it is ComposeView }
    fun close() {
        feature.close(); api?.close(); WeChatApis.tracker = null; Queue.drain()
        check(HookRegistry.get().handles.isEmpty() && app.prefs.listeners.isEmpty())
        check(ConversationGrouping.runtime == null && ConversationGroupTabsHost.live == 0)
        check(source.attachListeners.isEmpty() && ComposeView.created == ComposeView.disposed)
    }
}

fun main(args: Array<String>) {
    marker = File(args[0]); expected = args.getOrElse(1) { "" }
    for (recycler in listOf(false, true)) Scene(recycler = recycler).let { s ->
        s.installApi(); s.resume(); s.install(); Queue.drain()
        check(s.api!!.currentActivity() === s.launcher && s.mounted())
        check(LauncherUI.calls == 0 && ConversationGroupTabsHost.installations == 1)
        repeat(5) { s.resume() }; Queue.drain()
        check(ConversationGroupTabsHost.installations == 1)
        s.close()
        println("PASS API-first ${if (recycler) "RecyclerView" else "ListView"}: one attach; repeat resume deduplicated; complete close")
    }
    Scene().let { s ->
        s.installApi(); s.install(); s.resume(); Queue.drain()
        check(s.mounted() && ConversationGroupTabsHost.installations == 1)
        s.owner.onDestroy(); check(!s.mounted())
        s.close()
        println("PASS runtime-first resume and MainUI-owned destroy cleanup")
    }
    Scene().let { s ->
        s.installApi()
        val other = android.app.Activity()
        other.onResume(); LauncherUI.candidate = s.launcher
        s.install(); Queue.drain()
        check(s.api!!.currentActivity() === other && !s.mounted() && LauncherUI.calls == 0)
        s.close()
        println("PASS public Current priority: another foreground Activity never adopts native Launcher")
    }
    for (recycler in listOf(false, true)) Scene(recycler = recycler).let { s ->
        s.resume() // Deliberately before both tracker and feature exist.
        s.installApi(); check(s.api!!.currentActivity() == null)
        s.install(); Queue.drain() // No replayed or synthetic resume after installation.
        val cold = s.mounted()
        println("LATE current=${s.api!!.currentActivity()} nativeCalls=${LauncherUI.calls} mounted=$cold recycler=$recycler")
        s.launcher.onPause(); s.resume(); Queue.drain()
        check(s.mounted()) { "same feature must recover with real pause/resume" }
        s.close()
        verify(cold, "late-install", "live native Launcher must mount without another resume")
        println("PASS late-install ${if (recycler) "RecyclerView" else "ListView"}: first attach without next lifecycle; actual pause-resume recovery control")
    }
    Scene().let { s ->
        s.resume(); s.install(); Queue.drain()
        check(WeChatApis.currentActivity() == null && s.mounted())
        s.close()
        println("PASS Current API unpublished: native recovery stays feature-local")
    }
    Scene().let { s ->
        s.installApi(); s.install(); Queue.immediate()
        check(!s.mounted())
        LauncherUI.candidate = s.launcher
        val list = s.source as ConversationList; list.adapter = null
        repeat(3) { Queue.one() }
        check(!s.mounted())
        list.adapter = Adapter(); Queue.drain()
        check(s.mounted() && ConversationGroupTabsHost.installations == 1)
        s.close()
        println("PASS delayed native host + delayed adapter attachment")
    }
    for (kind in listOf("null", "wrongclass", "finishing", "destroyed", "unfocused", "unattached")) Scene().let { s ->
        when (kind) {
            "wrongclass" -> LauncherUI.candidate = android.app.Activity()
            "finishing" -> { s.launcher.isFinishing = true; LauncherUI.candidate = s.launcher }
            "destroyed" -> { s.launcher.isDestroyed = true; LauncherUI.candidate = s.launcher }
            "unfocused" -> { s.launcher.window.decorView.focused = false; LauncherUI.candidate = s.launcher }
            "unattached" -> { s.launcher.window.decorView.isAttachedToWindow = false; LauncherUI.candidate = s.launcher }
        }
        s.installApi(); s.install(); Queue.drain()
        verify(!s.mounted(), "reject-$kind", "invalid native host was attached")
        // One initial lookup, then restore completion restarts the existing 28-attempt budget.
        check(LauncherUI.calls == 29 && Queue.tasks.isEmpty() && Queue.now == 5814L) {
            "bounded probe calls=${LauncherUI.calls} time=${Queue.now}"
        }
        check(ComposeView.created == 0 && ConversationGroupTabsHost.installations == 0)
        s.close()
        println("PASS rejected $kind: bounded startup, no session")
    }
    for ((name, code) in listOf("8.0.78" to 3180, "8.0.80" to 3180, "8.0.78" to 3220)) Scene(modern = false).let { s ->
        s.app.packageManager.info.versionName = name; s.app.packageManager.info.versionCode = code
        s.resume(); s.installApi(); s.install(); Queue.drain()
        verify(!s.mounted() && LauncherUI.calls == 0, "version-isolation", "$name/$code entered native recovery")
        s.launcher.onPause(); s.resume(); Queue.drain()
        check(s.mounted() && LauncherUI.calls == 0)
        s.close()
        println("PASS legacy/mismatched gate $name/$code: zero native calls; original resume recovery")
    }
    Scene().let { s ->
        s.installApi(); s.install(); Queue.immediate()
        val pending = Queue.tasks.single().runnable
        s.app.prefs.edit().putBoolean(GroupBarStore.ENABLE, false).apply()
        check(Queue.tasks.isEmpty())
        val before = LauncherUI.calls; pending.run(); check(LauncherUI.calls == before)
        s.app.prefs.edit().putBoolean(GroupBarStore.ENABLE, true).apply(); Queue.immediate()
        val newPending = Queue.tasks.single().runnable
        check(newPending !== pending)
        val fresh = LauncherUI.calls
        LauncherUI.candidate = s.launcher; pending.run()
        verify(LauncherUI.calls == fresh && !s.mounted(), "stale-probe", "retired probe crossed re-enable generation")
        Queue.drain(); check(s.mounted())
        val callbacks = HookRegistry.get().handles.size
        check(callbacks == 10) { "unexpected duplicate hooks: $callbacks" }
        s.close(); val closed = LauncherUI.calls; newPending.run(); Queue.drain()
        check(LauncherUI.calls == closed && !s.mounted())
        println("PASS disable/re-enable generations, stale forced callbacks inert, close cancellation, fixed hook ownership")
    }
    Scene().let { s ->
        val failure = IllegalStateException("native accessor failure")
        LauncherUI.failure = failure
        s.installApi(); s.install(); Queue.drain()
        check(!s.mounted())
        check(HLog.errors.size == 1 && generateSequence(HLog.errors.single()) { it.cause }.any { it === failure })
        s.close()
        println("PASS original native Throwable retained; bounded failure diagnostic")
    }
    Scene().let { s ->
        ConversationGroupRuntime.defer = true
        s.resume(); s.installApi(); s.install(); Queue.immediate()
        check(s.mounted()) { "layout must not wait for unrelated group restore" }
        val old = ConversationGroupRuntime.pending.single()
        s.close(); old(true); Queue.drain()
        check(ConversationGroupTabsHost.live == 0 && Queue.tasks.isEmpty())
        println("PASS cold layout independent of restore; late restore callback inert after close")
    }
    Scene().let { s ->
        s.resume(); s.installApi(); s.install(); Queue.drain()
        check(s.mounted())
        s.source.isAttachedToWindow = false
        s.source.attachListeners.toList().forEach { it.onViewDetachedFromWindow(s.source) }
        Queue.drain()
        check(!s.mounted() && s.source.attachListeners.isEmpty() && ComposeView.created == ComposeView.disposed)
        s.close()
        println("PASS bootstrap-owned source detach releases session/listener/composition")
    }
    check(expected.isEmpty()) { "compiled mutant survived: $expected" }
    println("PASS complete production GroupBar cold-start lifecycle suite")
}
