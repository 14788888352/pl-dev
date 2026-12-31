package interaction

import android.content.Context
import androidx.compose.material3.Captures
import androidx.compose.runtime.Slots
import androidx.compose.ui.platform.LocalContext
import io.fastkv.FastKV
import java.io.File
import kotlin.system.exitProcess
import t.mma.hooks.items.homesidepanel.AvatarEffectOptions
import t.mma.hooks.items.homesidepanel.HomeAvatarPreferences
import t.mma.hooks.items.homesidepanel.HomeSidePanelSettings
import t.mma.hooks.items.homesidepanel.original.HomeSidePanelAvatarSettings

private var assertions = 0
private fun verify(value: Boolean, marker: String) {
    assertions++
    if (!value) { System.err.println("INTERACTION_ASSERT42: $marker"); exitProcess(42) }
}

/** Window focus and frame scheduling are explicit ports, never claimed as native input. */
private class Probe(root: File) {
    val context = Context(root, "interaction671")
    val owner = Owner()
    val content = Content(owner)
    val host = Host(content)
    val drawer = Drawer(host)
    val session = Session(drawer)
    val activity = Activity()
    val runtime = FocusRuntime(mutableMapOf(activity to session))
    val route = BackRoute()
    val home get() = HomeSidePanelSettings.preferences(context) as FastKV
    val legacy get() = HomeAvatarPreferences.legacyPreferences(context) as FastKV
    var hostFocus = true
    var popupVisible = false
    var renders = 0
    var droppedFrames = 0
    var refreshQueued = false
    var refreshes = 0
    val runtimeListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (HomeAvatarPreferences.isPreferenceKey(key)) refreshQueued = true
    }
    init { LocalContext.current = context; pump() }
    fun focus(active: Boolean) {
        hostFocus = active
        runtime.windowFocus(HookParam(activity, arrayOf(active)))
    }
    fun pump() {
        repeat(4) {
            if (!Slots.invalidated) return@repeat
            if (owner.lifecycleRegistry.currentState != Lifecycle.State.RESUMED) { droppedFrames++; return@repeat }
            Slots.invalidated = false
            Captures.begin()
            if (route._uiState.value.route == HomeSidePanelRoute.PanelSettings) {
                HomeSidePanelAvatarSettings()
                val oldPopup = popupVisible
                popupVisible = Captures.expanded
                if (popupVisible && !oldPopup && Captures.properties.focusable) focus(false)
                if (!popupVisible && oldPopup && !hostFocus) focus(true)
            } else {
                Slots.dispose()
                Slots.invalidated = false
                popupVisible = false
            }
            renders++
        }
        if (refreshQueued) { refreshQueued = false; refreshes++ }
    }
    fun open() { Captures.open(); pump() }
    fun dismiss() {
        if (Captures.properties.dismissOnClickOutside) Captures.dismiss()
        pump()
    }
    fun select(index: Int) { Captures.options[index](); pump() }
    fun mode() = HomeAvatarPreferences.read(context).mode
    fun dispose() { Slots.dispose(); popupVisible = false }
}

