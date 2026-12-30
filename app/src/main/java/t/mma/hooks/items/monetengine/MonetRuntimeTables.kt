/*
 * Adapted from Ujhhgtg/WeKit commit e09e52aabbfbf8370c1b149371821c76258c6c5d.
 * Licensed under GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
 */
package t.mma.hooks.items.monetengine

import t.mma.hooks.items.monetengine.engine.MonetBindings
import t.mma.hooks.items.monetengine.engine.MonetRuntimePackageWriter
import t.mma.hooks.items.monetengine.engine.MonetThemeRenderer
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.ZipFile

/** 只管理此引擎自己的可重建缓存，不修改微信 APK，也不导出覆盖模块。 */
internal object MonetRuntimeTables {
    private const val MAX_RUNTIME_TABLES = 4
    private val ownedName = Regex("(?:bindings-[a-f0-9]+\\.json|runtime-[a-f0-9]+-[a-f0-9]+\\.apk)")

    /** Startup may consume an existing package, but must never render or evict on the UI barrier. */
    @Synchronized
    fun cached(dir: File, bindings: MonetBindings, state: MonetPaletteResolver.ThemeState): File? =
        File(dir, "runtime-${bindings.fingerprint}-${state.key}.apk").takeIf(::valid)

    @Synchronized
    fun build(dir: File, bindings: MonetBindings, state: MonetPaletteResolver.ThemeState, force: Boolean = false): File {
        check(dir.isDirectory || dir.mkdirs()) { "无法创建莫奈资源缓存" }
        val file = File(dir, "runtime-${bindings.fingerprint}-${state.key}.apk")
        if (!force && valid(file)) {
            file.setLastModified(System.currentTimeMillis())
            return file
        }
        val color = MonetPaletteResolver.colorSource(state)
        val palette = MonetThemeRenderer.palette(color)
        val output = MonetThemeRenderer.render(bindings, palette,
            MonetThemeRenderer.Options(state.options.bubbleStyle, state.options.multiSceneCorners), color)
        val temp = File(dir, ".${file.name}.${UUID.randomUUID()}.tmp")
        try {
            MonetRuntimePackageWriter.write(temp, bindings.typeNames, output.colors, output.drawables, "m${state.key}", output.layouts)
            check(valid(temp)) { "生成的莫奈资源表无效" }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
        return file
    }

    private fun valid(file: File): Boolean = file.isFile && runCatching {
        ZipFile(file).use { (it.getEntry("resources.arsc")?.size ?: 0L) > 0L }
    }.getOrDefault(false)

    /** Android 拒绝装载的缓存不再复用；仅移除本目录内的自有运行表。 */
    @Synchronized
    fun discard(dir: File, file: File) {
        if (file.name.startsWith("runtime-") && ownedName.matches(file.name) &&
            file.canonicalFile.parentFile == dir.canonicalFile) {
            file.delete()
        }
    }

    /** 在用 provider 保持自己的 ApkAssets；缓存淘汰不关闭其资源映射。 */
    @Synchronized
    fun prune(dir: File, fingerprint: String, invalidateTables: Boolean = false) {
        val files = dir.listFiles().orEmpty().filter { it.isFile && ownedName.matches(it.name) }
        files.filter { fingerprint !in it.name || invalidateTables && it.name.startsWith("runtime-") }
            .forEach { it.delete() }
        dir.listFiles().orEmpty().filter { it.isFile && it.name.startsWith("runtime-$fingerprint-") && ownedName.matches(it.name) }
            .sortedByDescending(File::lastModified).drop(MAX_RUNTIME_TABLES).forEach { it.delete() }
    }
}
