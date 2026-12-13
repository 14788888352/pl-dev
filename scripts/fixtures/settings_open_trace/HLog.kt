package t.mma.utils

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Records the real watchdog's caller thread and Throwable without dispatching on main. */
object HLog {
    data class Entry(val message: String, val error: Throwable?, val thread: Thread, val at: Long)
    val entries = CopyOnWriteArrayList<Entry>()
    private val delivered = LinkedBlockingQueue<Entry>()

    @JvmStatic fun e(message: String, error: Throwable? = null) {
        val entry = Entry(message, error, Thread.currentThread(), System.nanoTime())
        entries.add(entry)
        delivered.add(entry)
    }

    fun awaitEntry(): Entry = checkNotNull(delivered.poll(8, TimeUnit.SECONDS)) {
        "The independent watchdog did not deliver a diagnostic within 8 seconds"
    }

    fun reset() { entries.clear(); delivered.clear() }
}
