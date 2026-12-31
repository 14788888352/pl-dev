package t.mma.hooks.items.homesidepanel

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import io.fastkv.FastKV
import java.io.File
import java.util.zip.ZipFile
import org.json.JSONObject
import t.mma.hooks.items.antirecall.DynamicRecallGradient
import t.mma.hooks.items.backgroundbeauty.BackgroundBeautySettings as Legacy
import t.mma.preferences.HchatStorage as Storage
import t.mma.ui.miuix.HchatConfigBackup as Backup

private var assertions = 0
private fun verify(value: Boolean, message: String) {
    assertions++
    if (!value) throw AssertionError(message)
}
private fun home(context: Context) = HomeSidePanelSettings.preferences(context)
private fun old(context: Context) = HomeAvatarPreferences.legacyPreferences(context)
private fun context(base: File, name: String) = Context(File(base, name), "com.avatar.$name")
private fun appearance(context: Context) = HomeAvatarPreferences.read(context)
private fun readOnly(context: Context): HomeAvatarAppearance {
    val home = home(context).all
    val legacy = old(context).all
    val commits = FastKV.commits
    val result = appearance(context)
    verify(home(context).all == home && old(context).all == legacy && commits == FastKV.commits,
        "reading avatar configuration must perform zero preference writes")
    return result
}

private fun defaultsAndMigration(base: File) {
    val empty = context(base, "empty")
    val result = readOnly(empty)
    verify(!result.enabled && result.mode == "off" && result.sizeScale == 1f && result.periodMs == 2400 &&
        result.homeOffsetDp == 0f && result.strokeWidth == 1.4f && result.color == DynamicRecallGradient.DEFAULT,
        "new stores retain disabled default with legacy dimensions and default color")
    verify(home(empty).all.isEmpty() && old(empty).all.isEmpty(), "default read must leave both stores empty")
    val inherited = context(base, "inherited")
    old(inherited).edit().putBoolean(Legacy.KEY_AVATAR_EFFECT, true)
        .putString(Legacy.KEY_AVATAR_COLOR, "#112233,#445566,#778899")
        .putInt(Legacy.KEY_AVATAR_SPEED, 1600).putFloat(Legacy.KEY_AVATAR_WIDTH, 2.25f).apply()
    val flow = readOnly(inherited)
    verify(flow.enabled && flow.mode == "flow" && flow.periodMs == 1600 && flow.strokeWidth == 2.25f &&
        flow.color == "#112233,#445566,#778899", "missing new keys inherit all old effect appearance")
    old(inherited).edit().putBoolean(Legacy.KEY_AVATAR_LIGHTNING, true).apply()
    verify(readOnly(inherited).mode == "lightning", "lightning wins when both old switches are enabled")
    home(inherited).edit().putString(HomeAvatarPreferences.KEY_MODE, "off").apply()
    verify(!readOnly(inherited).enabled, "explicit off wins over legacy enabled and lightning switches")
    for (mode in listOf("flow", "lightning", "breathing", "twin_orbit")) {
        home(inherited).edit().putString(HomeAvatarPreferences.KEY_MODE, mode).apply()
        verify(readOnly(inherited).mode == mode && appearance(inherited).enabled, "explicit stable mode is preserved: $mode")
    }
    home(inherited).edit().putString(HomeAvatarPreferences.KEY_MODE, "unknown-upgrade-value").apply()
    verify(readOnly(inherited).mode == "off", "unknown explicit stored mode normalizes off rather than activating old effect")
    home(inherited).edit().putString(HomeAvatarPreferences.KEY_MODE, null).apply()
    verify(readOnly(inherited).mode == "lightning", "removed mode restores legacy authority")
    home(inherited).edit().putInt(HomeAvatarPreferences.KEY_PERIOD, 930).apply()
    old(inherited).edit().putInt(Legacy.KEY_AVATAR_SPEED, 2200).apply()
    verify(readOnly(inherited).periodMs == 930, "explicit new period wins over later legacy period")
    old(inherited).edit().putString(Legacy.KEY_AVATAR_COLOR, "   ").apply()
    verify(readOnly(inherited).color == DynamicRecallGradient.DEFAULT, "blank legacy color restores default gradient")
    println("PASS real preferences defaults / missing-key inheritance / explicit-off / stable IDs / read-only migration")
}

