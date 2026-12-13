package t.mma.ui

import java.util.Collections
import java.util.concurrent.CancellationException

object UIRegistry {
    private data class Registration(val id: String, val provider: FeatureSettingsProvider)
    private val lock = Any()
    private val providers = ArrayList<Registration>()
    private val enabledChecks = HashMap<String, () -> Boolean>()
    private var revision = 0L

    @JvmStatic
    fun get(): UIRegistry = this

    fun registerProvider(provider: FeatureSettingsProvider?, enabledCheck: (() -> Boolean)? = null) {
        if (provider == null) return
        // Provider methods, like enabled callbacks, are external code: keep them outside the lock.
        val id = provider.featureId()
        synchronized(lock) {
            providers.removeAll { it.id == id }
            providers.add(Registration(id, provider))
            if (enabledCheck == null) enabledChecks.remove(id) else enabledChecks[id] = enabledCheck
            revision++
        }
    }

    fun unregisterProvider(featureId: String?) {
        if (featureId == null) return
        synchronized(lock) {
            val removed = providers.removeAll { it.id == featureId }
            val removedCheck = enabledChecks.remove(featureId) != null
            if (removed || removedCheck) revision++
        }
    }

    fun getAllProviders(): List<FeatureSettingsProvider> = synchronized(lock) {
        Collections.unmodifiableList(providers.map { it.provider })
    }

    fun getEnabledProviders(): List<FeatureSettingsProvider> = getEnabledProviders { }

    internal fun getEnabledProviders(checkActive: () -> Unit): List<FeatureSettingsProvider> =
        snapshotEnabledProviders().evaluate(checkActive)

    internal class EnabledSnapshot internal constructor(
        val revision: Long,
        private val entries: List<EnabledEntry>
    ) {
        fun evaluate(checkActive: () -> Unit): List<FeatureSettingsProvider> {
            val enabled = ArrayList<FeatureSettingsProvider>()
            val seen = HashSet<String>()
            for (entry in entries) {
                checkActive()
                if (!seen.add(entry.id)) continue
                val active = try {
                    entry.check?.invoke() ?: false
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    false
                }
                // A synchronous storage read may finish after cancellation; never publish its result.
                checkActive()
                if (active) enabled.add(entry.provider)
            }
            checkActive()
            return enabled
        }

        fun retainCurrent(
            enabled: List<FeatureSettingsProvider>,
            current: EnabledSnapshot
        ): List<FeatureSettingsProvider> {
            if (revision == current.revision) return enabled
            val registrations = current.entries.associateBy { it.id }
            val retained = java.util.IdentityHashMap<FeatureSettingsProvider, Boolean>()
            for (entry in entries) {
                val latest = registrations[entry.id] ?: continue
                if (latest.registration === entry.registration) {
                    retained[entry.provider] = true
                }
            }
            return enabled.filter { retained.containsKey(it) }
        }
    }

    internal class EnabledEntry(
        val id: String,
        val provider: FeatureSettingsProvider,
        val check: (() -> Boolean)?,
        val registration: Any
    )

    internal fun snapshotEnabledProviders(): EnabledSnapshot = synchronized(lock) {
        EnabledSnapshot(revision, providers.map { EnabledEntry(it.id, it.provider, enabledChecks[it.id], it) })
    }

    fun clear() {
        synchronized(lock) {
            providers.clear()
            enabledChecks.clear()
            revision++
        }
    }
}
