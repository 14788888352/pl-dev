package android.os

object Build { object VERSION { const val SDK_INT = 37 } }
class Looper {
    companion object {
        private val main = Looper()
        fun getMainLooper() = main
        fun myLooper() = main
    }
}
class Handler(looper: Looper) {
    private val tasks = mutableListOf<Runnable>()
    init { instances += this }
    fun post(task: Runnable): Boolean { tasks += task; return true }
    fun removeCallbacksAndMessages(token: Any?) { tasks.clear() }
    companion object {
        private val instances = mutableListOf<Handler>()
        fun pendingCount() = instances.sumOf { it.tasks.size }
    }
}
object SystemClock { fun elapsedRealtime() = System.nanoTime() / 1_000_000L }
