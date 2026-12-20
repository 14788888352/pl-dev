package t.mma.hooks.items.monetengine

import android.content.SharedPreferences
import t.mma.hooks.items.monetengine.engine.MonetBindings
import t.mma.hooks.items.monetengine.engine.MonetBubbleStyle
import t.mma.hooks.items.monetengine.engine.MonetRuntimePackageWriter
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.zip.ZipFile

private fun expect(condition: Boolean, message: String) {
    check(condition) { message }
}

private fun preferences(values: Map<String, Any?>): SharedPreferences = Proxy.newProxyInstance(
    SharedPreferences::class.java.classLoader,
    arrayOf(SharedPreferences::class.java),
) { _, method, _ ->
    when (method.name) {
        "getAll" -> values
        "toString" -> "TestSharedPreferences"
        "hashCode" -> System.identityHashCode(values)
        "equals" -> false
        else -> error("Unexpected SharedPreferences call: ${method.name}")
    }
} as SharedPreferences

fun main() {
    checkSettingsAndPalette()
    checkRuntimeTables()
    println("PASS MonetEngine settings, palette, and runtime table behavior")
}

private fun checkSettingsAndPalette() {
    val defaults = MonetEngineSettings.read(preferences(emptyMap()))
    expect(!defaults.enabled, "engine defaults to disabled")
    expect(defaults.palette == MonetPalette.TONAL_SPOT, "unknown/missing palette uses Tonal Spot")
    expect(defaults.effectiveColorSpec == MonetSpec.SPEC_2025, "default supported palette uses 2025 spec")
    expect(defaults.bubbleStyle == MonetBubbleStyle.MODERN, "bubble style defaults to modern")
    expect(defaults.multiSceneCorners, "multi-scene corners default on")
    expect(defaults.seedColor == MonetEngineSettings.DEFAULT_SEED_COLOR, "seed default preserved")

    val raw = preferences(mapOf(
        MonetEngineSettings.KEY_ENABLED to true,
        MonetEngineSettings.KEY_DYNAMIC_WALLPAPER to true,
        MonetEngineSettings.KEY_SEED_COLOR to 0xFF336699.toInt(),
        MonetEngineSettings.KEY_PALETTE_STYLE to MonetPalette.RAINBOW.name,
        MonetEngineSettings.KEY_COLOR_SPEC to MonetSpec.SPEC_2025.name,
        MonetEngineSettings.KEY_BUBBLE_STYLE to MonetBubbleStyle.PRO.name,
        MonetEngineSettings.KEY_MULTI_SCENE_CORNERS to false,
    ))
    val configured = MonetEngineSettings.read(raw)
    expect(configured.enabled && configured.dynamicWallpaper, "boolean settings decoded")
    expect(configured.seedColor == 0xFF336699.toInt(), "custom seed decoded")
    expect(configured.palette == MonetPalette.RAINBOW, "palette enum decoded")
    expect(configured.effectiveColorSpec == MonetSpec.SPEC_2021,
        "unsupported palette forces its effective rendering spec to 2021")
    expect(configured.bubbleStyle == MonetBubbleStyle.PRO && !configured.multiSceneCorners,
        "runtime render options decoded")
    val unknown = MonetEngineSettings.read(preferences(mapOf(
        MonetEngineSettings.KEY_PALETTE_STYLE to "future-palette",
        MonetEngineSettings.KEY_BUBBLE_STYLE to "future-bubble",
    )))
    expect(unknown.palette == MonetPalette.TONAL_SPOT && unknown.bubbleStyle == MonetBubbleStyle.MODERN,
        "unknown persisted enum values fall back safely")

    val first = MonetPaletteResolver.ThemeState(
        source = "seed", seed = configured.seedColor, paletteStyle = MonetPalette.TONAL_SPOT,
        colorSpec = MonetSpec.SPEC_2021, options = MonetPaletteResolver.Options(MonetBubbleStyle.MODERN, true),
    )
    val second = first.copy(seed = 0xFFBB2244.toInt())
    expect(first.key != second.key, "seed changes produce distinct table keys")
    val color = MonetPaletteResolver.colorSource(first)
    expect(color("system_accent1_500") != null, "accent shade 500 resolves")
    expect(color("system_accent1_300") != null, "accent shade 300 resolves")
    expect(color("system_unknown_role") == null, "unknown semantic role remains unresolved")
    val palette = t.mma.hooks.items.monetengine.engine.MonetThemeRenderer.palette(color)
    expect(palette.primaryLight != 0, "renderer resolves a primary color from the palette source")
    val surfaces = MonetPaletteResolver.surfaces(color, palette)
    expect(surfaces.first.primary == palette.primaryLight, "light module surface tracks rendered primary")
    expect(surfaces.second.primary == palette.primaryDark, "dark module surface tracks rendered primary")
}

