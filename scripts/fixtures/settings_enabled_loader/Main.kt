package t.mma.ui

import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

private val assertions = AtomicInteger()
private fun expect(value: Boolean, message: String) {
    check(value) { message }
    assertions.incrementAndGet()
}
private fun await(latch: CountDownLatch, message: String) {
    expect(latch.await(5, TimeUnit.SECONDS), message)
}
private class Provider(private val id: String, private val label: String = id) : FeatureSettingsProvider {
    override fun featureId() = id
    override fun title() = label
    override fun subtitle() = ""
}
private fun ids(providers: List<FeatureSettingsProvider>) = providers.map { it.featureId() }

private fun registrySemantics() {
    val registry = UIRegistry.get()
    registry.clear()
    val first = Provider("same", "old")
    val replacement = Provider("same", "new")
    registry.registerProvider(first) { false }
    val before = registry.snapshotEnabledProviders()
    registry.registerProvider(replacement) { true }
    registry.registerProvider(Provider("false")) { false }
    registry.registerProvider(Provider("throw")) { error("ordinary callback failure") }
    registry.registerProvider(Provider("missing"))
    expect(registry.getAllProviders().count { it.featureId() == "same" } == 1, "duplicate registration replaces atomically")
    expect(registry.getEnabledProviders() == listOf(replacement), "sync API preserves enabled/missing/error behavior")
    expect(before.evaluate { }.isEmpty(), "snapshot retains original callback rather than replacement")
    expect(registry.snapshotEnabledProviders().revision > before.revision, "revision advances with registration")
    val copy = registry.getAllProviders()
    registry.clear()
    expect(copy.size == 4 && registry.getAllProviders().isEmpty(), "provider list is a stable copy")
    expect(runCatching { (copy as MutableList<FeatureSettingsProvider>).clear() }.isFailure, "provider copy is unmodifiable")
    registry.registerProvider(Provider("reentrant")) {
        val mutationDone = CountDownLatch(1)
        val mutation = thread(name = "registry-callback-mutation") {
            registry.registerProvider(Provider("added")) { true }
            mutationDone.countDown()
        }
        await(mutationDone, "callback never holds registry lock")
        mutation.join(5000)
        true
    }
    expect(ids(registry.getEnabledProviders()) == listOf("reentrant"), "current evaluation uses one snapshot")
    expect(ids(registry.getEnabledProviders()) == listOf("reentrant", "added"), "next evaluation sees callback registration")
    registry.clear()
    registry.registerProvider(Provider("cancel")) { throw CancellationException("cancel callback") }
    expect(runCatching { registry.getEnabledProviders() }.exceptionOrNull() is CancellationException, "sync API never converts cancellation to false")
    registry.clear()
    val stable = Provider("stable")
    val stableCheck: () -> Boolean = { true }
    registry.registerProvider(stable, stableCheck)
    val stableSnapshot = registry.snapshotEnabledProviders()
    val stableResult = stableSnapshot.evaluate { }
    registry.registerProvider(Provider("unrelated")) { true }
    expect(stableSnapshot.retainCurrent(stableResult, registry.snapshotEnabledProviders()) == listOf(stable), "unrelated registration retains unchanged result")
    registry.registerProvider(stable) { false }
    expect(stableSnapshot.retainCurrent(stableResult, registry.snapshotEnabledProviders()).isEmpty(), "same provider with replaced callback invalidates old result")
    registry.clear()
    registry.registerProvider(stable, stableCheck)
    expect(stableSnapshot.retainCurrent(stableResult, registry.snapshotEnabledProviders()).isEmpty(), "clear and re-register identical objects still invalidates old lifetime")
    var checks = 0
    registry.registerProvider(Provider("later")) { error("later callback must never run") }
    expect(runCatching {
        registry.getEnabledProviders { if (++checks == 1) throw CancellationException("cancel before evaluate") }
    }.exceptionOrNull() is CancellationException, "caller cancellation check escapes error compatibility handler")
    registry.clear()
}

private fun syncApiBlocks() {
    val registry = UIRegistry.get()
    registry.clear()
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val returned = CountDownLatch(1)
    val failure = AtomicReference<Throwable?>()
    registry.registerProvider(Provider("blocked-sync")) {
        entered.countDown()
        await(release, "sync callback release")
        true
    }
    val worker = thread(name = "legacy-sync-caller") {
        try { registry.getEnabledProviders() } catch (error: Throwable) { failure.set(error) }
        finally { returned.countDown() }
    }
    try {
        await(entered, "sync callback entered")
        expect(returned.count == 1L, "legacy synchronous API remains blocked at callback")
    } finally {
        release.countDown()
        await(returned, "sync call eventually returns")
        worker.join(5000)
    }
    expect(failure.get() == null, "sync fixture finishes cleanly")
    registry.clear()
}