private fun rangesAndSetters(base: File) {
    val context = context(base, "ranges")
    val home = home(context)
    val legacy = old(context)
    for ((value, expected) in listOf(-100f to 0.5f, 0.5f to 0.5f, 1f to 1f, 1.8f to 1.8f, 100f to 1.8f,
        Float.NaN to 1f, Float.POSITIVE_INFINITY to 1f, Float.NEGATIVE_INFINITY to 1f)) {
        home.edit().putFloat(HomeAvatarPreferences.KEY_SIZE, value).apply()
        verify(readOnly(context).sizeScale == expected, "stored size must clamp or reject non-finite: $value")
        HomeAvatarPreferences.setSizeScale(context, value)
        verify(home.getFloat(HomeAvatarPreferences.KEY_SIZE, -1f) == expected, "size setter stores finite clamped value: $value")
    }
    for ((value, expected) in listOf(-1f to 0f, 0f to 0f, 0.25f to 0.25f, 96f to 96f, 900f to 96f,
        Float.NaN to 0f, Float.POSITIVE_INFINITY to 0f, Float.NEGATIVE_INFINITY to 0f)) {
        home.edit().putFloat(HomeAvatarPreferences.KEY_HOME_OFFSET, value).apply()
        verify(readOnly(context).homeOffsetDp == expected, "stored home offset is bounded and finite: $value")
        HomeAvatarPreferences.setHomeOffsetDp(context, value)
        verify(home.getFloat(HomeAvatarPreferences.KEY_HOME_OFFSET, -1f) == expected, "offset setter stores valid backup value: $value")
    }
    for ((value, expected) in listOf(Int.MIN_VALUE to 300, 299 to 300, 300 to 300, 1700 to 1700, 5000 to 5000, Int.MAX_VALUE to 5000)) {
        home.edit().putInt(HomeAvatarPreferences.KEY_PERIOD, value).apply()
        verify(readOnly(context).periodMs == expected, "period read has fixed 300..5000ms bounds: $value")
        HomeAvatarPreferences.setPeriodMs(context, value)
        verify(home.getInt(HomeAvatarPreferences.KEY_PERIOD, -1) == expected && legacy.getInt(Legacy.KEY_AVATAR_SPEED, -1) == expected,
            "period setter saves same normalized value for both existing renderers: $value")
    }
    for ((value, expected) in listOf(-100f to 0.5f, 0.5f to 0.5f, 4f to 4f, 100f to 4f,
        Float.NaN to 1.4f, Float.POSITIVE_INFINITY to 1.4f, Float.NEGATIVE_INFINITY to 1.4f)) {
        legacy.edit().putFloat(Legacy.KEY_AVATAR_WIDTH, value).apply()
        verify(readOnly(context).strokeWidth == expected, "legacy stroke remains finite and bounded: $value")
        verify(AvatarEffectOptions.normalizeStroke(value) == expected, "shared production stroke normalization matches $value")
    }
    for (mode in listOf("flow", "lightning", "breathing", "twin_orbit", "off", "invalid")) {
        HomeAvatarPreferences.setMode(context, mode)
        val expected = if (mode == "invalid") "off" else mode
        verify(appearance(context).mode == expected && home.getString(HomeAvatarPreferences.KEY_MODE, null) == expected,
            "mode setter stores normalized explicit selection: $mode")
        verify(legacy.getBoolean(Legacy.KEY_AVATAR_EFFECT, false) == (mode == "flow") &&
            legacy.getBoolean(Legacy.KEY_AVATAR_LIGHTNING, false) == (mode == "lightning"),
            "mode setter keeps old two-switch renderer synchronized: $mode")
    }
    verify(AvatarEffectOptions.normalizeMode(null) == "flow" && AvatarEffectOptions.normalizeMode(null, true) == "lightning",
        "renderer options keep old electric fallback independently from explicit preference off")
    for (key in listOf(null, HomeAvatarPreferences.KEY_MODE, HomeAvatarPreferences.KEY_SIZE,
        HomeAvatarPreferences.KEY_PERIOD, HomeAvatarPreferences.KEY_HOME_OFFSET, "avatar_effect_future")) {
        verify(HomeAvatarPreferences.isPreferenceKey(key), "preference dispatcher accepts $key")
    }
    for (key in listOf("enable", "signature", "home_avatar_offset_dp_extra", "profile-url:wxid")) {
        verify(!HomeAvatarPreferences.isPreferenceKey(key), "preference dispatcher ignores unrelated $key")
    }
    println("PASS real preference read/set finite clamps and old-renderer mode/period compatibility")
}

