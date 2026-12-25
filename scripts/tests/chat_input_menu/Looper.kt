package android.os

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

object Build { object VERSION { const val SDK_INT=36 } }
object Process {
    const val THREAD_PRIORITY_BACKGROUND=10
    @Volatile var backgroundThreads=0
    fun setThreadPriority(priority:Int) { check(priority==THREAD_PRIORITY_BACKGROUND); backgroundThreads++ }
}
object Looper {
    private val ui = Thread.currentThread()
    fun getMainLooper() = this
    fun myLooper() = if (Thread.currentThread() === ui) this else null
}
class Handler(looper:Looper) {
    fun post(task:()->Unit) = queue.offer(Callback(this,task))
    fun postDelayed(task:Runnable,delay:Long):Boolean = synchronized(delayed) {
        delayed += Delayed(this,task,clock+delay)
        true
    }
    fun removeCallbacks(task:Runnable) {
        synchronized(delayed) { delayed.removeAll { it.owner===this && it.task===task } }
        queue.removeIf { it.owner===this && it.runnable===task }
    }
    fun removeCallbacksAndMessages(token:Any?) {
        queue.removeIf { it.owner===this }
        synchronized(delayed) { delayed.removeAll { it.owner===this } }
    }
    companion object {
        private data class Callback(val owner:Handler,val task:()->Unit,val runnable:Runnable?=null)
        private data class Delayed(val owner:Handler,val task:Runnable,val due:Long)
        private val queue=LinkedBlockingQueue<Callback>()
        private val delayed=mutableListOf<Delayed>()
        private var clock=0L
        fun next() = checkNotNull(queue.poll(4,TimeUnit.SECONDS)) { "Missing UI callback" }.task.invoke()
        fun drain() { while (true) (queue.poll() ?: return).task.invoke() }
        fun pending()=queue.size
        fun pendingDelayed()=synchronized(delayed) { delayed.size }
        fun advance(millis:Long) {
            val ready=synchronized(delayed) { clock+=millis; delayed.filter { it.due<=clock }.also { delayed.removeAll(it.toSet()) } }
            ready.forEach { item -> queue.offer(Callback(item.owner,{ item.task.run() },item.task)) }
        }
    }
}