private suspend fun CoroutineScope.asyncEntryAndReload() {
    val registry = UIRegistry.get()
    registry.clear()
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val evaluatedThread = AtomicReference<Thread?>()
    val callerThread = Thread.currentThread()
    val old = Provider("old")
    registry.registerProvider(old) {
        evaluatedThread.set(Thread.currentThread())
        entered.countDown()
        await(release, "async callback release")
        true
    }
    // UNDISTPATCHED starts load() on this caller before its IO suspension, like composition launch.
    val request = async(start = CoroutineStart.UNDISPATCHED) { SettingsEnabledLoader.load() }
    try {
        await(entered, "suspend callback entered on IO")
        expect(!request.isCompleted, "caller reaches assertion while enabled callback and suspend result remain blocked")
        expect(evaluatedThread.get() !== callerThread, "callback runs away from caller thread")
        val reloaded = CountDownLatch(1)
        val reloadFailure = AtomicReference<Throwable?>()
        val reload = thread(name = "registry-reload") {
            try {
                registry.clear()
                registry.registerProvider(Provider("new")) { true }
                registry.unregisterProvider("missing")
            } catch (error: Throwable) { reloadFailure.set(error) }
            finally { reloaded.countDown() }
        }
        await(reloaded, "clear/register/unregister proceed during blocked callback")
        reload.join(5000)
        expect(reloadFailure.get() == null, "concurrent reload succeeds")
        release.countDown()
        expect(request.await().isEmpty(), "reload discards old registration identities before publication")
        expect(ids(SettingsEnabledLoader.load()) == listOf("new"), "next request captures reloaded registry")
    } finally {
        release.countDown()
        request.cancelAndJoin()
        registry.clear()
    }
}

private suspend fun CoroutineScope.cancelRunningAndQueued() {
    val registry = UIRegistry.get()
    registry.clear()
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val firstCalls = AtomicInteger()
    val laterCalls = AtomicInteger()
    val writes = AtomicInteger()
    registry.registerProvider(Provider("blocked")) {
        firstCalls.incrementAndGet()
        entered.countDown()
        await(release, "cancelled sync callback returns")
        true
    }
    registry.registerProvider(Provider("later")) { laterCalls.incrementAndGet(); true }
    val running = launch(start = CoroutineStart.UNDISPATCHED) {
        SettingsEnabledLoader.load()
        writes.incrementAndGet()
    }
    var queued: Job? = null
    try {
        await(entered, "first callback entered before cancellation")
        // Same dispatcher plus UNDISTPATCHED reaches the held mutex before launch returns.
        queued = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            SettingsEnabledLoader.load()
            writes.incrementAndGet()
        }
        expect(queued.isActive && !queued.isCompleted, "second request is suspended in evaluation lane")
        queued.cancel()
        running.cancel()
        expect(firstCalls.get() == 1, "queued load never evaluates while first owns global lane")
        release.countDown()
        running.join()
        queued.join()
        expect(firstCalls.get() == 1, "cancelled queued load never invokes a callback")
        expect(laterCalls.get() == 0, "running cancellation stops between callbacks")
        expect(writes.get() == 0, "late synchronous result never reaches caller publication")
        registry.clear()
        registry.registerProvider(Provider("fresh")) { true }
        expect(ids(SettingsEnabledLoader.load()) == listOf("fresh"), "cancellation releases global lane for fresh request")
        var callbackCancellationEscaped = false
        registry.clear()
        registry.registerProvider(Provider("cancel")) { throw CancellationException("callback cancellation") }
        try { SettingsEnabledLoader.load() } catch (_: CancellationException) { callbackCancellationEscaped = true }
        expect(callbackCancellationEscaped, "suspend API propagates callback cancellation")
        val preCancelledCalls = AtomicInteger()
        registry.clear()
        registry.registerProvider(Provider("pre-cancel")) { preCancelledCalls.incrementAndGet(); true }
        val preCancelled = launch(start = CoroutineStart.LAZY) { SettingsEnabledLoader.load() }
        preCancelled.cancelAndJoin()
        expect(preCancelledCalls.get() == 0, "request cancelled before start invokes zero callbacks")
        registry.clear()
        registry.registerProvider(Provider("error")) { error("load error compatibility") }
        registry.registerProvider(Provider("ok")) { true }
        expect(ids(SettingsEnabledLoader.load()) == listOf("ok"), "ordinary callback error remains false without cancelling later checks")
    } finally {
        release.countDown()
        running.cancelAndJoin()
        queued?.cancelAndJoin()
        registry.clear()
    }
}

private suspend fun CoroutineScope.serialEvaluation() {
    val registry = UIRegistry.get()
    registry.clear()
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val active = AtomicInteger()
    val peak = AtomicInteger()
    val calls = AtomicInteger()
    registry.registerProvider(Provider("serial")) {
        val concurrent = active.incrementAndGet()
        peak.updateAndGet { maxOf(it, concurrent) }
        calls.incrementAndGet()
        entered.countDown()
        try { await(release, "serial callback release"); true } finally { active.decrementAndGet() }
    }
    val requests = (0 until 12).map {
        async(start = CoroutineStart.UNDISPATCHED) { SettingsEnabledLoader.load() }
    }
    try {
        await(entered, "serial batch first callback entered")
        expect(calls.get() == 1 && peak.get() == 1, "only one evaluation enters before gate release")
        release.countDown()
        for (request in requests) expect(ids(request.await()) == listOf("serial"), "serial request returns enabled snapshot")
        expect(calls.get() == 12 && peak.get() == 1 && active.get() == 0, "global mutex permits at most one evaluation")
    } finally {
        release.countDown()
        for (request in requests) request.cancelAndJoin()
        registry.clear()
    }
}

fun main() = runBlocking {
    withTimeout(30000) {
        registrySemantics()
        syncApiBlocks()
        asyncEntryAndReload()
        cancelRunningAndQueued()
        serialEvaluation()
    }
    println("PASS settings enabled loader: $assertions assertions; real UIRegistry/loader/coroutines; blocking legacy control, caller yield, reload, snapshot, cancellation, serial lane")
}