private fun geometry() {
    val cases = listOf(
        intArrayOf(0, 292, 52, 280, 0, 280),
        intArrayOf(96, 292, 52, 280, 96, 196),
        intArrayOf(96, 92, 52, 280, 40, 52),
        intArrayOf(96, 32, 52, 280, 0, 32),
        intArrayOf(0, 0, 52, 280, 0, 0),
        intArrayOf(96, -8, 52, 280, 0, 0),
        intArrayOf(-96, 292, 52, 280, 0, 280),
        intArrayOf(96, 292, 52, -1, 96, 0),
    )
    for (case in cases) {
        val requested = case[0]; val available = case[1]; val minimum = case[2]
        val maximum = case[3]; val expectedStart = case[4]; val expectedWidth = case[5]
        val start = HomeAvatarHeaderGeometry.start(requested, available, minimum)
        val width = HomeAvatarHeaderGeometry.width(start, available, maximum)
        verify(start == expectedStart && width == expectedWidth, "pure geometry case ${case.toList()} got $start/$width")
    }
    var samples = 0
    for (density in listOf(0.75f, 1f, 1.5f, 2f, 2.75f, 3.5f)) {
        val minimum = (52 * density).toInt()
        val maximum = (280 * density).toInt()
        for (hostDp in listOf(0, 32, 52, 80, 160, 320, 420)) {
            for (buttons in listOf(false, true)) {
                val host = (hostDp * density).toInt()
                val right = if (buttons) host - (108 * density).toInt() else host - (14 * density).toInt()
                for (offsetDp in listOf(0f, 0.5f, 24f, 96f)) {
                    val requested = (offsetDp * density).toInt()
                    val left = HomeAvatarHeaderGeometry.start(requested, right, minimum)
                    val width = HomeAvatarHeaderGeometry.width(left, right, maximum)
                    verify(left >= 0 && width >= 0 && width <= maximum && left <= requested,
                        "geometry density=$density host=$hostDp buttons=$buttons offset=$offsetDp stays bounded")
                    verify(left + width <= right.coerceAtLeast(0), "geometry never overlaps right-button exclusion")
                    if (right >= minimum) verify(width >= minimum, "fitting host preserves minimum visible avatar width")
                    samples++
                }
            }
        }
    }
    println("PASS real pure header geometry cases=8 density/right-buttons/0..96dp samples=$samples")
    val expected = mapOf("off" to 52, "invalid" to 52, "flow" to 70, "breathing" to 72, "twin_orbit" to 73, "lightning" to 74)
    for ((mode, minimum) in expected) {
        verify(HomeAvatarHeaderGeometry.minimumWidth(1f, mode, 1.8f, 4f) == minimum,
            "high size/stroke minimum has fixed independent pixel expectation mode=$mode")
    }
    verify(HomeAvatarHeaderGeometry.minimumWidth(1f, null, Float.NaN, Float.POSITIVE_INFINITY) == 52,
        "missing mode uses default old minimum even with invalid optional effect values")
    for (mode in listOf("flow", "lightning", "breathing", "twin_orbit")) {
        verify(HomeAvatarHeaderGeometry.minimumWidth(1f, mode, Float.NaN, Float.NaN) ==
            HomeAvatarHeaderGeometry.minimumWidth(1f, mode, 1f, 1.4f), "minimum normalizes non-finite options mode=$mode")
        verify(HomeAvatarHeaderGeometry.minimumWidth(1f, mode, 100f, 100f) ==
            HomeAvatarHeaderGeometry.minimumWidth(1f, mode, 1.8f, 4f), "minimum clamps finite oversized options mode=$mode")
    }
    val halos = mapOf("flow" to 3.5f, "breathing" to 5f, "twin_orbit" to 6.2f, "lightning" to 7.525f)
    var largeSamples = 0
    for (density in listOf(0.75f, 1f, 1.5f, 2f, 2.75f, 3.5f)) {
        for ((mode, halo) in halos) {
            for (size in listOf(0.5f, 1f, 1.8f)) {
                val minimum = HomeAvatarHeaderGeometry.minimumWidth(density, mode, size, 4f)
                val paintRight = (32f + 18f * size + halo) * density
                verify(minimum >= paintRight && minimum >= kotlin.math.ceil(52.0 * density).toInt(),
                    "real minimum encloses maximum per-mode paint and original minimum mode=$mode size=$size density=$density")
                for (available in listOf(minimum - 1, minimum, minimum + 1, (92f * density).toInt())) {
                    val left = HomeAvatarHeaderGeometry.start((96f * density).toInt(), available, minimum)
                    val width = HomeAvatarHeaderGeometry.width(left, available, (280f * density).toInt())
                    if (available >= minimum) verify(width >= minimum && left + paintRight <= available,
                        "visible large effect fits right-button boundary at minimum and one pixel above")
                    else verify(width < minimum, "one-pixel-narrow host stays below visible threshold")
                    largeSamples++
                }
            }
        }
    }
    println("PASS real pure dynamic minimum mode/size/stroke/density fixed expectations and large-effect boundaries=$largeSamples")
    val fits = mapOf("flow" to 1.25f, "breathing" to (21f / 18f), "twin_orbit" to 1.1f,
        "lightning" to (18.475f / 18f))
    for ((mode, expectedFit) in fits) {
        val fitted = HomeAvatarHeaderGeometry.fitSize(1f, mode, 1.8f, 4f, 96, 300, 56)
        verify(kotlin.math.abs(fitted - expectedFit) < 0.00001f,
            "56dp home host has independent per-mode height cap mode=$mode actual=$fitted expected=$expectedFit")
        verify(HomeAvatarHeaderGeometry.fitSize(1f, mode, 1f, 4f, 96, 300, 56) == 1f,
            "default size remains exact one when the host has enough room mode=$mode")
        for (density in listOf(Float.NaN, Float.POSITIVE_INFINITY, 0f, -1f)) {
            verify(HomeAvatarHeaderGeometry.fitSize(density, mode, 1.8f, 4f, 96, 300, 56) == 0f,
                "invalid density disables home effect instead of returning nonfinite scale")
        }
    }
    verify(HomeAvatarHeaderGeometry.fitSize(1f, "twin_orbit", 1.8f, 4f, 96, 300, 32) == 0f &&
        HomeAvatarHeaderGeometry.fitSize(1f, "lightning", 1.8f, 4f, 96, 300, 32) == 0f,
        "minimum avatar host stops large halo when even half scale cannot fit")
    verify(HomeAvatarHeaderGeometry.fitSize(1f, "off", 1.8f, 4f, 0, 0, 0) == 1.8f,
        "off mode preserves request without introducing effect fitting")
    var fitSamples = 0
    for (density in listOf(0.75f, 1f, 1.5f, 2f, 2.75f, 3.5f)) {
        for ((mode, halo) in halos) {
            for (size in listOf(0.5f, 1f, 1.8f)) {
                for (heightDp in listOf(24, 32, 56, 100)) {
                    for (leftDp in listOf(0, 96)) {
                        for (rightDp in listOf(40, 92, 300)) {
                            val left = (leftDp * density).toInt()
                            val right = (rightDp * density).toInt()
                            val height = (heightDp * density).toInt()
                            val fitted = HomeAvatarHeaderGeometry.fitSize(density, mode, size, 4f, left, right, height)
                            verify(fitted.isFinite() && (fitted == 0f || fitted in 0.5f..size),
                                "home fitting is finite/bounded and never exceeds panel preference")
                            if (fitted > 0f) {
                                val centerX = left + 32f * density
                                val centerY = height / 2f
                                val radius = (18f * fitted + halo) * density
                                verify(centerX - radius >= 0f && centerX + radius <= right &&
                                    centerY - radius >= 0f && centerY + radius <= height,
                                    "pure home fit encloses every painted edge mode=$mode density=$density size=$size height=$heightDp left=$leftDp right=$rightDp")
                            }
                            fitSamples++
                        }
                    }
                }
            }
        }
    }
    println("PASS real pure home fitSize independent 56dp caps and four painted-edge samples=$fitSamples")
}

