package t.mma.hooks.items.monetengine.engine

import java.io.File
import java.security.MessageDigest
import t.mma.hooks.items.monetengine.RuntimeConfig

object MonetResourceResolver {
    @JvmField var resolveCount: Int = 0
    @JvmField var loadCount: Int = 0
    private var cached: MonetBindings? = null
    fun reset() { resolveCount = 0; loadCount = 0; cached = null }
    fun sha256(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    fun fingerprint(apks: List<File>, runtimeKey: String = ""): String = sha256(apks.joinToString { it.path } + runtimeKey).take(10)
    fun load(dir: File, fingerprint: String): MonetBindings? { loadCount++; return cached?.takeIf { it.fingerprint == fingerprint } }
    fun store(dir: File, bindings: MonetBindings) { cached = bindings }
    fun resolve(apks: List<File>, fingerprint: String, evidence: (List<MonetDexCandidate>) -> List<MonetResourceDexEvidence>, progress: (MonetResolveProgress) -> Unit): MonetBindings {
        resolveCount++; RuntimeConfig.resolveStarted?.countDown(); RuntimeConfig.resolveGate?.await()
        if (RuntimeConfig.resolverFailure) throw IllegalStateException("resolver failed")
        return RuntimeConfig.resolverBindings.copy(fingerprint = fingerprint)
    }
}

object MonetDexEvidenceCollector { fun collect(bridge: Any?, candidates: List<MonetDexCandidate>): List<MonetResourceDexEvidence> = emptyList() }
