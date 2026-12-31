package t.mma.hooks.core

/** Explicit host compile port; no application/runtime initialization is simulated. */
class FeatureContext(private val host: android.content.Context, private val loader: ClassLoader,
    private val process: String = "com.tencent.mm") {
    class LoadParam(val processName: String)
    fun hostContext() = host
    fun hostClassLoader() = loader
    fun loadPackageParam() = LoadParam(process)
}

/** Explicit scheduling boundary: retain real callbacks but never execute native installers. */
object DexInstallScheduler {
    val created = mutableListOf<Installation>()
    private val pending = linkedSetOf<Installation>()
    var installerExecutions = 0
        private set
    class Installation(val key: String, val label: String) : AutoCloseable {
        var closed = false
            private set
        var task: (() -> Boolean)? = null
            private set
        fun schedule(installer: () -> Boolean) {
            if (closed) return
            task = { installerExecutions++; installer() }
            pending += this
        }
        override fun close() { closed = true; pending -= this }
    }
    fun installation(key: String, label: String = key) = Installation(key, label).also { created += it }
    fun pendingKeys() = pending.map { it.key }
}
