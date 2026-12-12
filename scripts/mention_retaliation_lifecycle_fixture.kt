package t.mma.hooks.items.mentionretaliation

import android.content.Context
import android.content.MemoryPreferences
import t.mma.event.Events
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.core.Observer
import t.mma.hooks.api.model.WeChatMessage
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.FeatureResourceScope
import t.mma.hooks.core.PreferenceRuntimeOwner
import t.mma.preferences.HchatStorage
import t.mma.utils.HLog
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

private var assertions = 0
private var category = ""
private val counts = linkedMapOf<String, Int>()
private fun expect(value: Boolean, label: String) {
    assertions++; counts[category] = (counts[category] ?: 0) + 1
    check(value) { "$category: $label" }
}
private fun self() = WeChatApis.accountApi.live
private fun preferences() = HchatStorage.preferences(Context(), MentionRetaliationSettings.PREFS)
private fun seen() = HchatStorage.runtimePreferences(Context(), "Hchat_mention_retaliation_seen")
private fun reset() {
    HchatStorage.reset(); WeChatApis.reset(); DexInstallScheduler.reset()
    MentionRetaliationAiClient.instances.clear(); HLog.errors.clear()
}
private fun source(id: String = self()) = "<msgsource><atuserlist><![CDATA[$id]]></atuserlist></msgsource>"
private fun message(id: Long = 1001, sender: String = "alice", account: String = self(), raw: String = source(),
    group: String = "room@chatroom", outgoing: Boolean = false, time: Long = System.currentTimeMillis(), body: String = "@本人\u2005新消息") =
    WeChatMessage.fromTransient(group, sender, body, time, outgoing, 1, id, raw, account)
private fun key(id: Long, group: String = "room@chatroom", account: String = self()) = "$account|$group|$id"
private fun worker(runtime: MentionRetaliationRuntime): ThreadPoolExecutor =
    runtime.javaClass.getDeclaredField("worker").also { it.isAccessible = true }.get(runtime) as ThreadPoolExecutor
private fun drain(runtime: MentionRetaliationRuntime) {
    val executor = worker(runtime)
    if (executor.isShutdown) {
        check(executor.awaitTermination(5, TimeUnit.SECONDS)) { "worker did not terminate" }
    } else {
        val latch = CountDownLatch(1)
        executor.execute { latch.countDown() }
        check(latch.await(5, TimeUnit.SECONDS)) { "worker drain timeout" }
    }
}
private class Session {
    val failures = mutableListOf<Throwable>()
    val resources = FeatureResourceScope { failures += it }
    val runtime = MentionRetaliationRuntime(Context(), resources)
    val observer: Observer get() = WeChatApis.messages.observer!!
    val ai get() = MentionRetaliationAiClient.instances.last()
    fun start() { expect(runtime.install(), "runtime installation accepted") }
    fun close() { resources.close(); drain(runtime); expect(failures.isEmpty(), "resource cleanup completed") }
}

