package t.mma.hooks.items.homesidepanel
import t.mma.hooks.core.FeatureContext

private var checks = 0
private class FeatureBehaviorFailure(val scenario: String, message: String): AssertionError(message)
private fun verify(value: Boolean, scenario: String, message: String) { checks++; if (!value) throw FeatureBehaviorFailure(scenario, message) }
private fun field(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name).also { it.isAccessible = true }.get(owner)
private fun toggle(value: Boolean) { Probe.prefs.edit().putBoolean("enable", value).apply() }
private fun feature() = HomeSidePanelFeature().also { it.installForTest(FeatureContext(Probe.activity)) }
private fun live(feature: HomeSidePanelFeature) = field(feature, "runningResources") != null && field(feature, "runtime") != null && Probe.runtimes.lastOrNull()?.destroys == 0

private fun normal() {
    Probe.reset()
    val owner = feature()
    verify(Probe.runtimes.isEmpty() && Probe.prefs.listeners.size == 1, "off-listener", "off install must register the switch owner with zero Runtime")
    verify(owner.registered?.featureId() == "home_side_panel", "provider", "complete Feature provider must register")
    toggle(true)
    val first = Probe.runtimes.single()
    verify(live(owner) && first.attached == 1, "warm-start", "off -> on must install and attach Runtime")
    verify(Probe.lifecycle.listeners.size == 1 && Probe.chat.listeners.size == 1, "subscriptions", "optional events must subscribe once")
    val savedListener = Probe.prefs.listeners.single()
    val savedLife = Probe.lifecycle.listeners.single()
    savedLife.callback(Any()); Probe.chat.listeners.single().callback(Any())
    verify(first.activityEvents == 1 && first.chatEvents == 1, "events", "subscriptions must forward to their owned Runtime")
    savedListener.onSharedPreferenceChanged(Probe.prefs, null)
    verify(Probe.runtimes.size == 1, "single-start", "unchanged enabled notification must preserve Runtime owner")
    toggle(false)
    verify(first.destroys == 1 && Probe.nativeCloses == 1 && Probe.lifecycle.listeners.isEmpty() && Probe.chat.listeners.isEmpty(), "disable-release", "disable must release all owned resources once")
    toggle(true)
    verify(Probe.runtimes.size == 2 && live(owner), "re-enable", "second on must create a new owner")
    owner.destroyForTest(); owner.destroyForTest()
    verify(Probe.runtimes.all { it.destroys == 1 } && Probe.nativeCloses == 2 && Probe.prefs.listeners.isEmpty(), "destroy-release", "destroy must release only once and unregister switch listener")
    savedListener.onSharedPreferenceChanged(Probe.prefs, null)
    savedLife.callback(Any())
    verify(first.activityEvents == 1, "late-api-callback", "late optional callback must observe the retired Runtime active gate")
    verify(Probe.runtimes.size == 2 && savedLife.closes == 1, "late-listener", "retired preference listener must reject reentry")
    println("PASS complete Feature off/on, event forwarding, single owner, off/on, unregister and idempotent cleanup")
}

private fun mandatoryFailure() {
    for (throwing in listOf(false, true)) {
        Probe.reset(true); Probe.runtimeFalse = !throwing; Probe.failure = if (throwing) "runtime" else null
        val owner = feature()
        verify(!live(owner) && Probe.runtimes.single().destroys == 1, "mandatory-failure", "failed mandatory Runtime must be fully released")
        verify(Probe.nativeCloses == 0 && Probe.lifecycle.listeners.isEmpty(), "mandatory-stop", "mandatory failure must stop dependent installation")
        owner.destroyForTest()
    }
    println("PASS mandatory Runtime false/throw cleanup remains fail-closed")
}

private fun mandatoryReplacement() {
    for (throwing in listOf(false, true)) {
        Probe.reset()
        val owner = feature()
        Probe.runtimeFalse = !throwing
        Probe.failure = if (throwing) "runtime" else null
        Probe.stageActions["runtime"] = {
            toggle(false)
            Probe.runtimeFalse = false
            Probe.failure = null
            toggle(true)
        }
        toggle(true)
        val scenario = if (throwing) "owner-throw" else "owner-false"
        verify(Probe.runtimes.size == 2 && live(owner), scenario, "retired install result must preserve the replacement Runtime")
        verify(Probe.runtimes[0].destroys == 1 && Probe.runtimes[1].destroys == 0, "$scenario-release", "only the retired Runtime may be released")
        verify(Probe.nativeCreates == 1 && Probe.nativeCloses == 0 && Probe.lifecycle.listeners.size == 1 && Probe.chat.listeners.size == 1, "$scenario-subscriptions", "replacement owns its optional resources")
        if (throwing) verify(Probe.errors.any { it === Probe.sentinel }, "$scenario-throwable", "retired failure must retain its Throwable")
        owner.destroyForTest()
        verify(Probe.runtimes.all { it.destroys == 1 } && Probe.nativeCloses == Probe.nativeCreates && Probe.prefs.listeners.isEmpty(), "$scenario-final", "replacement and retired owners each release once")
    }
    println("PASS synchronous mandatory false/throw after replacement preserves the new owner")
}

