package t.mma.hooks.items.homesidepanel.panel.data

import java.io.Closeable
import java.io.InterruptedIOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal class PanelDataUnavailable(message: String) : IllegalStateException(message)

/** One owner per panel: construction starts no thread, request or periodic refresh. */
internal class PanelDataRequests(
    private val dispatch: (Runnable) -> Unit,
    private val log: (Throwable) -> Unit,
    private val timeoutMillis: Long = 12_000L,
) : Closeable {
    private val lock = Any()
    private val pending = mutableSetOf<Task<*>>()
    private var closed = false
    private val worker = ThreadPoolExecutor(2, 2, 30L, TimeUnit.SECONDS,
        ArrayBlockingQueue(16), factory("Hchat-PanelData")).apply { allowCoreThreadTimeOut(true) }
    private val timer = ScheduledThreadPoolExecutor(1, factory("Hchat-PanelDeadline")).apply {
        removeOnCancelPolicy = true
        setKeepAliveTime(30L, TimeUnit.SECONDS)
        allowCoreThreadTimeOut(true)
    }

    fun <T> request(callback: (PanelDataState<T>) -> Unit, work: (Scope) -> T): PanelDataRequest {
        val task = Task(callback)
        synchronized(lock) {
            if (closed) return PanelDataRequest {}
            pending.add(task)
        }
        task.publish(PanelDataState.Loading, terminal = false)
        try {
            task.setDeadline(timer.schedule({ task.timeout() }, timeoutMillis, TimeUnit.MILLISECONDS))
            task.setFuture(worker.submit {
                try {
                    task.scope.ensureActive()
                    val result = work(task.scope)
                    task.scope.ensureActive()
                    task.publish(PanelDataState.Ready(result), terminal = true)
                } catch (error: Throwable) {
                    if (task.canFinish()) {
                        if (error !is PanelDataUnavailable) runCatching { log(error) }
                        task.publish(PanelDataState.Unavailable(if (error is PanelDataUnavailable)
                            error.message.orEmpty() else "数据暂不可用，请稍后重试"), terminal = true)
                    }
                } finally {
                    task.releaseResources()
                }
            })
        } catch (error: RejectedExecutionException) {
            task.publish(PanelDataState.Unavailable("请求繁忙，请稍后重试"), terminal = true)
        }
        return task
    }

    fun cancelAll() {
        synchronized(lock) { pending.toList() }.forEach(PanelDataRequest::cancel)
        worker.purge()
    }

    fun report(error: Throwable) { runCatching { log(error) } }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
        }
        cancelAll()
        // Each task stops its transport before interrupting its own worker. A second
        // global interrupt could otherwise race a concurrent task's cancellation hooks.
        worker.shutdown()
        timer.shutdown()
    }

    internal class Scope {
        private val lock = Any()
        private var stopped = false
        private val resources = mutableSetOf<() -> Unit>()

        fun ensureActive() {
            synchronized(lock) { if (stopped || Thread.currentThread().isInterrupted) throw InterruptedIOException("Panel request cancelled") }
        }

        /** Installing after cancellation immediately closes the newly-created resource. */
        fun onCancel(action: () -> Unit): () -> Unit {
            val runNow = synchronized(lock) { if (stopped) true else { resources.add(action); false } }
            if (runNow) runCatching(action)
            return { synchronized(lock) { resources.remove(action) }; Unit }
        }

        fun stop() {
            val actions = synchronized(lock) {
                if (stopped) return
                stopped = true
                resources.toList().also { resources.clear() }
            }
            actions.forEach { runCatching(it) }
        }

        /** Completed work closes its own streams; cancellation hooks must not run as failures. */
        fun complete() {
            synchronized(lock) { stopped = true; resources.clear() }
        }
    }

    private inner class Task<T>(callback: (PanelDataState<T>) -> Unit) : PanelDataRequest {
        private val gate = Any()
        private var receiver: ((PanelDataState<T>) -> Unit)? = callback
        private var finished = false
        private var stopRequested = false
        private var stopDone = false
        private var future: Future<*>? = null
        private var deadline: Future<*>? = null
        val scope = Scope()

        fun setFuture(value: Future<*>) {
            val interrupt = synchronized(gate) { future = value; stopDone }
            // A late hand-off must not interrupt while the cancellation owner is
            // still stopping the transport; normal completion needs no interrupt.
            if (interrupt) value.cancel(true)
        }

        fun setDeadline(value: Future<*>) {
            synchronized(gate) { deadline = value; if (receiver == null || finished) value.cancel(false) }
        }

        fun canFinish(): Boolean = synchronized(gate) { receiver != null && !finished }

        fun publish(value: PanelDataState<T>, terminal: Boolean, cancelWork: Boolean = false): Boolean {
            val stop = synchronized(gate) {
                if (receiver == null || finished) return false
                if (terminal) { finished = true; deadline?.cancel(false) }
                if (cancelWork && !stopRequested) { stopRequested = true; true } else false
            }
            if (stop) stopWork()
            dispatch(Runnable {
                synchronized(gate) {
                    val current = receiver ?: return@Runnable
                    // cancel() and callback dispatch share the gate: no callback after cancel returns.
                    try { current(value) } catch (error: Throwable) { report(error) }
                    if (terminal) receiver = null
                }
                if (terminal) synchronized(lock) { pending.remove(this) }
            })
            return true
        }

        fun timeout() {
            publish(PanelDataState.Unavailable("请求超时，请稍后重试"), terminal = true, cancelWork = true)
        }

        // Claiming cancellation and natural completion share the gate; the worker's
        // finally block cannot clear hooks already owned by a cancellation request.
        fun releaseResources() { synchronized(gate) { if (!stopRequested) scope.complete() } }

        private fun stopWork() {
            scope.stop() // Do not introduce a gate lock around resource hooks here.
            val interrupt = synchronized(gate) { stopDone = true; future }
            interrupt?.cancel(true)
        }

        override fun cancel() {
            val stop = synchronized(gate) {
                receiver = null
                finished = true
                deadline?.cancel(false)
                if (stopRequested) false else { stopRequested = true; true }
            }
            if (stop) stopWork()
            synchronized(lock) { pending.remove(this) }
        }
    }

    private fun factory(name: String): ThreadFactory = ThreadFactory { action ->
        Thread(action, name).apply { isDaemon = true }
    }
}

