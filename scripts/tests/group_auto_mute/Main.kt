package t.mma.hooks.items.groupautomute

import android.content.Context
import t.mma.hooks.api.core.*
import t.mma.hooks.api.contact.*
import t.mma.hooks.api.model.WeChatVersionInfo
import t.mma.hooks.api.ui.WeChatLifecycleApi
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.PreferenceRuntimeOwner
import t.mma.preferences.HchatStorage
import java.util.ArrayDeque
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

private var assertions = 0
private fun verify(condition: Boolean, description: String) {
    assertions++
    check(condition) { description }
}

private class QueueExecutor : AbstractExecutorService() {
    private val tasks = ArrayDeque<Runnable>()
    private var closed = false
    override fun execute(command: Runnable) {
        if (closed) throw RejectedExecutionException("closed fixture")
        tasks.add(command)
    }
    fun drain() {
        var count = 0
        while (tasks.isNotEmpty()) {
            check(++count < 200) { "unbounded retry loop" }
            tasks.removeFirst().run()
        }
    }
    fun size(): Int = tasks.size
    override fun shutdown() { closed = true }
    override fun shutdownNow(): MutableList<Runnable> {
        closed = true
        return tasks.toMutableList().also { tasks.clear() }
    }
    override fun isShutdown(): Boolean = closed
    override fun isTerminated(): Boolean = closed && tasks.isEmpty()
    override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = isTerminated
}

private class Fixture(vararg initialRooms: String) : AutoCloseable {
    val context = Context()
    val featureContext = FeatureContext(context)
    val executor = QueueExecutor()
    val logs = arrayListOf<Pair<String, Throwable?>>()
    val account = WeChatAccountApi()
    val changes = WeChatChatroomChangeApi()
    val rooms = ChatroomsApi()
    val conversations = ConversationsApi()
    var groups = initialRooms.toMutableList()
    val runtime: GroupAutoMuteRuntime
    init {
        WeChatApis.accountApi = account
        WeChatApis.roomsApi = rooms
        WeChatApis.changesApi = changes
        WeChatApis.conversationsApi = conversations
        WeChatApis.versionApi = VersionApi()
        WeChatApis.lifecycleApi = WeChatLifecycleApi()
        WeChatApis.ready = true
        rooms.snapshot = { groups.toList() }
        GroupAutoMuteSettings.preferences(context).edit().putBoolean(GroupAutoMuteSettings.KEY_ENABLE, true).apply()
        runtime = GroupAutoMuteRuntime(featureContext, { text, error -> logs.add(text to error) }, executor)
    }
    fun install() { verify(runtime.install(), "runtime should install"); executor.drain() }
    fun emit(room: String, operation: String = "update") { changes.emit(room, operation); executor.drain() }
    fun processed(): Set<String> = GroupAutoMuteSettings.loadIds(
        GroupAutoMuteSettings.statePreferences(context), GroupAutoMuteSettings.KEY_PROCESSED_GROUPS
    )
    override fun close() { runtime.destroy() }
}

private fun versions() {
    verify(!GroupAutoMuteRuntime.isHostSupported(null), "unknown host closed")
    verify(GroupAutoMuteRuntime.isHostSupported(WeChatVersionInfo("8.0.76", 3100)), "legacy version kept")
    verify(!GroupAutoMuteRuntime.isHostSupported(WeChatVersionInfo("9.0.0", 3180)), "unknown name closed")
    for ((name, build) in listOf("8.0.78" to 3180L, "8.0.80" to 3220L)) {
        val supported = WeChatVersionInfo(name, build)
        val mismatch = WeChatVersionInfo(name, build + 1)
        verify(GroupAutoMuteRuntime.isHostSupported(supported), "$name exact profile supported")
        verify(!GroupAutoMuteRuntime.isHostSupported(mismatch), "$name other build closed")
        verify(GroupAutoMuteRuntime.hostStatus(mismatch).contains(build.toString()), "$name mismatch explained")
        Fixture("old@chatroom").use { f ->
            WeChatApis.versionApi!!.value = mismatch
            verify(!f.runtime.install(), "$name unsupported install closed")
            verify(f.rooms.reads == 0 && f.changes.activeCount() == 0, "unsupported never reads or subscribes")
        }
        Fixture("old@chatroom").use { f ->
            WeChatApis.versionApi!!.value = supported
            f.install()
            f.emit("old@chatroom")
            f.groups.add("new@chatroom")
            f.emit("new@chatroom")
            f.emit("new@chatroom")
            verify(f.conversations.calls == listOf("new@chatroom"), "$name only new group, once")
        }
    }
}

