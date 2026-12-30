package android.os

class Bundle
object SystemClock { var now = 10_000L; fun uptimeMillis() = now }
class Looper private constructor() {
    companion object {
        private val main = Looper()
        var onMain = true
        fun getMainLooper() = main
        fun myLooper(): Looper? = if (onMain) main else null
    }
}
class Handler(val looper: Looper) {
    data class Task(val owner: Handler, val task: Runnable, val delay: Long)
    fun post(action: Runnable): Boolean { tasks += Task(this, action, 0); return true }
    fun postDelayed(action: Runnable, delay: Long): Boolean { tasks += Task(this, action, delay); return true }
    fun removeCallbacks(task: Runnable) { tasks.removeAll { it.owner === this && it.task === task } }
    fun removeCallbacksAndMessages(token: Any?) { tasks.removeAll { it.owner === this } }
    companion object {
        val tasks = mutableListOf<Task>()
        fun drain() {
            var budget = 100
            while (tasks.any { it.delay == 0L }) {
                check(budget-- > 0)
                val selected = tasks.first { it.delay == 0L }; tasks.remove(selected); selected.task.run()
            }
        }
        fun delayed() { val selected = tasks.toList(); tasks.clear(); selected.forEach { SystemClock.now += it.delay; it.task.run() }; drain() }
    }
}