private fun featureAndOwner() {
    category = "real Feature and preference owner"
    reset()
    val context = FeatureContext()
    val feature = MentionRetaliationFeature()
    feature.onFeatureInit(context); feature.onFeatureInstall(context)
    expect(feature.featureId() == "mention_retaliation", "feature identity stable")
    expect(MentionRetaliationAiClient.instances.isEmpty() && DexInstallScheduler.tickets.isEmpty(), "default off does not construct runtime or scheduler")
    expect(WeChatApis.messages.observer!!.subscriptions == 0, "default off never subscribes")
    preferences().edit().putBoolean(MentionRetaliationSettings.ENABLE, true).apply()
    expect(DexInstallScheduler.tickets.size == 1, "enabled interval owns one install ticket")
    val first = DexInstallScheduler.tickets.single()
    expect(first.stage == DexInstallScheduler.Stage.WARMUP, "observer feature explicitly waits WARMUP")
    expect(first.run(), "scheduled real runtime installs")
    expect(WeChatApis.messages.observer!!.subscriptions == 1, "one observer subscription")
    feature.emit(Events.DexReady()); first.run(); first.run()
    expect(WeChatApis.messages.observer!!.subscriptions == 1, "warmup/repeated installation never duplicates observer")
    preferences().edit().putString(MentionRetaliationSettings.REPLY_TEXT, "changed").apply()
    expect(DexInstallScheduler.tickets.size == 1, "content edits do not create competing runtime")
    preferences().edit().putBoolean(MentionRetaliationSettings.ENABLE, false).apply()
    expect(first.closed && WeChatApis.messages.observer!!.listeners.isEmpty(), "disable closes ticket and unsubscribes")
    expect(MentionRetaliationAiClient.instances.first().closed, "disable closes AI owner")
    preferences().edit().putBoolean(MentionRetaliationSettings.ENABLE, true).apply()
    expect(DexInstallScheduler.tickets.size == 2 && DexInstallScheduler.tickets.last().run(), "re-enable owns fresh runtime generation")
    expect(WeChatApis.messages.observer!!.subscriptions == 2 && WeChatApis.messages.observer!!.listeners.size == 1, "only new generation remains subscribed")
    feature.destroy()
    expect(WeChatApis.messages.observer!!.listeners.isEmpty() && preferences().listeners.isEmpty(), "destroy releases preference owner and observer")

    reset()
    val secondary = MentionRetaliationFeature()
    secondary.onFeatureInstall(FeatureContext(process = t.mma.hooks.core.LoadPackageParam("com.tencent.mm:push")))
    preferences().edit().putBoolean(MentionRetaliationSettings.ENABLE, true).apply()
    expect(DexInstallScheduler.tickets.isEmpty() && WeChatApis.messages.observer!!.subscriptions == 0, "non-main process never creates automation")
    secondary.destroy()
}

private fun runtimeSourcesAndNativeBody() {
    category = "real Runtime receive and send adapter"
    reset(); preferences().edit().putBoolean(MentionRetaliationSettings.ENABLE, true).putString(MentionRetaliationSettings.REPLY_TEXT, "正文").apply()
    val session = Session(); session.start(); session.runtime.install()
    val sender = WeChatApis.messages.senderApi!!
    expect(session.observer.subscriptions == 1, "direct repeated install is idempotent")
    for (source in listOf("local_send", "pat_pb", "red_packet", "unknown")) {
        session.observer.emit(message(id = 2001), source = source)
    }
    session.observer.emit(message(id = 2002), outgoing = true)
    session.observer.emit(message(id = 2003, outgoing = true))
    session.observer.emit(message(id = 2004, group = "friend"))
    session.observer.emit(message(id = 0))
    session.observer.emit(message(id = 2005, raw = ""))
    session.observer.emit(message(id = 2006, raw = "", body = "<msgsource><atuserlist>self</atuserlist></msgsource>"))
    session.observer.emit(null)
    drain(session.runtime)
    expect(sender.sent.isEmpty(), "only inbound trusted source/native mention candidates enter side-effect engine")
    session.observer.emit(message(id = 2010), source = "message_db")
    drain(session.runtime)
    expect(sender.sent.size == 1 && sender.sent.single().users == listOf("alice") && !sender.sent.single().hidden, "DB candidate sends one visible mention via sendAt")
    session.observer.emit(message(id = 2010), source = "add_msg")
    drain(session.runtime)
    expect(sender.sent.size == 1, "PB/DB notifications deduplicate by persisted identity")
    preferences().edit().putBoolean(MentionRetaliationSettings.HIDDEN_AT, true).apply()
    session.observer.emit(message(id = 2011, sender = "bob"))
    drain(session.runtime)
    val hidden = sender.sent.last()
    expect(hidden.hidden && hidden.users == listOf("bob") && hidden.body == "正文" && '@' !in hidden.body, "hidden mode is real text adapter with exact singleton at-list and no inserted visible prefix")
    expect(WeChatApis.accountApi.fields.all { it == 2 } && WeChatApis.accountApi.fields.isNotEmpty() && WeChatApis.accountApi.cachedReads == 0,
        "all account reads use live FIELD_WXID, never cached selfWxId")
    session.close()
}