private fun baselineAndOnce() {
    Fixture("old@chatroom", "  old2@im.chatroom  ", "person").use { f ->
        f.install()
        verify(f.conversations.calls.isEmpty(), "first baseline does not mute old groups")
        f.emit("old@chatroom")
        f.emit("old2@im.chatroom")
        f.emit("person")
        f.emit("   ")
        f.emit("removed@chatroom", "delete")
        verify(f.conversations.calls.isEmpty(), "old, non-room and delete events ignored")
        f.groups.add("new@chatroom")
        f.emit(" new@chatroom ", "insert")
        f.emit("new@chatroom")
        verify(f.conversations.calls == listOf("new@chatroom"), "new room submitted once despite duplicate event")
        verify(f.processed() == setOf("new@chatroom"), "only successful new room persisted")
        f.groups.add("new@im.chatroom")
        f.emit("new@im.chatroom")
        verify(f.processed() == setOf("new@chatroom", "new@im.chatroom"), "im group processed")
        val reads = f.rooms.reads
        f.install()
        verify(f.rooms.reads == reads, "normal repeated install does not rescan baseline")
        verify(f.changes.activeCount() == 1, "one subscription per runtime")
    }
    Fixture().use { f ->
        f.install()
        f.groups.add("first@chatroom")
        f.emit("first@chatroom")
        verify(f.conversations.calls == listOf("first@chatroom"), "valid empty baseline works")
    }
}

private fun snapshotsAndCatchUp() {
    Fixture("old@chatroom").use { f ->
        f.rooms.snapshot = { null }
        verify(!f.runtime.install(), "null snapshot never means empty baseline")
        verify(f.changes.activeCount() == 0, "no subscription before successful baseline")
        f.rooms.snapshot = { f.groups.toList() }
        f.install()
        verify(f.conversations.calls.isEmpty(), "snapshot recovery still only seeds old groups")
    }
    Fixture("old@chatroom").use { f ->
        f.changes.onSubscribe = { f.groups.add("gap@chatroom") }
        f.install()
        verify(f.conversations.calls == listOf("gap@chatroom"), "post-subscribe catch-up closes registration gap")
    }
    Fixture("old@chatroom").use { f ->
        f.changes.failSubscribe = true
        verify(!f.runtime.install(), "subscription failure visible")
        f.groups.add("gap@chatroom")
        f.changes.failSubscribe = false
        f.install()
        verify(f.conversations.calls == listOf("gap@chatroom"), "subscription retry preserves initial activation baseline")
    }
    Fixture("old@chatroom").use { f ->
        verify(f.runtime.install(), "install schedules catch-up")
        f.groups.add("gap@chatroom")
        f.rooms.snapshot = { null }
        f.executor.drain()
        verify(f.conversations.calls.isEmpty(), "failed catch-up does not mutate")
        f.rooms.snapshot = { f.groups.toList() }
        f.install()
        verify(f.conversations.calls == listOf("gap@chatroom"), "failed catch-up retried on next install")
    }
}

private fun retries() {
    Fixture("old@chatroom").use { f ->
        f.install()
        f.groups.add("new@chatroom")
        var success = false
        f.conversations.submit = { _, _ -> success }
        f.emit("new@chatroom")
        verify(f.processed().isEmpty(), "native false is not processed")
        success = true
        f.install()
        verify(f.conversations.calls == listOf("new@chatroom", "new@chatroom"), "failed event retries without new database event")
        f.emit("new@chatroom")
        verify(f.conversations.calls.size == 2, "success stops retries")
    }
    Fixture().use { f ->
        f.install()
        f.groups.add("throw@chatroom")
        f.conversations.submit = { _, _ -> error("native fixture failure") }
        f.emit("throw@chatroom")
        verify(f.processed().isEmpty(), "exception never marks processed")
        f.conversations.submit = { _, _ -> true }
        f.install()
        verify(f.processed() == setOf("throw@chatroom"), "exception retried by catch-up")
    }
    Fixture("old@chatroom").use { f ->
        f.install()
        WeChatApis.ready = false
        verify(!f.runtime.install(), "API outage detected")
        f.groups.add("outage@chatroom")
        WeChatApis.ready = true
        f.install()
        verify(f.conversations.calls == listOf("outage@chatroom"), "API outage recovery scans missed group")
    }
    Fixture("old@chatroom").use { f ->
        f.install()
        f.changes.invalidateSubscriptions()
        f.groups.add("inactive-gap@chatroom")
        f.install()
        verify(f.changes.activeCount() == 1, "inactive subscription is rebound")
        verify(f.conversations.calls == listOf("inactive-gap@chatroom"), "inactive subscription gap preserves activation baseline")
    }
    Fixture().use { f ->
        f.install()
        f.groups.add("unknown@chatroom")
        f.account.live = ""
        f.emit("unknown@chatroom")
        verify(f.conversations.calls.isEmpty(), "blank live account does not use cached identity")
        f.account.live = "account-A"
        f.install()
        verify(f.conversations.calls == listOf("unknown@chatroom"), "account readiness recovery retries missed event")
    }
}

