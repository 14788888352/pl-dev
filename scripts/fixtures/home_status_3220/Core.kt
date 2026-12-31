package t.mma.hooks.core

class FeatureContext(private val host: android.content.Context, private val loader: ClassLoader,
    private val process: String = "com.tencent.mm") {
    class LoadParam(val processName: String)
    var onHostContext: (() -> Unit)? = null
    fun hostContext(): android.content.Context { onHostContext?.invoke(); return host }
    fun hostClassLoader() = loader
    fun loadPackageParam() = LoadParam(process)
    fun dexFinder(): Any = this
}

/** Explicit scheduler boundary: one initial attempt + six bounded retries, never a real clock. */
object DexInstallScheduler {
    private val pending = linkedSetOf<Installation>()
    val attempts = mutableListOf<Pair<String, Int>>()
    class Installation(val key: String) : AutoCloseable {
        var closed = false
        private var done = false
        private var tries = 0
        var task: (() -> Boolean)? = null
        fun schedule(installer: () -> Boolean) {
            if (closed || done) return
            task = installer
            if (tries >= 7) tries = 0
            pending += this
        }
        fun step() {
            if (closed || done || tries >= 7) return
            tries++
            attempts += key to tries
            done = task?.invoke() == true
            if (!done && !closed && tries < 7) pending += this
        }
        override fun close() { closed = true; pending -= this }
    }
    fun installation(key: String, label: String = key) = Installation(key)
    fun drain() {
        val work = pending.toList()
        pending.clear()
        work.forEach { it.step() }
    }
    fun count() = pending.size
}
