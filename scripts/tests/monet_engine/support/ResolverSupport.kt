package t.mma.hooks.items.monetengine.engine

import t.mma.hooks.items.monetengine.engine.MonetBindings
import t.mma.hooks.items.monetengine.engine.MonetDexCandidate
import t.mma.hooks.items.monetengine.engine.MonetResolveProgress
import t.mma.hooks.items.monetengine.engine.MonetResourceDexEvidence
import java.io.File
import java.security.MessageDigest

object MonetResourceResolver {
    fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    fun fingerprint(apks: List<File>, runtimeKey: String = ""): String = sha256(apks.joinToString() + runtimeKey)
    fun load(dir: File, fingerprint: String): MonetBindings? = null
    fun store(dir: File, bindings: MonetBindings) = Unit
    fun resolve(
        apks: List<File>, fingerprint: String,
        evidence: (List<MonetDexCandidate>) -> List<MonetResourceDexEvidence>,
        progress: (MonetResolveProgress) -> Unit,
    ): MonetBindings = error("Resolver should not run in these deterministic unit tests")
}

object MonetDexEvidenceCollector {
    fun collect(bridge: Any?, candidates: List<MonetDexCandidate>): List<MonetResourceDexEvidence> = emptyList()
}