private fun checkRuntimeTables() {
    MonetRuntimePackageWriter.writeCount = 0
    val directory = Files.createTempDirectory("monet-tables-").toFile()
    try {
        val binding = MonetBindings(
            fingerprint = "abcdef0123456789",
            typeNames = listOf("color", "drawable"),
            roles = emptyMap(),
            unresolved = listOf("placeholder-role"),
        )
        val state = MonetPaletteResolver.ThemeState(
            source = "seed", seed = 0xFF0077AA.toInt(), paletteStyle = MonetPalette.TONAL_SPOT,
            colorSpec = MonetSpec.SPEC_2021,
            options = MonetPaletteResolver.Options(MonetBubbleStyle.MODERN, true),
        )
        val first = MonetRuntimeTables.build(directory, binding, state)
        val same = MonetRuntimeTables.build(directory, binding, state)
        expect(first == same && MonetRuntimePackageWriter.writeCount == 1,
            "valid same-key table is reused without rewriting")
        ZipFile(first).use { expect(it.getEntry("resources.arsc") != null, "built cache has runtime resource table") }
        val changed = MonetRuntimeTables.build(directory, binding,
            state.copy(options = state.options.copy(bubbleStyle = MonetBubbleStyle.CLASSIC)))
        expect(changed != first && MonetRuntimePackageWriter.writeCount == 2,
            "render option change rebuilds to a distinct table")
        val foreign = binding.copy(fingerprint = "1111111111111111")
        MonetRuntimeTables.build(directory, foreign, state)
        MonetRuntimeTables.prune(directory, binding.fingerprint)
        expect(!File(directory, "runtime-${foreign.fingerprint}-${state.key}.apk").exists(),
            "prune removes stale host fingerprint tables")
        expect(first.isFile && changed.isFile, "prune retains current fingerprint tables")
        val external = Files.createTempDirectory("monet-outsider-").toFile()
        try {
            val sameNameOutside = File(external, first.name).apply { writeText("outside") }
            val unrelatedInside = File(directory, "keep-this.apk").apply { writeText("unrelated") }
            MonetRuntimeTables.discard(directory, sameNameOutside)
            MonetRuntimeTables.discard(directory, unrelatedInside)
            expect(sameNameOutside.exists() && unrelatedInside.exists(),
                "discard leaves outside and non-owned files untouched")
        } finally {
            external.deleteRecursively()
        }
        MonetRuntimeTables.discard(directory, first)
        expect(!first.exists(), "discard removes an owned current-directory runtime table")
        val rebuilt = MonetRuntimeTables.build(directory, binding, state)
        expect(rebuilt == first && MonetRuntimePackageWriter.writeCount == 4,
            "discarded current table is rebuilt on next use")
        MonetRuntimeTables.prune(directory, binding.fingerprint, invalidateTables = true)
        expect(!first.exists() && !changed.exists() && !rebuilt.exists(),
            "forced reanalysis invalidates all current runtime tables")
    } finally {
        directory.deleteRecursively()
    }
}
