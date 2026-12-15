package t.mma.hooks.items.keywordnotify

import android.graphics.Bitmap
import java.util.LinkedHashMap

/** Bounded, access-ordered owner for notification avatar bitmaps and negative lookups. */
internal class AvatarBitmapCache(
    maxEntries: Int = DEFAULT_MAX_ENTRIES,
    maxBytes: Long = DEFAULT_MAX_BYTES
) {
    internal data class Entry(val bitmap: Bitmap?, internal val byteCount: Long)

    private val entryLimit = maxEntries.coerceAtLeast(1)
    private val byteLimit = maxBytes.coerceAtLeast(1L)
    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)
    private var allocatedBytes = 0L

    fun get(key: String): Entry? = synchronized(entries) { entries[key] }

    fun put(key: String, bitmap: Bitmap?) = synchronized(entries) {
        entries.remove(key)?.let { allocatedBytes -= it.byteCount }
        if (bitmap?.isRecycled == true) return@synchronized

        val bytes = bitmap?.let { candidate ->
            runCatching { candidate.allocationByteCount.toLong() }
                .getOrElse { runCatching { candidate.byteCount.toLong() }.getOrDefault(Long.MAX_VALUE) }
                .coerceAtLeast(1L)
        } ?: NULL_ENTRY_BYTES
        if (bytes > byteLimit) return@synchronized

        entries[key] = Entry(bitmap, bytes)
        allocatedBytes += bytes
        val iterator = entries.entries.iterator()
        while ((entries.size > entryLimit || allocatedBytes > byteLimit) && iterator.hasNext()) {
            val eldest = iterator.next()
            allocatedBytes -= eldest.value.byteCount
            iterator.remove()
        }
    }

    fun clear() = synchronized(entries) {
        entries.clear()
        allocatedBytes = 0L
    }

    internal fun size(): Int = synchronized(entries) { entries.size }
    internal fun allocatedBytes(): Long = synchronized(entries) { allocatedBytes }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 64
        const val DEFAULT_MAX_BYTES = 8L * 1024 * 1024
        private const val NULL_ENTRY_BYTES = 1L
    }
}
