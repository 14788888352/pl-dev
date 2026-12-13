package legacy

import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.UIRegistry

/** Compiled and run without a coroutine JAR: old registry-only clients stay source compatible. */
private class Provider(private val id: String) : FeatureSettingsProvider {
    override fun featureId() = id
    override fun title() = id
    override fun subtitle() = ""
}

fun main() {
    val registry = UIRegistry.get()
    registry.clear()
    val old = Provider("same")
    val current = Provider("same")
    registry.registerProvider(null)
    registry.unregisterProvider(null)
    registry.registerProvider(old) { false }
    registry.registerProvider(current) { true }
    registry.registerProvider(Provider("error")) { error("ordinary failure") }
    registry.registerProvider(Provider("missing"))
    check(registry.getAllProviders().size == 3)
    check(registry.getEnabledProviders() == listOf(current))
    registry.unregisterProvider("same")
    check(registry.getEnabledProviders().isEmpty())
    registry.clear()
    check(registry.getAllProviders().isEmpty())
    println("PASS legacy registry API compiles/runs with only Kotlin stdlib (no coroutine runtime)")
}