private fun accountIsolation() {
    Fixture("old-A@chatroom").use { f ->
        f.install()
        f.groups.add("queued-A@chatroom")
        f.changes.emit("queued-A@chatroom")
        f.account.live = "account-B"
        f.groups = mutableListOf("old-B@chatroom")
        f.executor.drain()
        verify(f.conversations.calls.isEmpty(), "queued A event is never applied to B")
        verify(f.changes.activeCount() == 1, "account switch releases old subscription")
        f.emit("old-B@chatroom")
        verify(f.conversations.calls.isEmpty(), "new account has fresh baseline")
        f.groups.add("new-B@chatroom")
        f.emit("new-B@chatroom")
        verify(f.conversations.calls == listOf("new-B@chatroom"), "B new group submitted normally")
        verify(f.processed() == setOf("new-B@chatroom"), "persisted state scoped to current account")
    }
    Fixture("old-A@chatroom").use { f ->
        f.install()
        f.groups.add("stale-A@chatroom")
        f.changes.emit("stale-A@chatroom")
        f.account.live = "account-B"
        f.groups = mutableListOf("old-B@chatroom")
        verify(f.runtime.install(), "B install")
        f.account.live = "account-A"
        f.groups = mutableListOf("old-A@chatroom", "stale-A@chatroom")
        verify(f.runtime.install(), "A re-install")
        f.executor.drain()
        verify(f.conversations.calls.isEmpty(), "ABA account generation drops first-A queued event")
        f.groups.add("fresh-A@chatroom")
        f.emit("fresh-A@chatroom")
        verify(f.conversations.calls == listOf("fresh-A@chatroom"), "current A generation still processes new events")
    }
    Fixture("old-A@chatroom").use { f ->
        var switched = false
        f.rooms.snapshot = {
            if (!switched) {
                switched = true
                f.account.live = "account-B"
            }
            listOf("wrong-account@chatroom")
        }
        verify(!f.runtime.install(), "account switch during snapshot aborts baseline")
        verify(f.conversations.calls.isEmpty() && f.changes.activeCount() == 0, "cross-account snapshot never subscribed or muted")
        f.groups = mutableListOf("old-B@chatroom")
        f.rooms.snapshot = { f.groups.toList() }
        f.install()
        verify(f.conversations.calls.isEmpty(), "B baseline recovered safely")
    }
}

private fun closeAndReopen() {
    Fixture("old@chatroom").use { f ->
        f.install()
        f.groups.add("queued@chatroom")
        f.changes.emit("queued@chatroom")
        f.runtime.destroy()
        f.executor.drain()
        verify(f.conversations.calls.isEmpty(), "destroy discards queued work")
        verify(f.changes.activeCount() == 0 && f.executor.isShutdown, "destroy unsubscribes and shuts executor")
        verify(!f.runtime.install(), "closed runtime cannot reopen")
        f.groups.add("while-disabled@chatroom")
        val nextExecutor = QueueExecutor()
        val next = GroupAutoMuteRuntime(f.featureContext, { _, _ -> }, nextExecutor)
        verify(next.install(), "new enabled interval installs")
        nextExecutor.drain()
        verify(f.conversations.calls.isEmpty(), "re-enable seeds groups joined while disabled")
        f.groups.add("later@chatroom")
        f.changes.emit("later@chatroom")
        nextExecutor.drain()
        verify(f.conversations.calls == listOf("later@chatroom"), "new groups after re-enable processed")
        next.destroy()
    }
    Fixture().use { f ->
        val prefs = GroupAutoMuteSettings.preferences(f.context)
        var active: GroupAutoMuteRuntime? = null
        var queue: QueueExecutor? = null
        var creates = 0
        val errors = arrayListOf<Throwable>()
        val owner = PreferenceRuntimeOwner(prefs, setOf(GroupAutoMuteSettings.KEY_ENABLE),
            { GroupAutoMuteSettings.isEnabled(f.context) }, { scope ->
                creates++
                val executor = QueueExecutor()
                val runtime = GroupAutoMuteRuntime(f.featureContext, { _, _ -> }, executor)
                queue = executor
                active = runtime
                scope.register { runtime.destroy() }
                runtime.install()
            }, { errors.add(it) })
        owner.start()
        queue!!.drain()
        verify(creates == 1 && f.changes.activeCount() == 1, "real owner creates one runtime")
        prefs.edit().putBoolean(GroupAutoMuteSettings.KEY_ENABLE, false).apply()
        verify(queue.isShutdown && f.changes.activeCount() == 0, "preference disable tears down runtime")
        f.groups.add("disabled@chatroom")
        prefs.edit().putBoolean(GroupAutoMuteSettings.KEY_ENABLE, true).apply()
        queue.drain()
        verify(creates == 2 && f.conversations.calls.isEmpty(), "owner re-enables with fresh baseline")
        f.groups.add("enabled@chatroom")
        f.changes.emit("enabled@chatroom")
        queue.drain()
        verify(f.conversations.calls == listOf("enabled@chatroom"), "owner current interval accepts new room")
        owner.close()
        prefs.edit().putBoolean(GroupAutoMuteSettings.KEY_ENABLE, false).apply()
        prefs.edit().putBoolean(GroupAutoMuteSettings.KEY_ENABLE, true).apply()
        verify(creates == 2 && f.changes.activeCount() == 0 && errors.isEmpty(), "closed owner never reopens")
        verify(active != null, "owner retained last test runtime")
    }
}

