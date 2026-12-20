package t.mma.hooks.items.groupautomute

import android.content.Context
import de.robv.android.xposed.XC_MethodHook.MethodHookParam
import de.robv.android.xposed.XposedBridge
import t.mma.hooks.api.contact.WeChatAccountApi
import t.mma.hooks.api.core.*
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.preferences.HchatStorage
import java.util.ArrayDeque
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit

private var assertions = 0
private fun verify(condition: Boolean, description: String) {
    assertions++
    check(condition) { description }
}

private class QueueExecutor : AbstractExecutorService() {
    private val tasks = ArrayDeque<Runnable>()
    private var closed = false
    override fun execute(command: Runnable) { check(!closed); tasks.add(command) }
    fun drain() { while (tasks.isNotEmpty()) tasks.removeFirst().run() }
    fun size() = tasks.size
    override fun shutdown() { closed = true }
    override fun shutdownNow(): MutableList<Runnable> {
        closed = true
        return tasks.toMutableList().also { tasks.clear() }
    }
    override fun isShutdown() = closed
    override fun isTerminated() = closed && tasks.isEmpty()
    override fun awaitTermination(timeout: Long, unit: TimeUnit) = isTerminated
}

private const val A = "account-A"
private const val B = "account-B"
private const val ROOM = "1@chatroom"
private const val IM = "2@im.chatroom"

private class Fixture : AutoCloseable {
    val context = Context()
    val feature = FeatureContext(context)
    val prefs = GroupAutoMuteSettings.preferences(context)
    val queue = QueueExecutor()
    val logs = arrayListOf<String>()
    val account = WeChatAccountApi().also { WeChatApis.accountApi = it }
    val db = Database().also { WeChatApis.db = it }
    val api = ConversationsApi().also { WeChatApis.conversationsApi = it }
    val runtime = GroupAutoMuteRuntime(feature, { text, _ -> logs.add(text) }, queue)
    val callback get() = checkNotNull(XposedBridge.callback)
    fun enable(enabled: Boolean) { prefs.edit().putBoolean(GroupAutoMuteSettings.KEY_ENABLE, enabled).apply() }
    fun install() {
        enable(true)
        verify(runtime.install(), "unique method must install")
        verify(db.reads.isEmpty() && account.reads == 0 && queue.size() == 0, "no scan or work at install")
    }
    fun before(room: String, row: Row? = null): MethodHookParam {
        db.rows[room] = row
        val param = MethodHookParam().apply { args = arrayOf(room) }
        callback.callBeforeHookedMethod(param)
        return param
    }
    fun after(param: MethodHookParam, row: Row? = Row(A)) {
        db.rows[param.args[0] as String] = row
        callback.callAfterHookedMethod(param)
    }
    fun sync(room: String = ROOM, old: Row? = null, new: Row? = Row(A)) = after(before(room, old), new)
    override fun close() {
        runtime.destroy()
        verify(db.openCursors == 0 && queue.isTerminated && HookRegistry.get().size() == 0, "release resources")
    }
}

private fun resolution() {
    Fixture().use { f ->
        f.enable(true)
        for (names in listOf(emptyList(), listOf("invalid"), listOf("old", "current"))) {
            f.feature.manager.names = names
            verify(!f.runtime.install() && XposedBridge.callback == null, "no fallback on missing/ambiguous $names")
        }
        f.feature.manager.names = listOf("invalid", "old")
        verify(f.runtime.install() && XposedBridge.method?.name == "old", "10 arguments")
        verify(f.runtime.install() && HookRegistry.get().size() == 1, "idempotent install")
    }
    Fixture().use { f ->
        val cache = HchatStorage.runtimePreferences(f.context, "Hchat_group_auto_mute_dex")
        cache.edit().putString("runtime:sync_members", "invalid").apply()
        f.install()
        verify(XposedBridge.method?.name == "current" && f.feature.manager.searches == 1, "invalid cache and 11 arguments")
    }
}

private fun membership() {
    Fixture().use { f ->
        f.install()
        for (id in listOf("person", "", "x@chatroom.extra")) f.sync(id)
        verify(f.db.reads.isEmpty() && f.account.reads == 0, "ignore non-groups before database read")
        f.sync(old = Row("  $A;old"), new = Row("$A;old;new", 2))
        f.sync(old = Row("$A;old"), new = Row("old"))
        f.sync(old = Row("old"), new = Row("old;${A}suffix"))
        f.sync(new = null)
        f.sync(new = Row(null))
        val failed = f.before(ROOM)
        failed.throwable = IllegalStateException("host sync failed")
        f.after(failed)
        f.after(failed)
        verify(f.queue.size() == 0, "other joins, leave, missing post, exception and orphan callback ignored")
        val normal = f.before(ROOM)
        val openIm = f.before(IM, Row("old"))
        f.after(openIm, Row(" ; $A ; old ;; $A;"))
        f.after(normal)
        verify(f.queue.size() == 2 && f.api.calls.isEmpty(), "independent nested sync frames and async submission")
        f.queue.drain()
        verify(f.api.calls == listOf(IM, ROOM), "missing row and absent-to-present transition only")
        verify(f.db.reads.all { it == ROOM || it == IM }, "only requested rooms queried")
        verify(f.prefs.all.keys == setOf("enable") && f.logs.isEmpty(), "no persisted room state")
    }
}