fun main(args: Array<String>) {
    val probe = Probe(File(args.single()).apply { mkdirs() })
    verify(probe.home.writes == 0 && probe.legacy.writes == 0, "READ_NEVER_WRITES")
    verify(probe.home.listeners.size == 1 && probe.legacy.listeners.size == 1, "ONE_SETTINGS_LISTENER")
    val beforeOpenRenders = probe.renders
    probe.open()
    // Failure means a focusable popup actually drove the production hook and setActive chain
    // to CREATED in this executable model. This is not merely a property/grep assertion.
    if (probe.owner.lifecycleRegistry.currentState != Lifecycle.State.RESUMED) {
        Captures.dismiss(); probe.pump()
        println("FOCUS_STALL owner=${probe.owner.lifecycleRegistry.currentState} popup=${probe.popupVisible} " +
            "hostFocus=${probe.hostFocus} pausedFrames=${probe.droppedFrames} renders=${probe.renders}")
    }
    verify(probe.popupVisible && probe.hostFocus &&
        probe.owner.lifecycleRegistry.currentState == Lifecycle.State.RESUMED && probe.renders > beforeOpenRenders,
        "MENU_OPEN_FOCUS_PROGRESS")
    verify(Captures.options.size == 5, "FIVE_MODE_CALLBACKS")
    probe.dismiss()
    verify(!probe.popupVisible && probe.hostFocus, "OUTSIDE_DISMISS_PROGRESS")

    probe.home.registerOnSharedPreferenceChangeListener(probe.runtimeListener)
    probe.legacy.registerOnSharedPreferenceChangeListener(probe.runtimeListener)
    val modes = listOf("off", "flow", "lightning", "breathing", "twin_orbit")
    repeat(3) {
        modes.forEachIndexed { index, mode ->
            probe.open()
            verify(probe.popupVisible && Captures.options.size == 5, "REOPEN_HAS_FIVE_OPTIONS")
            Slots.events.clear()
            val oldRefreshes = probe.refreshes
            probe.select(index)
            verify(!probe.popupVisible && probe.hostFocus, "SELECTION_DISMISS_PROGRESS")
            verify(probe.mode() == mode, "SELECTED_MODE_IS_PERSISTED")
            val closed = Slots.events.indexOf("state:false")
            val write = Slots.events.indexOfFirst { it.startsWith("prefs:") }
            verify(closed >= 0 && write > closed, "CLOSE_BEFORE_SYNCHRONOUS_PREFS")
            verify(probe.refreshes == oldRefreshes + 1, "SYNC_NOTIFICATIONS_COALESCE")
        }
    }

    // Real preferences -> real DisposableEffect listener -> captured current selection.
    probe.home.edit().putString(HomeAvatarPreferences.KEY_MODE, "breathing").apply()
    probe.pump()
    verify(Captures.texts.any { it.endsWith(": resource:${t.mma.R.string.home_side_panel_avatar_mode_breathing}") },
        "EXTERNAL_PREFS_UPDATE_SELECTION")
    verify(Captures.sliders.size == 3, "THREE_ENABLED_SLIDERS")
    val expectedRanges = listOf(0.5f..1.8f, 300f..5000f, 0f..96f)
    val destinations = listOf(1.65f, 789f, 41f)
    expectedRanges.forEachIndexed { index, range ->
        verify(Captures.sliders[index].range == range, "SLIDER_RANGE_$index")
        val beforeWrites = probe.home.writes + probe.legacy.writes
        repeat(30) { step ->
            Captures.sliders[index].change(range.start + (destinations[index] - range.start) * (step + 1) / 30f)
            probe.pump()
        }
        verify(probe.home.writes + probe.legacy.writes == beforeWrites, "SLIDER_DRAG_DEFERS_PERSISTENCE")
        Captures.sliders[index].finish(); probe.pump()
        verify(probe.home.writes + probe.legacy.writes > beforeWrites, "SLIDER_FINISH_PERSISTS")
        verify(kotlin.math.abs(Captures.sliders[index].value - destinations[index]) < 0.001f,
            "SLIDER_FINISH_VALUE_$index")
    }
    val appearance = HomeAvatarPreferences.read(probe.context)
    verify(appearance.sizeScale == 1.65f && appearance.periodMs == 789 && appearance.homeOffsetDp == 41f,
        "THREE_UI_CALLBACK_VALUES")

    // Existing host Back leaves PanelSettings. Disposing its composition must remove the popup
    // and both settings listeners. No new activity/back-dispatcher owner is introduced.
    probe.open()
    verify(probe.route.consumeSettingsBack(), "HOST_BACK_CONSUMED")
    Slots.invalidated = true; probe.pump()
    verify(!probe.popupVisible, "BACK_DISPOSES_POPUP")
    verify(probe.home.listeners == setOf(probe.runtimeListener) && probe.legacy.listeners == setOf(probe.runtimeListener),
        "DISPOSE_UNREGISTERS_BOTH_LISTENERS")
    probe.route.setRoute(HomeSidePanelRoute.PanelSettings)
    Slots.invalidated = true; probe.pump()
    probe.open(); probe.dismiss()
    verify(!probe.popupVisible && probe.home.listeners.size == 2 && probe.legacy.listeners.size == 2,
        "REMOUNT_NO_STALE_POPUP_OR_LISTENERS")
    repeat(12) { probe.open(); probe.dismiss(); verify(!probe.popupVisible, "REPEATED_OPEN_DISMISS") }

    val rendered = probe.renders
    probe.focus(false)
    Slots.invalidated = true; probe.pump()
    verify(probe.owner.lifecycleRegistry.currentState == Lifecycle.State.CREATED && probe.renders == rendered,
        "REAL_BACKGROUND_GATE_STILL_PAUSES")
    probe.focus(true); probe.pump()
    verify(probe.owner.lifecycleRegistry.currentState == Lifecycle.State.RESUMED && probe.renders > rendered,
        "RETURN_TO_HOST_RESUMES")
    probe.open(); probe.dispose()
    verify(!probe.popupVisible, "CLOSE_WHILE_MENU_OPEN_CLEANS_POPUP")
    verify(probe.home.listeners == setOf(probe.runtimeListener) && probe.legacy.listeners == setOf(probe.runtimeListener),
        "FINAL_LISTENER_CLEANUP")
    println("PASS AVATAR_SETTINGS_INTERACTION assertions=$assertions modes=5 selections=15 sliderMoves=90 cycles=12 " +
        "renders=${probe.renders} explicitFocusHandoffModel=true nativeFocusInput=false")
}
