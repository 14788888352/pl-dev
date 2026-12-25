package t.mma.hooks.items.tiantianmusic

import java.io.File

/** Request-owned cache leases: dismissing an editor never deletes a file being read. */
internal class TiantianMusicFiles {
    private data class Entry(var readers: Int = 0, var retired: Boolean = false)
    private val entries = mutableMapOf<File, Entry>()
    private var closed = false

    @Synchronized fun own(file: File): Boolean {
        if (closed) { file.delete(); return false }
        entries.getOrPut(file) { Entry() }
        return true
    }

    @Synchronized fun acquire(file: File): Boolean {
        val entry = entries[file] ?: return false
        if (closed || entry.retired) return false
        entry.readers++
        return true
    }

    @Synchronized fun release(file: File) {
        val entry = entries[file] ?: return
        check(entry.readers > 0)
        entry.readers--
        collect(file, entry)
    }

    @Synchronized fun retire(file: File) {
        entries[file]?.let { it.retired = true; collect(file, it) }
    }

    @Synchronized fun close() {
        closed = true
        entries.toMap().forEach { (file, entry) -> entry.retired = true; collect(file, entry) }
    }

    private fun collect(file: File, entry: Entry) {
        if (entry.retired && entry.readers == 0) {
            entries.remove(file)
            file.delete()
        }
    }
}
