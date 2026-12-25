package android.os

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

object Build { object VERSION { const val SDK_INT=36 } }
object Looper {
    private val ui = Thread.currentThread()
    fun getMainLooper() = this
    fun myLooper() = if (Thread.currentThread() === ui) this else null
}
class Handler(looper:Looper) {
    fun post(task:()->Unit) = queue.offer(task)
    fun removeCallbacksAndMessages(token:Any?) = queue.clear()
    companion object {
        private val queue=LinkedBlockingQueue<()->Unit>()
        fun next() = checkNotNull(queue.poll(4,TimeUnit.SECONDS)) { "Missing UI callback" }.invoke()
        fun drain() { while (true) (queue.poll() ?: return).invoke() }
        fun pending()=queue.size
    }
}