/** Single-flight is subscriber-owned: only the last cancellation stops the transport. */
internal class PanelDataRequestPool<T>(private val owner: PanelDataRequests) {
    private class Subscriber<T>(private var callback: ((PanelDataState<T>) -> Unit)?) {
        @Synchronized fun publish(state: PanelDataState<T>) {
            try { callback?.invoke(state) } finally { if (state !is PanelDataState.Loading) callback = null }
        }
        @Synchronized fun cancel() { callback = null }
    }
    private class Entry<T> {
        val receivers = mutableMapOf<Any, Subscriber<T>>()
        var request: PanelDataRequest? = null
    }
    private val lock = Any()
    private val entries = mutableMapOf<String, Entry<T>>()
    private val delivering = mutableSetOf<Subscriber<T>>()
    private var closed = false

    fun request(key: String, callback: (PanelDataState<T>) -> Unit, work: (PanelDataRequests.Scope) -> T): PanelDataRequest {
        val token = Any()
        val subscriber = Subscriber(callback)
        var start = false
        val entry = synchronized(lock) {
            if (closed) return PanelDataRequest {}
            entries.getOrPut(key) { start = true; Entry() }.also { it.receivers[token] = subscriber }
        }
        if (start) {
            val request = owner.request<T>({ state ->
                val receivers = synchronized(lock) {
                    if (entries[key] === entry) {
                        entry.receivers.values.toList().also {
                            if (state !is PanelDataState.Loading) {
                                delivering.addAll(it)
                                entries.remove(key)
                            }
                        }
                    } else emptyList()
                }
                try {
                    receivers.forEach { receiver -> runCatching { receiver.publish(state) }.onFailure(owner::report) }
                } finally {
                    synchronized(lock) { delivering.removeAll(receivers.toSet()) }
                }
            }, work)
            val cancel = synchronized(lock) { entry.request = request; entries[key] !== entry }
            if (cancel) request.cancel()
        }
        return PanelDataRequest {
            subscriber.cancel()
            val cancel = synchronized(lock) {
                entry.receivers.remove(token)
                if (entries[key] === entry && entry.receivers.isEmpty()) { entries.remove(key); entry.request } else null
            }
            cancel?.cancel()
        }
    }

    fun clear() {
        var callbacks: List<Subscriber<T>>
        val retired = synchronized(lock) {
            callbacks = entries.values.flatMap { it.receivers.values.toList() } + delivering
            delivering.clear()
            entries.values.toList().also { entries.clear() }
        }
        callbacks.forEach { it.cancel() }
        val tasks = retired.mapNotNull { it.request }
        tasks.forEach(PanelDataRequest::cancel)
    }

    fun close() {
        synchronized(lock) { closed = true }
        clear()
    }
}