private fun cachedAccountAndQueueShutdown() {
    category = "live account binding and bounded shutdown"
    reset(); preferences().edit().putBoolean(MentionRetaliationSettings.ENABLE, true).putBoolean(MentionRetaliationSettings.AI_ENABLE, true).apply()
    WeChatApis.accountApi.live = "live-new"
    val session = Session(); session.start()
    val sender = WeChatApis.messages.senderApi!!
    session.observer.emit(message(id = 3001, account = "stale-cached-account", raw = source("live-new")))
    drain(session.runtime)
    expect(sender.sent.size == 1, "stale shared-observer self id is rebound to actual receiving account")
    expect(WeChatApis.accountApi.cachedReads == 0, "cached account getter never consulted")
    session.close()

    reset(); preferences().edit().putBoolean(MentionRetaliationSettings.ENABLE, true).putBoolean(MentionRetaliationSettings.AI_ENABLE, true).apply()
    val blocked = Session(); blocked.ai.block = true; blocked.start()
    blocked.observer.emit(message(id = 3100))
    expect(blocked.ai.entered.await(5, TimeUnit.SECONDS), "AI running before backlog injection")
    repeat(40) { index -> blocked.observer.emit(message(id = 3200L + index, sender = "peer$index")) }
    expect(worker(blocked.runtime).queue.size == 32, "real executor has exactly 32 pending capacity")
    expect(HLog.errors.any { it.contains("队列已满") }, "excess inbound work reports bounded queue rejection")
    blocked.resources.close(); drain(blocked.runtime)
    expect(blocked.ai.closed && worker(blocked.runtime).isShutdown && worker(blocked.runtime).queue.isEmpty(), "disable closes AI and clears queue without draining automatic replies")
    expect(WeChatApis.messages.senderApi!!.sent.isEmpty() && seen().all.isEmpty(), "late AI and discarded queued generations cause zero sends/claims")
    expect(blocked.observer.listeners.isEmpty(), "closed scope releases observation")

    reset(); preferences().edit().putBoolean(MentionRetaliationSettings.ENABLE, true).putBoolean(MentionRetaliationSettings.AI_ENABLE, true).apply()
    val changed = Session(); changed.ai.block = true; changed.start()
    changed.observer.emit(message(id = 3300))
    expect(changed.ai.entered.await(5, TimeUnit.SECONDS), "AI entered for account-switch fixture")
    changed.observer.emit(message(id = 3301, sender = "queued-old"))
    WeChatApis.accountApi.live = "new-live-account"
    changed.ai.release.countDown(); drain(changed.runtime)
    expect(WeChatApis.messages.senderApi!!.sent.isEmpty(), "account switch invalidates AI and already-bound queued event")
    changed.close()
}

private fun seenStoreAndFailure() {
    category = "persistent seen capacity expiration and single attempt"
    reset(); preferences().edit().putBoolean(MentionRetaliationSettings.ENABLE, true).apply()
    val now = System.currentTimeMillis()
    seen().seed((0 until 4096).associate { "fresh-$it" to now } + ("expired" to now - 700_000L))
    val full = Session(); full.start()
    full.observer.emit(message(id = 4001)); drain(full.runtime)
    expect(WeChatApis.messages.senderApi!!.sent.isEmpty(), "full persistent ledger fails closed rather than evicts fresh identities")
    expect(seen().all.size == 4096 && !seen().contains("expired"), "old entries prune while all 4096 fresh claims remain")
    full.close()

    reset(); preferences().edit().putBoolean(MentionRetaliationSettings.ENABLE, true).apply()
    seen().seed(mapOf("expired" to now - 700_000L, "retained" to now))
    val prune = Session(); prune.start()
    prune.observer.emit(message(id = 4002)); drain(prune.runtime)
    expect(!seen().contains("expired") && seen().contains("retained") && seen().contains(key(4002)), "reserve removes stale identity, keeps fresh, commits new source before send")
    prune.close()
    val reopened = Session(); reopened.start()
    reopened.observer.emit(message(id = 4002)); drain(reopened.runtime)
    expect(WeChatApis.messages.senderApi!!.sent.size == 1, "persistent identity survives runtime generations")
    reopened.close()

    reset(); preferences().edit().putBoolean(MentionRetaliationSettings.ENABLE, true).apply()
    val failed = Session(); failed.start()
    WeChatApis.messages.senderApi!!.accepted = false
    failed.observer.emit(message(id = 4003)); drain(failed.runtime)
    failed.observer.emit(message(id = 4003)); drain(failed.runtime)
    expect(WeChatApis.messages.senderApi!!.sent.size == 1 && seen().contains(key(4003)), "host send false leaves claim and never retries")
    failed.close()

    reset(); preferences().edit().putBoolean(MentionRetaliationSettings.ENABLE, true).apply()
    seen().commitAccepted = false
    val diskFailed = Session(); diskFailed.start()
    diskFailed.observer.emit(message(id = 4004)); drain(diskFailed.runtime)
    expect(WeChatApis.messages.senderApi!!.sent.isEmpty(), "uncommitted ledger prevents host send")
    diskFailed.close()
}

