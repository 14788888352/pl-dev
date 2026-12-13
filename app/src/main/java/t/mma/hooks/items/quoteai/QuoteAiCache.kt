package t.mma.hooks.items.quoteai

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** All traversal is no-follow, bounded and rooted in the current application's canonical cache. */
internal class QuoteAiCache(
    private val clock: () -> Long = System::currentTimeMillis,
    private val io: QuoteAiCacheIo = QuoteAiCacheIo()
) {
    companion object {
        const val RETAIN_MILLIS = 86_400_000L
        const val MAX_BYTES = 256L * 1024 * 1024
        private const val MAX_ENTRIES = 20_000
        private const val MAX_DEPTH = 64
    }

    // The monitor orders admission, inspection, cleanup and deferred timestamp writes.
    // Release publishes a concurrent lease without waiting for worker-thread disk I/O.
    private val active = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val released = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val touches = ThreadPoolExecutor(1, 1, 20, TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(64),
        { task -> Thread(task, "Hchat-QuoteAi-Cache").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy()).apply { allowCoreThreadTimeOut(true) }

    @Synchronized fun create(cacheDirectory: File): File {
        val root = root(cacheDirectory)
        val absent = attributes(root) == null
        check(!absent || io.mkdir(root)) { "缓存目录创建失败" }
        check(safe(root, root)?.isDirectory == true) { "缓存目录无效" }
        val before = scan(root)
        clean(root, before)
        val remaining = scan(root)
        check(remaining.failures.isEmpty() && remaining.skipped.isEmpty()) { "缓存包含不可访问或异常路径，请检查引用问AI缓存" }
        require(remaining.totalBytes < MAX_BYTES) { "图片缓存已满，请在引用问AI设置清理过期缓存后重试" }
        return File(root, UUID.randomUUID().toString()).also { directory ->
            check(safe(root, root)?.isDirectory == true && io.mkdir(directory) &&
                safe(root, directory)?.isDirectory == true) { "任务缓存创建失败" }
            active += directory.absolutePath
        }
    }

    /** No disk I/O: finish/cancel can run on the main thread. Timestamp persistence is deferred. */
    fun release(directory: File) {
        val path = directory.absolutePath
        if (path !in active) return
        val at = clock()
        // Publish the lease before dropping ownership, even while a worker scans the cache.
        released[path] = at
        if (!active.remove(path)) return
        try {
            touches.execute {
                synchronized(this) {
                    try {
                        val root = directory.parentFile ?: return@synchronized
                        if (safe(root, directory)?.isDirectory == true && io.touch(directory, at)) {
                            // The filesystem timestamp now carries the lease across process restarts.
                            if (released[path] == at) released.remove(path)
                        }
                    } catch (_: Exception) { /* The in-memory lease remains if persistence fails. */ }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // A full queue never runs disk I/O inline or revokes the in-memory send lease.
        }
    }

    @Synchronized fun cacheInfo(cacheDirectory: File): QuoteAiFiles.CacheInfo {
        val report = inspect(cacheDirectory)
        return QuoteAiFiles.CacheInfo(report.totalBytes, report.reclaimableBytes, report.protectedBytes,
            report.activeDirectories, report.retainedDirectories, report.failures.size, report.skipped.size)
    }

    @Synchronized fun clearCache(cacheDirectory: File): QuoteAiFiles.CacheClearResult {
        val root = try { root(cacheDirectory) } catch (_: Exception) {
            return QuoteAiFiles.CacheClearResult(failedFiles = 1)
        }
        val before = scan(root)
        val deleted = clean(root, before)
        val after = scan(root)
        return QuoteAiFiles.CacheClearResult(deleted.bytes, after.totalBytes, after.protectedBytes,
            deleted.files, (before.failures + deleted.failures + after.failures).size,
            (before.skipped + deleted.skipped + after.skipped).size)
    }

    private fun inspect(cacheDirectory: File): Scan = try { scan(root(cacheDirectory)) }
        catch (_: Exception) { Scan().apply { failures += "root" } }

    /** Resolve only the host-provided cacheDir; its child must never redirect to another root. */
    private fun root(cacheDirectory: File): File {
        val cache = io.canonical(cacheDirectory)
        val root = File(cache, "Hchat_quote_ai").absoluteFile
        val attrs = attributes(root)
        check(attrs == null || (!attrs.isSymbolicLink && attrs.isDirectory && io.canonical(root) == root)) {
            "缓存目录无效"
        }
        return root
    }

    private fun attributes(file: File): BasicFileAttributes? = try { io.attributes(file) }
        catch (_: java.nio.file.NoSuchFileException) { null }

    /** Validate every ancestor again before listing/deleting, not just the leaf's target. */
    private fun safe(root: File, file: File): BasicFileAttributes? {
        val base = root.toPath()
        val path = file.toPath()
        if (!path.startsWith(base) || path != path.normalize()) return null
        var current = root
        var attrs = attributes(current) ?: return null
        if (attrs.isSymbolicLink || !attrs.isDirectory || io.canonical(current) != current) return null
        for (part in base.relativize(path)) {
            current = File(current, part.toString())
            attrs = attributes(current) ?: return null
            if (attrs.isSymbolicLink || io.canonical(current) != current) return null
            if (current != file && !attrs.isDirectory) return null
        }
        return attrs
    }

    private data class Node(val file: File, val directory: Boolean, val bytes: Long,
        val modified: Long, val children: List<Node> = emptyList(), val complete: Boolean = true)
    private data class Group(val node: Node, val protected: Boolean)
    private class Scan {
        val groups = ArrayList<Group>()
        val failures = HashSet<String>()
        val skipped = HashSet<String>()
        var totalBytes = 0L
        var reclaimableBytes = 0L
        var protectedBytes = 0L
        var activeDirectories = 0
        var retainedDirectories = 0
    }

    private fun retained(modified: Long, now: Long): Boolean = modified <= 0 || modified > now || now - modified <= RETAIN_MILLIS

    private fun scan(root: File): Scan {
        val report = Scan()
        var entries = 0
        fun node(file: File, depth: Int): Node? {
            val key = file.absolutePath
            if (++entries > MAX_ENTRIES || depth > MAX_DEPTH) { report.skipped += key; return null }
            return try {
                val attrs = safe(root, file)
                if (attrs == null || (!attrs.isDirectory && !attrs.isRegularFile)) {
                    report.skipped += key
                    null
                } else if (attrs.isRegularFile) {
                    Node(file, false, attrs.size().coerceAtLeast(0), attrs.lastModifiedTime().toMillis())
                } else {
                    val listed = io.list(file) ?: throw IOException("缓存目录读取失败")
                    val children = listed.mapNotNull { node(it, depth + 1) }
                    Node(file, true, children.sumOf { it.bytes },
                        maxOf(attrs.lastModifiedTime().toMillis(), children.maxOfOrNull { it.modified } ?: 0),
                        children, children.size == listed.size && children.all { it.complete })
                }
            } catch (_: Exception) { report.failures += key; null }
        }
        try {
            if (attributes(root) == null) return report
            if (safe(root, root)?.isDirectory != true) { report.skipped += root.absolutePath; return report }
            val listed = io.list(root) ?: throw IOException("缓存目录读取失败")
            val now = clock()
            for (file in listed) {
                val item = node(file, 1) ?: continue
                val key = file.absolutePath
                val owned = key in active
                val lease = released[key] ?: 0L
                val recent = retained(maxOf(item.modified, lease), now)
                val protected = owned || recent
                report.groups += Group(item, protected)
                report.totalBytes += item.bytes
                if (protected) report.protectedBytes += item.bytes else report.reclaimableBytes += item.bytes
                if (item.directory && owned) report.activeDirectories++
                else if (item.directory && recent) report.retainedDirectories++
                if (!owned && lease > 0 && !retained(lease, now)) released.remove(key)
            }
        } catch (_: Exception) { report.failures += root.absolutePath }
        return report
    }

    private class Deleted {
        var bytes = 0L
        var files = 0
        val failures = HashSet<String>()
        val skipped = HashSet<String>()
    }

    private fun clean(root: File, report: Scan): Deleted {
        val result = Deleted()
        val now = clock()
        fun remove(node: Node): Boolean {
            val key = node.file.absolutePath
            return try {
                val attrs = safe(root, node.file)
                if (attrs == null) {
                    if (attributes(node.file) != null) result.skipped += key
                    false
                } else if (attrs.isDirectory != node.directory ||
                    (!attrs.isDirectory && !attrs.isRegularFile) ||
                    retained(attrs.lastModifiedTime().toMillis(), now)) {
                    result.skipped += key
                    false
                } else {
                    var childrenRemoved = node.complete
                    for (child in node.children) if (!remove(child)) childrenRemoved = false
                    // Do not even attempt deleting an incomplete directory containing a skipped link.
                    if (node.directory && !childrenRemoved) {
                        // Removing a sibling updates directory mtime; that is cleanup, not a new
                        // host-send lease. Keep failed/skipped old entries eligible for retry.
                        if (safe(root, node.file)?.isDirectory == true &&
                            !io.touch(node.file, attrs.lastModifiedTime().toMillis())) result.failures += key
                        false
                    } else if (safe(root, node.file) == null) { result.skipped += key; false }
                    else if (io.delete(node.file)) {
                        if (!node.directory) { result.bytes += attrs.size().coerceAtLeast(0); result.files++ }
                        released.remove(key)
                        true
                    } else {
                        result.failures += key
                        if (node.directory && safe(root, node.file)?.isDirectory == true) {
                            io.touch(node.file, attrs.lastModifiedTime().toMillis())
                        }
                        false
                    }
                }
            } catch (_: Exception) { result.failures += key; false }
        }
        report.groups.filterNot { it.protected }.forEach { remove(it.node) }
        return result
    }
}

/** Narrow file-operation seam for real-directory regression tests and injected I/O failures. */
internal open class QuoteAiCacheIo {
    open fun canonical(file: File): File = file.toPath().toRealPath().toFile()
    open fun attributes(file: File): BasicFileAttributes = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    open fun list(file: File): Array<File>? = Files.newDirectoryStream(file.toPath()).use { stream ->
        val entries = ArrayList<File>()
        for (path in stream) {
            if (entries.size >= 20_000) throw IOException("缓存目录条目过多")
            entries += path.toFile()
        }
        entries.toTypedArray()
    }
    open fun mkdir(file: File): Boolean = file.mkdir()
    open fun delete(file: File): Boolean = file.delete()
    open fun touch(file: File, time: Long): Boolean = file.setLastModified(time)
}
