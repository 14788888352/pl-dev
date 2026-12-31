package t.mma.hooks.items.homesidepanel

import android.os.Handler
import android.view.View
import android.widget.RelativeLayout
import android.widget.TextView
import com.tencent.mm.ui.LauncherUI
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.hooks.items.backgroundbeauty.BackgroundBeautySettings as Legacy
import t.mma.preferences.HchatStorage
import t.mma.utils.KavaReflector

private var checks = 0
private fun checkAvatar(condition: Boolean, message: String) {
    checks++
    if (!condition) throw AssertionError(message)
}
private fun home() = HchatStorage.preferences(android.content.Context(), HomeSidePanelSettings.PREFS_NAME)
private fun legacyPrefs() = HchatStorage.preferences(android.content.Context(), Legacy.PREFS_NAME)
private fun freshPreferences() {
    home().values.clear()
    legacyPrefs().values.clear()
    home().edit().putBoolean(HomeSidePanelSettings.KEY_ENABLE, true).apply()
}
private fun owner(activity: LauncherUI): HomeSidePanelRuntime {
    WeChatApis.current = activity
    return HomeSidePanelRuntime(FeatureContext(activity)).also {
        checkAvatar(it.install(), "avatar probe installs real Runtime")
        Handler.drain()
    }
}
private fun refreshAvatar(activity: LauncherUI) {
    activity.window.decorView.viewTreeObserver.layout()
    Handler.drain()
}
private fun header(activity: LauncherUI) = requireNotNull(activity.toolbar.findViewWithTag<View>("hchat_home_avatar_header"))
private fun effect(runtime: HomeSidePanelRuntime, activity: LauncherUI): AvatarHeaderEffect? {
    val sessions = KavaReflector.readField(runtime, "sessions") as Map<*, *>
    return sessions[activity]?.let { KavaReflector.readField(it, "avatarEffect") as? AvatarHeaderEffect }
}
private fun closeOwner(runtime: HomeSidePanelRuntime) {
    runtime.destroy()
    Handler.drain()
    View.frame()
    Handler.drain()
    checkAvatar(home().listeners.isEmpty() && legacyPrefs().listeners.isEmpty() && HookRegistry.get().entries.isEmpty(),
        "avatar probe releases both preference listeners and hooks")
}

private fun geometry() {
    freshPreferences()
    val activity = LauncherUI()
    val runtime = owner(activity)
    val root = header(activity)
    fun layout() = root.layoutParams as RelativeLayout.LayoutParams
    checkAvatar(layout().marginStart == 0 && layout().width == 280 && root.visibility == View.VISIBLE,
        "zero offset keeps real original header at leading edge with 280px maximum")
    val buttons = View(activity).apply { id = 3; left = 244; width = 90 }
    activity.toolbar.addView(buttons)
    home().edit().putFloat(HomeAvatarPreferences.KEY_HOME_OFFSET, 96f).apply()
    Handler.drain()
    checkAvatar(layout().marginStart == 96 && layout().width == 140,
        "live offset preference sizes actual header before right buttons and 8px gap")
    buttons.left = 100
    refreshAvatar(activity)
    checkAvatar(layout().marginStart == 40 && layout().width == 52 && root.visibility == View.VISIBLE,
        "narrow toolbar shrinks requested offset and preserves minimum avatar width")
    buttons.left = 40
    refreshAvatar(activity)
    checkAvatar(layout().marginStart == 0 && layout().width == 32 && root.visibility == View.INVISIBLE,
        "extremely narrow toolbar hides undersized header without crossing buttons")
    buttons.visibility = View.GONE
    activity.toolbar.width = 80
    home().edit().putFloat(HomeAvatarPreferences.KEY_HOME_OFFSET, 0f).apply()
    Handler.drain()
    checkAvatar(layout().marginStart == 0 && layout().width == 66 && root.visibility == View.VISIBLE,
        "hidden buttons use real host width minus fallback trailing gap")
    closeOwner(runtime)

    for (density in listOf(0.75f, 1.5f, 2f, 3.5f)) {
        freshPreferences()
        val scaled = LauncherUI()
        scaled.resources.displayMetrics.density = density
        fun px(dp: Int) = (dp * density).toInt()
        scaled.toolbar.width = px(420)
        scaled.toolbar.height = px(60)
        val rightButtons = View(scaled).apply { id = 3; left = px(300); width = px(100) }
        scaled.toolbar.addView(rightButtons)
        home().edit().putFloat(HomeAvatarPreferences.KEY_HOME_OFFSET, 96f).apply()
        val scaledRuntime = owner(scaled)
        val params = header(scaled).layoutParams as RelativeLayout.LayoutParams
        checkAvatar(params.marginStart == px(96) && params.width == px(300) - px(8) - px(96),
            "density=$density applies actual dp offset and right-button margin once")
        checkAvatar(params.marginStart + params.width <= rightButtons.left - px(8),
            "density=$density header never overlays right buttons")
        closeOwner(scaledRuntime)
    }
}