private fun settingsSnapshotsAndGenerations() {
    category = "real Settings snapshot and owner generation isolation"
    reset()
    val prefs = preferences()
    expect(!MentionRetaliationSettings.load(Context()).enabled, "real Settings default off")
    prefs.edit().putBoolean(MentionRetaliationSettings.ENABLE, true)
        .putString(MentionRetaliationSettings.AI_BASE_URL, "  https://example.invalid/v1  ")
        .putString(MentionRetaliationSettings.AI_API_KEY, "  key  ")
        .putString(MentionRetaliationSettings.AI_MODEL, "  model  ")
        .putStringSet(MentionRetaliationSettings.EXCLUDED_GROUPS, setOf("excluded@chatroom"))
        .putStringSet(MentionRetaliationSettings.EXCLUDED_FRIENDS, setOf("excluded-peer")).apply()
    val config = MentionRetaliationSettings.load(Context())
    expect(config.aiBaseUrl == "https://example.invalid/v1" && config.aiApiKey == "key" && config.aiModel == "model", "real settings trim endpoint/key/model")
    expect(config.excludedGroups == setOf("excluded@chatroom") && config.excludedFriends == setOf("excluded-peer"), "real setting reads both exclusion sets")
    prefs.edit().putBoolean(MentionRetaliationSettings.AI_ENABLE, true).apply()
    val sessions = mutableListOf<Session>()
    val failures = mutableListOf<Throwable>()
    val owner = PreferenceRuntimeOwner(prefs, setOf(MentionRetaliationSettings.ENABLE),
        enabled = { prefs.getBoolean(MentionRetaliationSettings.ENABLE, false) },
        create = { resources ->
            val runtime = MentionRetaliationRuntime(Context(), resources)
            expect(runtime.install(), "owner creates installed runtime")
            // Keep direct runtime for barriers; its lifetime is owned only by real owner resources.
            activeRuntime = runtime
        }, onError = { failures += it })
    owner.start()
    val old = activeRuntime!!
    val ai = MentionRetaliationAiClient.instances.last().also { it.block = true }
    WeChatApis.messages.observer!!.emit(message(id = 5001))
    expect(ai.entered.await(5, TimeUnit.SECONDS), "old generation enters AI")
    prefs.edit().putBoolean(MentionRetaliationSettings.ENABLE, false).apply()
    drain(old)
    prefs.edit().putBoolean(MentionRetaliationSettings.ENABLE, true).apply()
    val fresh = activeRuntime!!
    expect(old !== fresh && ai.closed, "disable/re-enable creates separate generation and cancels old client")
    WeChatApis.messages.observer!!.emit(message(id = 5002, sender = "fresh-peer")); drain(fresh)
    expect(WeChatApis.messages.senderApi!!.sent.size == 1 && WeChatApis.messages.senderApi!!.sent.single().users == listOf("fresh-peer"), "only fresh enabled interval emits a reply")
    owner.close(); drain(fresh)
    expect(failures.isEmpty() && prefs.listeners.isEmpty() && WeChatApis.messages.observer!!.listeners.isEmpty(), "real owner closes all generation-local resources")
}
private var activeRuntime: MentionRetaliationRuntime? = null

fun main() {
    featureAndOwner()
    runtimeSourcesAndNativeBody()
    cachedAccountAndQueueShutdown()
    seenStoreAndFailure()
    settingsSnapshotsAndGenerations()
    println("PASS mention retaliation production Feature/Runtime/Settings/Engine/owners: $assertions assertions")
    counts.forEach { (name, count) -> println("  $name: $count") }
    println("Boundary: Android/SP/API/Dex/BaseFeature/AI doubles; actual feature runtime/engine/settings/resource and preference ownership; no Gradle/network/live sends")
}