private fun failures() {
    Fixture().use { f ->
        f.install()
        f.db.unavailable = true
        val beforeUnavailable = f.before(ROOM)
        f.db.unavailable = false
        f.after(beforeUnavailable)
        val afterUnavailable = f.before(ROOM)
        f.db.unavailable = true
        f.after(afterUnavailable)
        f.db.unavailable = false
        f.db.failure = true
        val thrown = f.before(ROOM)
        f.db.failure = false
        f.after(thrown)
        verify(f.queue.size() == 0 && f.logs.size == 1, "unknown state is not an empty group")
        f.api.state = { if (it == IM) true else null }
        f.sync(IM)
        f.sync(ROOM)
        f.queue.drain()
        verify(f.api.calls == listOf(ROOM), "skip already muted; newly joined group without rcontact can be muted")
        f.api.submit = { false }
        f.sync(new = Row(A, 2))
        f.queue.drain()
        verify(f.logs.size == 2, "failed native request is visible")
    }
}

private fun deduplication() {
    Fixture().use { f ->
        f.install()
        f.sync()
        f.sync(new = Row("$A;ignored", 1))
        f.sync(new = Row(A, 2))
        f.sync(new = Row(" x ; $A ;; y ; x;", null))
        f.sync(new = Row("$A;y;x", null))
        f.sync(new = Row("$A;y;z", null))
        verify(f.queue.size() == 4, "distinct rejoin versions and order-independent normalized hashes")
        f.queue.drain()
        f.sync()
        verify(f.queue.size() == 0, "same version suppressed after submission too")
        for (version in 3..258) f.sync(new = Row(A, version))
        f.sync()
        verify(f.queue.size() == 257, "dedup history bounded at 256")
    }
    Fixture().use { f ->
        f.install()
        val pending = (1..129).map { f.before("$it@chatroom") }
        pending.forEach { f.after(it) }
        verify(f.queue.size() == 128, "in-flight snapshots bounded at 128")
    }
}

private fun accountIsolation() {
    Fixture().use { f ->
        f.install()
        f.account.live = ""
        f.sync()
        verify(f.db.reads.isEmpty(), "no cached account fallback")
        f.account.live = A
        f.sync()
        val inFlight = f.before(IM)
        f.account.live = B
        f.after(inFlight, Row(B))
        f.sync(new = Row(B))
        f.account.live = A
        f.sync()
        f.queue.drain()
        verify(f.api.calls == listOf(ROOM), "discard snapshots and queued work over A-B-A; clear dedup on change")
        f.api.state = { f.account.live = B; false }
        f.sync(IM)
        f.queue.drain()
        verify(f.api.calls == listOf(ROOM), "re-check live account after native mute lookup")
        f.sync(IM, new = Row(B))
        f.enable(false)
        f.queue.drain()
        verify(f.api.calls == listOf(ROOM), "disable before queued submission")
    }
}

private fun lifecycle() {
    Fixture().use { f ->
        val feature = GroupAutoMuteFeature()
        val old = HchatStorage.runtimePreferences(f.context, "Hchat_group_auto_mute_runtime")
        old.edit().putString("processed_groups", "past").putBoolean("legacy_state_migrated_v1", true).apply()
        f.prefs.edit().putString("account", A).putString("baseline_groups", "old").apply()
        feature.onFeatureInit(f.feature)
        feature.onFeatureInstall(f.feature)
        verify(old.all.isEmpty() && f.prefs.all.isEmpty(), "legacy room lists discarded, not migrated")
        verify(GroupAutoMuteSettings.isRuntimeStateKey("baseline_ready") && !GroupAutoMuteSettings.isRuntimeStateKey("enable"), "backup filter")
        verify(XposedBridge.callback == null && DexInstallScheduler.active == 0, "disabled by default")
        f.enable(true)
        val stale = f.callback
        val param = f.before(ROOM)
        f.enable(false)
        verify(XposedBridge.callback == null && DexInstallScheduler.active == 0, "disable unhooks and closes ticket")
        f.enable(true)
        stale.callAfterHookedMethod(param)
        verify(f.callback !== stale && f.feature.manager.searches == 1 && f.db.reads.size == 1, "reopen via cache; old callback inert")
        verify(DexInstallScheduler.active == 1 && HookRegistry.get().size() == 1, "one scheduler and one callback")
        feature.resources.asReversed().forEach { it() }
        f.enable(false)
        f.enable(true)
        verify(XposedBridge.callback == null && DexInstallScheduler.active == 0 && feature.errors.isEmpty(), "listener released on destroy")
    }
}

fun main() {
    resolution()
    membership()
    failures()
    deduplication()
    accountIsolation()
    lifecycle()
    println("PASS group-auto-mute: $assertions checks (member sync, native submit, dedup, account, resource lifetime)")
}
