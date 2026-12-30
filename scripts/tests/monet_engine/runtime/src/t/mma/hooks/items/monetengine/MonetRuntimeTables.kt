package t.mma.hooks.items.monetengine

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import t.mma.hooks.items.monetengine.engine.MonetBindings

internal object MonetRuntimeTables {
    @JvmField var buildCount: Int = 0
    @JvmField var pruneCount: Int = 0
    @JvmField var discardCount: Int = 0
    @JvmField var discarded: MutableList<String> = mutableListOf()
    fun reset() { buildCount = 0; pruneCount = 0; discardCount = 0; discarded.clear() }
    fun cached(dir: File, bindings: MonetBindings, state: MonetPaletteResolver.ThemeState): File? =
        File(dir, "runtime-${bindings.fingerprint}-${state.key}.apk").takeIf { it.isFile }
    @Synchronized fun build(dir: File, bindings: MonetBindings, state: MonetPaletteResolver.ThemeState, force: Boolean = false): File {
        buildCount++; RuntimeConfig.tableBuildStarted?.countDown(); RuntimeConfig.tableBuildGate?.await()
        dir.mkdirs()
        val file = File(dir, "runtime-${bindings.fingerprint}-${state.key}.apk")
        ZipOutputStream(file.outputStream()).use { zip -> zip.putNextEntry(ZipEntry("resources.arsc")); zip.write(byteArrayOf(1)); zip.closeEntry() }
        return file
    }
    fun prune(dir: File, fingerprint: String, invalidateTables: Boolean = false) { pruneCount++ }
    fun discard(dir: File, file: File) { discardCount++; discarded += file.name; file.delete() }
}
