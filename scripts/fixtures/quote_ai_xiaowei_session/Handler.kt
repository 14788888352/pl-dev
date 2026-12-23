package android.os

class Looper private constructor() {
    companion object { private val main = Looper(); fun getMainLooper() = main }
}
class Handler(looper: Looper) {
    fun post(action: Runnable) = postDelayed(action, 0)
    fun postDelayed(action: Runnable, delay: Long): Boolean {
        synchronized(tasks) { tasks.add(Work(now + delay, sequence++, action)) }; return true
    }
    fun removeCallbacks(action: Runnable) { synchronized(tasks) { tasks.removeAll { it.action === action } } }
    companion object {
        private data class Work(val time: Long, val sequence: Int, val action: Runnable)
        private val tasks = ArrayList<Work>()
        private var now = 0L
        private var sequence = 0
        var executing = false
        fun drain() {
            var n = 0
            while (true) {
                val work = synchronized(tasks) {
                    tasks.filter { it.time <= now }.minWithOrNull(compareBy<Work> { it.time }.thenBy { it.sequence })
                        ?.also { tasks.remove(it) }
                } ?: return
                check(++n < 1000) { "Handler loop" }
                executing = true
                try { work.action.run() } finally { executing = false }
            }
        }
        fun advance(delay: Long) { now += delay; drain() }
        fun reset() { tasks.clear(); now = 0; sequence = 0; executing = false }
    }
}
