package t.mma.hooks.items.homesidepanel.original

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.reflect.KProperty

// Explicit Compose state port: no dispatcher, delay, Job or cancellation is mocked.
class StatePort<T>(var value: T) {
    operator fun getValue(owner: Any?, property: KProperty<*>): T = value
    operator fun setValue(owner: Any?, property: KProperty<*>, next: T) {
        value = next
        if (next is HomeSidePanelProfile) RuntimeProbe.writes += next
    }
}
fun <T> mutableStateOf(value: T) = StatePort(value)

object RuntimeProbe {
    var now: () -> Long = { 0L }
    val writes = mutableListOf<HomeSidePanelProfile>()
    fun reset() { writes.clear() }
}

// The native/contact/IO side is the controllable suspend boundary, not production
// ProfileLoader's separate own-account/native parsing test responsibility.
class HomeSidePanelCityIndex
class HomeSidePanelProfileLoader(cityIndex: HomeSidePanelCityIndex) {
    suspend fun loadIdentity(): HomeSidePanelProfile = ProfileReads.load()
}
// Native installation/read terminal notifications are an explicit main-thread
// input port. Snapshotting before enqueue also exercises already-queued callbacks
// arriving after the toolbar closes/unregisters.
object HomeSidePanelNative8080 {
    private val listeners = linkedSetOf<() -> Unit>()
    var registrations = 0
    var unregistrations = 0
    val listenerCount: Int get() = listeners.size
    fun addStatusListener(listener: () -> Unit): AutoCloseable {
        registrations++
        listeners += listener
        var closed = false
        return AutoCloseable {
            if (!closed) {
                closed = true
                unregistrations++
                listeners -= listener
            }
        }
    }
    fun emitStatusChanged() { listeners.toList().forEach { it() } }
    fun queueStatusChanged() {
        val snapshot = listeners.toList()
        CoroutineScope(Dispatchers.Main).launch { snapshot.forEach { it() } }
    }
    fun reset() { listeners.clear(); registrations = 0; unregistrations = 0 }
}
object ProfileReads {
    var body: suspend (Int) -> HomeSidePanelProfile = { error("missing profile IO plan") }
    val started = mutableListOf<Long>()
    var active = 0
    var maximumActive = 0
    suspend fun load(): HomeSidePanelProfile {
        started += RuntimeProbe.now()
        active++
        maximumActive = maxOf(maximumActive, active)
        try { return body(started.size) } finally { active-- }
    }
    fun reset() { started.clear(); active = 0; maximumActive = 0 }
}

class CompositionPort { var disposals = 0; fun disposeComposition() { disposals++ } }
class OwnerPort {
    val active = mutableListOf<Boolean>()
    var clears = 0
    var destroys = 0
    fun setActive(value: Boolean) { active += value }
    fun clear(view: CompositionPort) { clears++ }
    fun destroy() { destroys++ }
}
class ExecutorPort { var stops = 0; fun shutdownNow() { stops++ } }
class DispatcherPort {
    var cancellations = 0
    val executorService = ExecutorPort()
    fun cancelAll() { cancellations++ }
}
class ConnectionPoolPort { var evictions = 0; fun evictAll() { evictions++ } }
class ImageClientPort {
    val dispatcher = DispatcherPort()
    val connectionPool = ConnectionPoolPort()
}
class MemoryCachePort { var clears = 0; fun clear() { clears++ } }
class ImageLoaderPort {
    val memoryCache: MemoryCachePort? = MemoryCachePort()
    var shutdowns = 0
    fun shutdown() { shutdowns++ }
}
