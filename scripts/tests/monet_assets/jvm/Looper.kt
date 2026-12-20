package android.os

object Build { object VERSION_CODES { const val R = 30 } }
class Looper {
    companion object {
        private val main = Looper()
        private val owner = Thread.currentThread()
        fun getMainLooper() = main
        fun myLooper() = main.takeIf { Thread.currentThread() == owner }
    }
}
class Handler(looper: Looper) {
    companion object { val pending = mutableListOf<Runnable>() }
    fun post(action: Runnable) = pending.add(action)
    fun postDelayed(action: Runnable, delay: Long) = post(action)
    fun removeCallbacks(action: Runnable) { pending.remove(action) }
}