private fun largeEffectGeometry() {
    var layouts = 0
    // These independent paint extents come from each actual draw path's outermost
    // stroke/star/branch; the Runtime and geometry helper are never copied here.
    val halos = mapOf("flow" to 3.5f, "breathing" to 5f, "twin_orbit" to 6.2f, "lightning" to 7.525f)
    for (density in listOf(0.75f, 1f, 1.5f, 2f, 3.5f)) {
        for ((mode, halo) in halos) {
            for (size in listOf(0.5f, 1f, 1.8f)) {
                freshPreferences()
                home().edit().putString(HomeAvatarPreferences.KEY_MODE, mode)
                    .putFloat(HomeAvatarPreferences.KEY_SIZE, size)
                    .putFloat(HomeAvatarPreferences.KEY_HOME_OFFSET, 96f).apply()
                legacyPrefs().edit().putFloat(Legacy.KEY_AVATAR_WIDTH, 4f).apply()
                val activity = LauncherUI()
                activity.resources.displayMetrics.density = density
                fun px(dp: Int) = (dp * density).toInt()
                activity.toolbar.width = px(240)
                activity.toolbar.height = px(56)
                val buttons = View(activity).apply { id = 3; left = px(100); width = px(100) }
                activity.toolbar.addView(buttons)
                val runtime = owner(activity)
                val root = header(activity)
                for (height in listOf(32, 56, 100)) {
                    activity.toolbar.height = px(height)
                    for (offset in listOf(0f, 96f)) {
                        home().edit().putFloat(HomeAvatarPreferences.KEY_HOME_OFFSET, offset).apply()
                        Handler.drain()
                        for (buttonLeftDp in listOf(100, 75, 60, 52, 40)) {
                            buttons.left = px(buttonLeftDp)
                            refreshAvatar(activity)
                            val params = root.layoutParams as RelativeLayout.LayoutParams
                            val right = buttons.left - px(8)
                            checkAvatar(params.marginStart >= 0 && params.width >= 0 && params.marginStart + params.width <= right,
                                "large mode=$mode size=$size density=$density width=$buttonLeftDp keeps header box before buttons")
                            val target = requireNotNull(root.findViewWithTag<View>("hchat_home_avatar_effect"))
                            if (root.visibility == View.VISIBLE && height >= 56) {
                                checkAvatar(target.foreground != null,
                                    "fitting visible home avatar must run selected effect rather than silently suppressing every mode")
                            }
                            if (height == 32 && mode in listOf("twin_orbit", "lightning")) {
                                checkAvatar(target.foreground == null,
                                    "too-short host stops effect below minimum scale while preserving avatar layout")
                            }
                            if (root.visibility == View.VISIBLE && target.foreground != null) {
                                val actual = requireNotNull(effect(runtime, activity)?.last).size
                                val radius = (18f * actual + halo) * density
                                val centerX = params.marginStart + 32f * density
                                val centerY = activity.toolbar.height / 2f
                                checkAvatar(actual in 0.5f..size,
                                    "effective home effect scale is positive and never exceeds requested preference")
                                checkAvatar(centerX - radius >= 0f && centerX + radius <= right && centerY - radius >= 0f &&
                                    centerY + radius <= activity.toolbar.height,
                                    "home effect must fit all four native host edges mode=$mode requested=$size actual=$actual density=$density height=$height offset=$offset")
                            } else checkAvatar(root.visibility == View.INVISIBLE || target.foreground == null,
                                "insufficient effect space hides header or stops only foreground without changing avatar")
                            checkAvatar(home().getFloat(HomeAvatarPreferences.KEY_SIZE, -1f) == size,
                                "home-only effective fitting preserves full requested panel preference")
                            checkAvatar(activity.toolbar.height == px(height), "home effect fitting preserves native toolbar height")
                            layouts++
                        }
                    }
                }
                val sessions = KavaReflector.readField(runtime, "sessions") as Map<*, *>
                val session = requireNotNull(sessions[activity])
                val cached = KavaReflector.readField(session, "avatarAppearance")
                repeat(20) { refreshAvatar(activity) }
                checkAvatar(KavaReflector.readField(session, "avatarAppearance") === cached,
                    "global layout reuses exact appearance instance without preference model allocations")
                closeOwner(runtime)
            }
        }
    }
    println("PASS real Runtime four-mode large-effect four-edge geometry layouts=$layouts")
}

