package t.mma.ui

import android.os.Looper
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import t.mma.utils.HLog

private val assertions = AtomicInteger()
private fun expect(value: Boolean, message: String) {
    check(value) { message }
    assertions.incrementAndGet()
}
private fun await(latch: CountDownLatch, message: String) = expect(latch.await(8, TimeUnit.SECONDS), message)

/** A real dedicated main thread; its queue stops making progress while the fixture blocks. */
private class MainThreadHarness : AutoCloseable {
    private val jobs = LinkedBlockingQueue<Runnable>()
    private val stopped = CountDownLatch(1)
    private val stop = Runnable { }
    val thread = Thread({
        try {
            while (true) {
                val next = jobs.take()
                if (next === stop) break
                next.run()
            }
        } finally { stopped.countDown() }
    }, "Fixture-AndroidMain").apply { isDaemon = true }

    init { Looper.installMainThread(thread); thread.start() }
    fun <T> submit(action: () -> T): CompletableFuture<T> {
        val result = CompletableFuture<T>()
        jobs.put(Runnable {
            try { result.complete(action()) }
            catch (error: Throwable) { result.completeExceptionally(error) }
        })
        return result
    }
    fun <T> run(action: () -> T): T = submit(action).get(8, TimeUnit.SECONDS)
    override fun close() { jobs.put(stop); await(stopped, "fixture main thread exits") }
}

/** Reflection inspects production resources; it does not replace its timer or expose a new API. */
private fun timer(): ScheduledThreadPoolExecutor {
    val fields = SettingsOpenTrace::class.java.declaredFields
    val field = fields.single { ScheduledThreadPoolExecutor::class.java.isAssignableFrom(it.type) }
    field.isAccessible = true
    return field.get(null) as ScheduledThreadPoolExecutor
}
private fun scheduled(trace: SettingsOpenTrace): Future<*> {
    val field = SettingsOpenTrace::class.java.getDeclaredField("timeout")
    field.isAccessible = true
    return field.get(trace) as Future<*>
}
private fun afterDeadline(executor: ScheduledThreadPoolExecutor) {
    val barrier = CountDownLatch(1)
    executor.schedule({ barrier.countDown() }, 1700, TimeUnit.MILLISECONDS)
    await(barrier, "watchdog executor passes an additional real timeout deadline")
}
private fun blockedMainUi(release: CountDownLatch, entered: CountDownLatch) {
    entered.countDown()
    await(release, "blocked main released after its stack is captured")
}

private fun capturesBlockedMain(main: MainThreadHarness) {
    HLog.reset()
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val completed = CountDownLatch(1)
    val reference = AtomicReference<SettingsOpenTrace>()
    val task = main.submit {
        val trace = SettingsOpenTrace.begin()
        reference.set(trace)
        trace.mark("install_owner")
        trace.mark("compose_content")
        try { blockedMainUi(release, entered) }
        finally { trace.close(); completed.countDown() }
    }
    try {
        await(entered, "main reaches the blocking UI stage")
        val entry = HLog.awaitEntry()
        expect(release.count == 1L && completed.count == 1L, "main is still blocked when the diagnostic arrives")
        expect(entry.thread !== main.thread, "diagnostic is independent of the blocked main thread")
        expect(entry.thread.name == "Hchat-SettingsOpenTrace" && entry.thread.isDaemon, "production daemon timer owns diagnostic")
        val elapsed = Regex("首帧等待 (\\d+)ms，阶段=compose_content").find(entry.message)
        expect(elapsed != null, "diagnostic includes the latest stage and elapsed milliseconds")
        expect(elapsed!!.groupValues[1].toLong() >= 1400, "real production 1500ms deadline was not shortened")
        val snapshot = checkNotNull(entry.error)
        expect(snapshot.message == "设置入口主线程快照", "diagnostic preserves the snapshot Throwable label")
        expect(snapshot.stackTrace.any { it.className == "t.mma.ui.MainKt" && it.methodName == "blockedMainUi" },
            "snapshot contains the main blocking UI frame, not the watchdog stack")
        expect(snapshot.stackTrace.any { it.className == "java.util.concurrent.CountDownLatch" && it.methodName == "await" },
            "snapshot captures main waiting in the controlled latch")
        scheduled(reference.get()).get(8, TimeUnit.SECONDS)
        expect(scheduled(reference.get()).isDone && !scheduled(reference.get()).isCancelled,
            "timed-out watchdog completes its one-shot scheduled future")
        reference.get().mark("after_timeout")
        afterDeadline(timer())
        expect(release.count == 1L && HLog.entries.size == 1,
            "an unresolved opening emits at most one diagnostic across another full deadline")
        expect(HLog.entries.single().message == entry.message, "marks after timeout preserve the delivered stage")
        reference.get().close()
        reference.get().close()
        expect(HLog.entries.size == 1, "repeated close after timeout emits no extra diagnostic")
    } finally {
        release.countDown()
        task.get(8, TimeUnit.SECONDS)
    }
    await(completed, "main completes after diagnostic verification")
    println("PASS blocked main: real 1500ms independent daemon watchdog captures main latch stack + latest stage; at most one log")
}

private fun closeCancelsAndReclaims(main: MainThreadHarness) {
    HLog.reset()
    val executor = timer()
    expect(executor.corePoolSize == 1, "production uses one timer worker")
    expect(executor.removeOnCancelPolicy, "production immediately removes cancelled delayed tasks")
    expect(executor.allowsCoreThreadTimeOut(), "idle timer worker can exit")
    expect(executor.getKeepAliveTime(TimeUnit.SECONDS) == 30L, "production idle keepalive remains 30 seconds")
    val trace = main.run {
        SettingsOpenTrace.begin().also {
            it.mark("wait_first_draw")
            it.close()
            it.close()
            it.mark("already_closed")
        }
    }
    expect(scheduled(trace).isCancelled && scheduled(trace).isDone, "normal first-frame/teardown close cancels its timer")
    expect(executor.queue.isEmpty(), "closed opening does not remain in timer delay queue")
    var maximumAfterClose = 0
    main.run {
        repeat(4000) {
            val opening = SettingsOpenTrace.begin()
            opening.mark("wait_first_draw")
            opening.close()
            maximumAfterClose = maxOf(maximumAfterClose, executor.queue.size)
            check(scheduled(opening).isCancelled) { "cancelled future $it remains live" }
        }
    }
    expect(maximumAfterClose == 0 && executor.queue.isEmpty(), "4000 cancelled openings leave a bounded zero-length queue")
    afterDeadline(executor)
    expect(HLog.entries.isEmpty(), "normal close and all 4000 cancelled openings remain silent past their original deadlines")
    expect(executor.queue.isEmpty(), "cancelled timers never reappear after their deadlines")
    println("PASS normal close + idempotence + 4000 begin/close operations: queue max-after-close=$maximumAfterClose, no delayed diagnostics")
}

fun main() {
    MainThreadHarness().use { main ->
        capturesBlockedMain(main)
        closeCancelsAndReclaims(main)
    }
    println("PASS SettingsOpenTrace real production source: ${assertions.get()} assertions; controlled Looper/HLog boundaries only")
}