private fun reentrantDisable() {
    for (stage in listOf("quick", "native", "lifecycle", "chat", "current")) {
        Probe.reset()
        val owner = feature()
        Probe.stageActions[stage] = { toggle(false) }
        toggle(true)
        verify(!live(owner) && Probe.runtimes.all { it.destroys == 1 }, "reentrant-ui-$stage", "synchronous optional $stage disable must leave no live Runtime")
        verify(Probe.lifecycle.listeners.isEmpty() && Probe.chat.listeners.isEmpty(), "reentrant-subscription-$stage", "registration after closed scope must unsubscribe immediately")
        verify(Probe.nativeCloses == Probe.nativeCreates, "reentrant-native-$stage", "a native owner returned after synchronous disable must close immediately")
        verify(Probe.prefs.getBoolean("enable", true) == false && Probe.prefs.listeners.size == 1, "reentrant-pref-$stage", "disable must retain switch owner only")
        val previous = Probe.runtimes.size
        toggle(true)
        verify(live(owner) && Probe.runtimes.size == previous + 1, "reentrant-recovery-$stage", "later user enable must work after reentrant cleanup")
        owner.destroyForTest()
        verify(Probe.runtimes.all { it.destroys == 1 } && Probe.prefs.listeners.isEmpty() && Probe.nativeCloses == Probe.nativeCreates, "reentrant-cleanup-$stage", "reentrant owner must remain single-release")
    }
    println("PASS synchronous optional-install disable, late registration cleanup and subsequent user enable")
}

private fun optionalFailures(legacyFailure: Boolean) {
    for (cold in listOf(false, true)) for (stage in listOf("quick", "native", "lifecycle", "chat", "current")) {
        Probe.reset(cold); Probe.failure = stage
        val owner = feature()
        if (!cold) toggle(true)
        if (legacyFailure) {
            verify(!live(owner), "legacy-$stage", "baseline optional failure should demonstrate whole-UI teardown")
            verify(Probe.runtimes.all { it.destroys == 1 }, "legacy-release-$stage", "baseline tear-down must release constructed Runtime")
            verify(Probe.errors.any { it === Probe.sentinel }, "legacy-throwable-$stage", "baseline must report original Throwable")
            println("REPRO cold=$cold optional=$stage created=${Probe.runtimes.size} destroyed=${Probe.runtimes.sumOf { it.destroys }} whole_ui_stopped=true")
        } else {
            verify(live(owner), "optional-$stage", "optional $stage failure must preserve installed pure UI")
            verify(Probe.errors.any { it === Probe.sentinel }, "throwable-$stage", "isolation must preserve original failure in logs")
            val logStage = mapOf("quick" to "quick-read", "native" to "native-data", "lifecycle" to "lifecycle-subscription", "chat" to "chat-subscription", "current" to "current-activity").getValue(stage)
            verify(Probe.messages.count { "stage=$logStage" in it } == 1, "stage-log-$stage", "each failing optional stage must emit one labeled error")
            // Later optional stages must still be attempted when an earlier service fails.
            if (stage != "current") verify("current" in Probe.trace, "continue-$stage", "remaining startup steps must run independently")
        }
        val beforeRetry = Probe.runtimes.size
        val attempts = Probe.trace.count { it == stage }
        toggle(false); toggle(true)
        verify(Probe.runtimes.size == beforeRetry + if (legacyFailure && stage == "quick") 0 else 1, "fault-retry-owner-$stage", "a second user enable must retry startup even while the optional fault persists")
        verify(Probe.trace.count { it == stage } == attempts + 1 && (legacyFailure || live(owner)), "fault-retry-stage-$stage", "each user enable retries the optional stage once without a scheduled loop")
        val prior = Probe.runtimes.size
        Probe.failure = null; toggle(false); toggle(true)
        verify(live(owner) && Probe.runtimes.size == prior + 1, "retry-$stage", "off/on after service recovery must create a working owner")
        owner.destroyForTest()
        verify(Probe.runtimes.all { it.destroys == 1 } && Probe.prefs.listeners.isEmpty() && Probe.lifecycle.listeners.isEmpty() && Probe.chat.listeners.isEmpty(), "cleanup-$stage", "failure/recovery/destroy must leave no registered owner")
    }
    println("PASS optional-service cold/warm fault matrix and switch recovery")
}

private fun legacyIsolation() {
    for ((name, code) in listOf("8.0.78" to 3180, "8.0.80" to 3221)) for (stage in listOf("quick", "native", "lifecycle", "chat", "current")) {
        Probe.reset(true); Probe.activity.packageManager.info.versionName = name; Probe.activity.packageManager.info.versionCode = code
        Probe.failure = stage
        val owner = feature()
        verify(!live(owner), "legacy-gate-$stage", "non-3220 retains its prior serial failure semantics")
        verify(Probe.runtimes.size == if (stage == "quick") 0 else 1, "legacy-order-$stage", "legacy QuickRead must still run before Runtime construction")
        verify(Probe.runtimes.all { it.destroys == 1 } && Probe.errors.any { it === Probe.sentinel }, "legacy-release-$stage", "legacy teardown retains Throwable and releases constructed Runtime")
        owner.destroyForTest()
    }
    println("PASS legacy/wrong-build startup behavior is isolated from 3220 changes")
}

fun main(args: Array<String>) {
    try {
        val legacyFailure = "legacy-failure" in args
        normal(); mandatoryFailure(); optionalFailures(legacyFailure); reentrantDisable(); legacyIsolation()
        if (!legacyFailure) mandatoryReplacement()
        println("PASS complete Feature startup checks=$checks")
    } catch (failure: FeatureBehaviorFailure) {
        println("FEATURE_BEHAVIOR_ASSERT:${failure.scenario}")
        failure.printStackTrace()
        kotlin.system.exitProcess(42)
    }
}
