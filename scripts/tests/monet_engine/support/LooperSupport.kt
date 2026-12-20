package android.os

class Looper private constructor(private val owner: Thread) {
    companion object {
        private val main = Looper(Thread.currentThread())
        @JvmStatic fun getMainLooper(): Looper = main
        @JvmStatic fun myLooper(): Looper? = if (Thread.currentThread() === main.owner) main else null
    }
}