private fun backupRoundTrip(base: File) {
    for (mode in listOf("off", "flow", "lightning", "breathing", "twin_orbit")) {
        val source = context(base, "backup-$mode")
        val target = context(base, "restored-$mode")
        HomeAvatarPreferences.setMode(source, mode)
        HomeAvatarPreferences.setSizeScale(source, 1.65f)
        HomeAvatarPreferences.setPeriodMs(source, 1350)
        HomeAvatarPreferences.setHomeOffsetDp(source, 96f)
        home(source).edit().putBoolean(HomeSidePanelSettings.KEY_ENABLE, true)
            .putString(HomeSidePanelSettings.KEY_SIGNATURE, "原面板配置保留").apply()
        old(source).edit().putString(Legacy.KEY_AVATAR_COLOR, "#123456,#456789,#ABCDEF")
            .putFloat(Legacy.KEY_AVATAR_WIDTH, 2.1f).apply()
        Storage.runtimePreferences(source, "Hchat_avatar_test_cache").edit().putString("transient", "excluded").apply()
        verify(Storage.backupPreferenceNames(source) == setOf(HomeSidePanelSettings.PREFS_NAME, Legacy.PREFS_NAME),
            "avatar settings use only existing auto-discovered user stores")
        val expected = readOnly(source)
        val zip = File(base, "avatar-$mode.zip")
        val exported = Backup.exportToUri(source, Uri(zip))
        verify(exported.stores == 2 && exported.items == 11 && exported.resources == 0, "real archive discovers avatar and legacy settings")
        ZipFile(zip).use { archive ->
            val manifest = JSONObject(archive.getInputStream(archive.getEntry("config.json")).bufferedReader().readText())
            val entries = manifest.getJSONObject("prefs").getJSONObject(HomeSidePanelSettings.PREFS_NAME)
            for ((key, type) in listOf(HomeAvatarPreferences.KEY_MODE to "string", HomeAvatarPreferences.KEY_SIZE to "float",
                HomeAvatarPreferences.KEY_PERIOD to "int", HomeAvatarPreferences.KEY_HOME_OFFSET to "float")) {
                verify(entries.getJSONObject(key).getString("type") == type, "archive keeps typed avatar key $key")
            }
        }
        verify(Backup.importFromUri(target, Uri(zip)) == exported && readOnly(target) == expected,
            "real ZIP import restores exact avatar appearance mode=$mode")
        verify(home(target).getString(HomeSidePanelSettings.KEY_SIGNATURE, null) == "原面板配置保留" &&
            "Hchat_avatar_test_cache" !in Storage.backupPreferenceNames(target), "archive preserves old settings and excludes runtime")
        verify(home(target).all == home(source).all && old(target).all == old(source).all, "all old/new configuration values round-trip")
        val returned = context(base, "returned-$mode")
        val returnedZip = File(base, "returned-$mode.zip")
        Backup.exportToUri(target, Uri(returnedZip))
        Backup.importFromUri(returned, Uri(returnedZip))
        verify(readOnly(returned) == expected, "second ZIP generation retains avatar appearance mode=$mode")
    }
    val inherited = context(base, "backup-missing")
    old(inherited).edit().putBoolean(Legacy.KEY_AVATAR_LIGHTNING, true).putInt(Legacy.KEY_AVATAR_SPEED, 1900).apply()
    val inheritedZip = File(base, "missing-keys.zip")
    val expected = appearance(inherited)
    Backup.exportToUri(inherited, Uri(inheritedZip))
    val restored = context(base, "restored-missing")
    Backup.importFromUri(restored, Uri(inheritedZip))
    verify(readOnly(restored) == expected && !home(restored).contains(HomeAvatarPreferences.KEY_MODE),
        "legacy-only archive preserves absence of new keys and inherited effect")
    println("PASS real HchatStorage + HchatConfigBackup ZIP export/import/export/import all modes and missing-key legacy archive")
}

