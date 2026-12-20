package android.os

object Build {
    object VERSION {
        @JvmField var SDK_INT: Int = 35
    }
    object VERSION_CODES {
        const val R: Int = 30
        const val S: Int = 31
        const val UPSIDE_DOWN_CAKE: Int = 34
    }
}

class Bundle

class Looper private constructor(private val owner: Thread) {
    companion object {
        private val main = Looper(Thread.currentThread())
        @JvmStatic fun getMainLooper(): Looper = main
        @JvmStatic fun myLooper(): Looper? = if (Thread.currentThread() === main.owner) main else null
    }
}

class Handler(private val looper: Looper = Looper.getMainLooper()) {
    private data class Task(val runnable: Runnable, val dueAt: Long)
    private val tasks = ArrayList<Task>()

    fun post(runnable: Runnable): Boolean = synchronized(tasks) {
        tasks += Task(runnable, 0L)
        true
    }

    fun postDelayed(runnable: Runnable, delayMillis: Long): Boolean = synchronized(tasks) {
        tasks += Task(runnable, System.nanoTime() / 1_000_000L + delayMillis)
        true
    }

    fun removeCallbacks(runnable: Runnable) = synchronized(tasks) {
        tasks.removeAll { it.runnable === runnable }
    }

    fun drain(includeDelayed: Boolean = true) {
        while (true) {
            val task = synchronized(tasks) {
                val now = System.nanoTime() / 1_000_000L
                val index = tasks.indexOfFirst { includeDelayed || it.dueAt == 0L || it.dueAt <= now }
                if (index < 0) null else tasks.removeAt(index)
            } ?: return
            if (task.dueAt == 0L || includeDelayed || task.dueAt <= System.nanoTime() / 1_000_000L) task.runnable.run()
        }
    }

    fun pendingCount(): Int = synchronized(tasks) { tasks.size }
}

class ParcelFileDescriptor private constructor(val file: java.io.File) : AutoCloseable {
    override fun close() = Unit
    companion object {
        const val MODE_READ_ONLY: Int = 0x10000000
        @JvmStatic fun open(file: java.io.File, mode: Int): ParcelFileDescriptor = ParcelFileDescriptor(file)
    }
}