private fun settingsMigration() {
    val context = Context()
    val config = GroupAutoMuteSettings.preferences(context)
    config.edit().putBoolean(GroupAutoMuteSettings.KEY_ENABLE, true)
        .putString(GroupAutoMuteSettings.KEY_ACCOUNT, "legacy")
        .putString(GroupAutoMuteSettings.KEY_BASELINE_GROUPS, "[\"old@chatroom\"]")
        .putString(GroupAutoMuteSettings.KEY_PROCESSED_GROUPS, "[\"new@chatroom\"]")
        .putBoolean(GroupAutoMuteSettings.KEY_BASELINE_READY, true).apply()
    val state = GroupAutoMuteSettings.statePreferences(context)
    verify(state.getString(GroupAutoMuteSettings.KEY_ACCOUNT, "") == "legacy", "legacy account migrated")
    verify(GroupAutoMuteSettings.loadIds(state, GroupAutoMuteSettings.KEY_BASELINE_GROUPS) == setOf("old@chatroom"), "legacy baseline migrated")
    verify(GroupAutoMuteSettings.loadIds(state, GroupAutoMuteSettings.KEY_PROCESSED_GROUPS) == setOf("new@chatroom"), "legacy processed migrated")
    verify(state.getBoolean(GroupAutoMuteSettings.KEY_BASELINE_READY, false), "legacy readiness migrated")
    verify(config.all.keys == setOf(GroupAutoMuteSettings.KEY_ENABLE), "user config only contains switch")
    verify(GroupAutoMuteSettings.isEnabled(context), "enable retained")
    config.edit().putString(GroupAutoMuteSettings.KEY_ACCOUNT, "from-backup").apply()
    GroupAutoMuteSettings.statePreferences(context)
    verify(state.getString(GroupAutoMuteSettings.KEY_ACCOUNT, "") == "legacy" && !config.contains(GroupAutoMuteSettings.KEY_ACCOUNT), "old archive runtime keys removed without overwriting live state")
    verify(GroupAutoMuteSettings.encodeIds(setOf(" b ", "a", "", "b")) == "[\"a\",\"b\"]", "id encoding trims deduplicates sorts")
    state.edit().putString("invalid", "broken").apply()
    verify(GroupAutoMuteSettings.loadIds(state, "invalid").isEmpty(), "malformed legacy IDs tolerated")
    GroupAutoMuteSettings.clearState(context)
    verify(!state.contains(GroupAutoMuteSettings.KEY_ACCOUNT) && GroupAutoMuteSettings.isEnabled(context), "clear baseline preserves user switch")
    verify(HchatStorage.runtimePreferences(context, GroupAutoMuteSettings.RUNTIME_PREFS_NAME) === state, "runtime state uses runtime store")
}

fun main() {
    versions()
    baselineAndOnce()
    snapshotsAndCatchUp()
    retries()
    accountIsolation()
    closeAndReopen()
    settingsMigration()
    println("PASS group auto mute: $assertions assertions; production runtime/settings/owner lifecycle compiled and executed")
}