private fun restarted(base: File) {
    for (mode in listOf("off", "flow", "lightning", "breathing", "twin_orbit")) {
        val source = context(base, "backup-$mode")
        val target = context(base, "restored-$mode")
        val expected = readOnly(source)
        verify(readOnly(target) == expected && expected.mode == mode && expected.sizeScale == 1.65f &&
            expected.periodMs == 1350 && expected.homeOffsetDp == 96f, "new JVM reload preserves exact typed appearance mode=$mode")
    }
    verify(FastKV.commits == 0, "fresh process reads persisted preferences with zero migration commits")
    println("PASS separate JVM file reload all modes with zero preference writes")
}

private fun legacyUiCallbacks(base: File) {
    for ((version, code, exact) in listOf(Triple("8.0.80", 3220, true), Triple("8.0.78", 3180, false),
        Triple("8.0.80", 3221, false), Triple("8.0.79", 3220, false))) {
        for (kind in listOf("effect", "lightning")) {
            for (enabled in listOf(false, true)) {
                val context = Context(File(base, "callbacks-$version-$code-$kind-$enabled"), "com.tencent.mm", version, code)
                HomeAvatarPreferences.setMode(context, "twin_orbit")
                HomeAvatarPreferences.setSizeScale(context, 1.35f)
                HomeAvatarPreferences.setHomeOffsetDp(context, 24f)
                HomeAvatarPreferences.setPeriodMs(context, 850)
                old(context).edit().putBoolean(Legacy.KEY_AVATAR_EFFECT, kind == "lightning")
                    .putBoolean(Legacy.KEY_AVATAR_LIGHTNING, kind == "effect").apply()
                val oldHome = home(context).all
                val callbacks = LegacyAvatarCallbacks(context)
                if (kind == "effect") callbacks.effect(enabled) else callbacks.lightning(enabled)
                verify(old(context).getBoolean(if (kind == "effect") Legacy.KEY_AVATAR_EFFECT else Legacy.KEY_AVATAR_LIGHTNING, !enabled) == enabled,
                    "verbatim old $kind callback saves requested switch state $enabled on $version/$code")
                verify(!enabled || !old(context).getBoolean(if (kind == "effect") Legacy.KEY_AVATAR_LIGHTNING else Legacy.KEY_AVATAR_EFFECT, true),
                    "verbatim old switch callback preserves mutual exclusion")
                if (exact) {
                    verify(!home(context).contains(HomeAvatarPreferences.KEY_MODE), "exact3220 old switch callback must clear explicit new mode")
                    val expected = if (enabled) (if (kind == "effect") "flow" else "lightning")
                        else (if (kind == "effect") "lightning" else "flow")
                    verify(readOnly(context).mode == expected, "old switch callback restores actual legacy authority including disabled-other switch")
                    verify(home(context).getFloat(HomeAvatarPreferences.KEY_SIZE, 0f) == 1.35f &&
                        home(context).getFloat(HomeAvatarPreferences.KEY_HOME_OFFSET, 0f) == 24f &&
                        home(context).getInt(HomeAvatarPreferences.KEY_PERIOD, 0) == 850,
                        "old switch callback preserves independent size/offset/new period")
                } else verify(home(context).all == oldHome, "non3220 old switch callback must perform zero new preference mutations")
            }
        }
        val context = Context(File(base, "callbacks-$version-$code-speed"), "com.tencent.mm", version, code)
        HomeAvatarPreferences.setMode(context, "breathing")
        HomeAvatarPreferences.setPeriodMs(context, 850)
        val oldHome = home(context).all
        LegacyAvatarCallbacks(context).speed(2100)
        verify(old(context).getInt(Legacy.KEY_AVATAR_SPEED, -1) == 2100, "verbatim old speed callback saves chosen value")
        if (exact) {
            verify(!home(context).contains(HomeAvatarPreferences.KEY_PERIOD) && readOnly(context).periodMs == 2100,
                "exact3220 old speed callback must clear explicit period and restore legacy authority")
            verify(appearance(context).mode == "breathing", "old speed callback preserves explicitly selected mode")
        } else verify(home(context).all == oldHome, "non3220 old speed callback must perform zero new preference mutations")
    }
    val wrongPackage = context(base, "callbacks-wrong-package")
    HomeAvatarPreferences.setMode(wrongPackage, "breathing")
    HomeAvatarPreferences.setPeriodMs(wrongPackage, 850)
    val snapshot = home(wrongPackage).all
    val callbacks = LegacyAvatarCallbacks(wrongPackage)
    callbacks.effect(true); callbacks.lightning(true); callbacks.speed(1900)
    verify(home(wrongPackage).all == snapshot, "old callbacks preserve wrong-package gate with no new store writes")
    println("PASS three verbatim production Part10 callbacks + real supports: exact3220/3180/wrong name/wrong code/wrong package")
}

fun main(args: Array<String>) {
    try {
        val base = File(args[0]).apply { mkdirs() }
        if (args.getOrNull(1) == "restart") restarted(base)
        else { defaultsAndMigration(base); rangesAndSetters(base); geometry(); backupRoundTrip(base); legacyUiCallbacks(base) }
        println("PASS real avatar preferences/geometry assertions=$assertions")
    } catch (error: AssertionError) {
        System.err.println("BEHAVIOR_ASSERTION: ${error.message}")
        error.printStackTrace()
        kotlin.system.exitProcess(42)
    }
}
