package android.os

object Build { object VERSION { var SDK_INT = 28 } }
class Handler {
    private val pending = java.util.ArrayDeque<Runnable>()
    fun post(action: Runnable): Boolean { pending.add(action); return true }
    fun removeCallbacksAndMessages(token: Any?) { pending.clear() }
    fun drain() { while (pending.isNotEmpty()) pending.removeFirst().run() }
}
