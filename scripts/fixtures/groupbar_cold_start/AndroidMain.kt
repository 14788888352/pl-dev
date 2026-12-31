package android.os

object Build { object VERSION { const val SDK_INT = 36 } }
class Looper { companion object { private val main = Looper(); @JvmStatic fun getMainLooper() = main; @JvmStatic fun myLooper() = main } }
object Queue {
    data class Task(val handler: Handler, val runnable: Runnable, val at: Long, val order: Int)
    val tasks = mutableListOf<Task>()
    var now = 0L
    private var order = 0
    var executions = 0
    fun add(handler: Handler, r: Runnable, delay: Long): Boolean { tasks += Task(handler, r, now + delay, order++); return true }
    fun one(): Boolean {
        val next = tasks.minWithOrNull(compareBy<Task> { it.at }.thenBy { it.order }) ?: return false
        tasks.remove(next); now = next.at; executions++; next.runnable.run(); return true
    }
    fun immediate() { var budget = 100; while (tasks.any { it.at <= now }) { check(budget-- > 0); one() } }
    fun drain() { var budget = 500; while (tasks.isNotEmpty()) { check(budget-- > 0) { "unbounded main queue" }; one() } }
    fun reset() { check(tasks.isEmpty()); now = 0; executions = 0 }
}
class Handler(val looper: Looper) {
    fun post(r: Runnable) = Queue.add(this, r, 0)
    fun postDelayed(r: Runnable, delay: Long) = Queue.add(this, r, delay)
    fun removeCallbacks(r: Runnable) { Queue.tasks.removeAll { it.handler === this && it.runnable === r } }
}