private fun preferences() {
    freshPreferences()
    home().edit().putBoolean(HomeSidePanelSettings.KEY_SHOW_PROFILE, false).apply()
    legacyPrefs().edit().putBoolean(Legacy.KEY_AVATAR_EFFECT, true)
        .putBoolean(Legacy.KEY_AVATAR_LIGHTNING, true)
        .putString(Legacy.KEY_AVATAR_COLOR, "#111111,#222222,#333333")
        .putInt(Legacy.KEY_AVATAR_SPEED, 1700).putFloat(Legacy.KEY_AVATAR_WIDTH, 2.3f).apply()
    val activity = LauncherUI()
    activity.toolbar.addView(TextView(activity).apply { id = 2; text = "微信" })
    val runtime = owner(activity)
    val draw = requireNotNull(effect(runtime, activity))
    checkAvatar(draw.last?.mode == AvatarEffectOptions.MODE_LIGHTNING && draw.last?.period == 1700 && draw.last?.size == 1f,
        "missing new mode inherits lightning priority and legacy period in actual Runtime")
    checkAvatar(draw.last?.width == 2.3f && draw.last?.color == "#111111,#222222,#333333",
        "actual Runtime preserves legacy stroke and color")
    home().edit().putString(HomeAvatarPreferences.KEY_MODE, AvatarEffectOptions.MODE_BREATHING)
        .putFloat(HomeAvatarPreferences.KEY_SIZE, 1.6f).putInt(HomeAvatarPreferences.KEY_PERIOD, 800).apply()
    Handler.drain()
    checkAvatar(draw.last?.mode == AvatarEffectOptions.MODE_BREATHING && draw.last?.size == 1.6f && draw.last?.period == 800,
        "home preference listener forwards new mode size period to explicit effect boundary")
    home().edit().putString(HomeAvatarPreferences.KEY_MODE, AvatarEffectOptions.MODE_TWIN_ORBIT).apply()
    Handler.drain()
    checkAvatar(draw.last?.mode == AvatarEffectOptions.MODE_TWIN_ORBIT && draw.last?.electric == false,
        "twin orbit dispatch reaches real Runtime new overload")
    legacyPrefs().edit().putString(Legacy.KEY_AVATAR_COLOR, "#444444,#555555,#666666").apply()
    Handler.drain()
    checkAvatar(draw.last?.color == "#444444,#555555,#666666", "legacy preference listener refreshes shared appearance color")
    val stopped = draw.stops
    home().edit().putString(HomeAvatarPreferences.KEY_MODE, HomeAvatarPreferences.MODE_OFF).apply()
    Handler.drain()
    checkAvatar(draw.stops > stopped && activity.toolbar.foreground == null,
        "explicit off stops real Runtime foreground despite enabled legacy effect")
    home().edit().putString(HomeAvatarPreferences.KEY_MODE, AvatarEffectOptions.MODE_FLOW).apply()
    Handler.drain()
    checkAvatar(activity.toolbar.foreground === draw && draw.last?.mode == AvatarEffectOptions.MODE_FLOW,
        "home preference listener re-enables an explicitly selected mode")
    runtime.onActivityEvent(t.mma.hooks.api.ui.WeChatLifecycleApi.ActivityEvent(activity, "pause"))
    Handler.drain()
    val afterPause = draw.stops
    home().edit().putString(HomeAvatarPreferences.KEY_MODE, AvatarEffectOptions.MODE_TWIN_ORBIT).apply()
    Handler.drain()
    checkAvatar(draw.stops >= afterPause && activity.toolbar.foreground == null,
        "configuration callback while paused keeps actual Runtime effect stopped")
    closeOwner(runtime)
}

