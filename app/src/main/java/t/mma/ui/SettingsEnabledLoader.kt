package t.mma.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Evaluate configuration callbacks away from composition, with one process-wide bounded lane. */
internal object SettingsEnabledLoader {
    private val evaluationMutex = Mutex()

    suspend fun load(): List<FeatureSettingsProvider> {
        currentCoroutineContext().ensureActive()
        // Capture the registry on the caller thread; never retain its lock across dispatch or callbacks.
        val snapshot = UIRegistry.get().snapshotEnabledProviders()
        val enabled = withContext(Dispatchers.IO) {
            evaluationMutex.withLock {
                val context = currentCoroutineContext()
                snapshot.evaluate { context.ensureActive() }
            }
        }
        currentCoroutineContext().ensureActive()
        // Reload may replace registrations during a synchronous read; never publish old identities.
        return snapshot.retainCurrent(enabled, UIRegistry.get().snapshotEnabledProviders())
    }
}
