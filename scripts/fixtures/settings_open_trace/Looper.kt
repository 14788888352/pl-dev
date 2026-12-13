package android.os

/** Only supplies Android's designated main thread; there is no pumped Handler queue. */
class Looper private constructor(val thread: Thread) {
    companion object {
        @Volatile private var main: Looper? = null

        fun installMainThread(thread: Thread) { main = Looper(thread) }
        @JvmStatic fun getMainLooper(): Looper = checkNotNull(main) { "Install the fixture main thread first" }
    }
}