private fun legacyBehavior() {
    android.content.pm.PackageManager.info.versionName = "8.0.78"
    android.content.pm.PackageManager.info.versionCode = 3180
    freshPreferences()
    home().edit().putString(HomeAvatarPreferences.KEY_MODE, HomeAvatarPreferences.MODE_OFF)
        .putFloat(HomeAvatarPreferences.KEY_SIZE, 1.8f).putInt(HomeAvatarPreferences.KEY_PERIOD, 300)
        .putFloat(HomeAvatarPreferences.KEY_HOME_OFFSET, 96f).apply()
    legacyPrefs().edit().putBoolean(Legacy.KEY_AVATAR_EFFECT, true).putBoolean(Legacy.KEY_AVATAR_LIGHTNING, true)
        .putInt(Legacy.KEY_AVATAR_SPEED, 1700).putFloat(Legacy.KEY_AVATAR_WIDTH, 2.3f).apply()
    val activity = LauncherUI()
    val runtime = owner(activity)
    val draw = requireNotNull(effect(runtime, activity))
    checkAvatar(draw.last?.mode == null && draw.last?.size == 1f && draw.last?.period == 1700 && draw.last?.electric == true,
        "legacy Runtime keeps old overload and ignores new mode size period")
    // The legacy nickname is populated after its first size pass. Compare stable layouts.
    refreshAvatar(activity)
    val params = header(activity).layoutParams as RelativeLayout.LayoutParams
    val position = params.marginStart to params.width
    home().edit().putFloat(HomeAvatarPreferences.KEY_HOME_OFFSET, 0f)
        .putString(HomeAvatarPreferences.KEY_MODE, AvatarEffectOptions.MODE_TWIN_ORBIT).apply()
    Handler.drain()
    checkAvatar(position == (params.marginStart to params.width) && draw.last?.mode == null,
        "legacy Runtime keeps old geometry and effect selection after new preference callbacks")
    closeOwner(runtime)
}

fun main(args: Array<String>) {
    try {
        if (args.singleOrNull() == "legacy") legacyBehavior() else { largeEffectGeometry(); geometry(); preferences() }
        println("PASS real Runtime avatar preferences/geometry ${if (args.singleOrNull() == "legacy") "legacy " else ""}assertions=$checks")
    } catch (error: AssertionError) {
        System.err.println("BEHAVIOR_ASSERTION: ${error.message}")
        error.printStackTrace()
        kotlin.system.exitProcess(42)
    }
}
