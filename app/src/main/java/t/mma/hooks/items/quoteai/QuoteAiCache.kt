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
        private const val SEND_LEASE_FILE = ".hchat-send-lease"
    }

    // The monitor orders admission, inspection, cleanup and deferred marker writes.
    // Release publishes only actual host-send leases before giving up active ownership.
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
        val before = scan(root, manual = false)
        clean(root, before, manual = false)
        val remaining = scan(root, manual = false)
        check(remaining.failures.isEmpty() && remaining.skipped.isEmpty()) { "缓存包含不可访问或异常路径，请检查引用问AI缓存" }
        require(remaining.totalBytes < MAX_BYTES) { "图片缓存已满，请在引用问AI设置清理闲置缓存后重试" }
        return File(root, UUID.randomUUID().toString()).also { directory ->
            check(safe(root, root)?.isDirectory == true && io.mkdir(directory) &&
                safe(root, directory)?.isDirectory == true) { "任务缓存创建失败" }
            active += directory.absolutePath
        }
    }

    /** Worker-only: make the asynchronous host-send lease durable BEFORE asking WeChat to send. */
    @Synchronized fun prepareSend(directory: File) {
        try {
            val root = directory.parentFile ?: throw IOException("发送缓存目录无效")
            if (directory.absolutePath !in active || safe(root, directory)?.isDirectory != true) {
                throw IOException("发送缓存目录已释放或无效")
            }
            val at = clock()
            released[directory.absolutePath] = at
            if (!persistSendLease(root, directory, at)) throw IOException("发送缓存保护写入失败")
        } catch (error: IOException) {
            throw error
        } catch (error: Exception) {
            throw IOException("发送缓存保护写入失败", error)
        }
    }

    /** Worker-only: only a definitely rejected/unattempted send may revoke its preparation. */
    @Synchronized fun discardSendPreparation(directory: File) {
        try {
            val path = directory.absolutePath
            val root = directory.parentFile ?: throw IOException("发送缓存目录无效")
            if (path !in active || safe(root, directory)?.isDirectory != true) {
                throw IOException("发送缓存目录已释放或无效")
            }
            // Keep memory protection through every failed metadata/delete operation.
            released.putIfAbsent(path, clock())
            val marker = File(directory, SEND_LEASE_FILE)
            if (attributes(marker) != null) {
                val attrs = safe(root, marker) ?: throw IOException("发送缓存租约无效")
                if (!attrs.isRegularFile || attrs.size() != 0L || !io.delete(marker)) {
                    throw IOException("发送缓存保护撤销失败")
                }
            }
            released.remove(path)
        } catch (error: IOException) {
            throw error
        } catch (error: Exception) {
            throw IOException("发送缓存保护撤销失败", error)
        }
    }

    private fun persistSendLease(root: File, directory: File, at: Long): Boolean {
        val marker = File(directory, SEND_LEASE_FILE)
        val created = attributes(marker) == null && io.createFile(marker)
        if (safe(root, marker)?.let { it.isRegularFile && it.size() == 0L } == true && io.touch(marker, at)) return true
        if (created && safe(root, marker)?.isRegularFile == true) {
            // A failed timestamp write must not invent a different lease from creation time.
            io.delete(marker)
        }
        return false
    }

    /** No disk I/O: idle/cancelled work is reclaimable immediately; only accepted sends get a lease. */
    fun release(directory: File, retainForSend: Boolean = false) {
        val path = directory.absolutePath
        if (path !in active) return
        val at = if (retainForSend) clock() else 0L
        // Publish the send lease before dropping ownership, even while a worker scans.
        if (retainForSend) released.merge(path, at, ::maxOf)
        if (!active.remove(path)) return
        if (!retainForSend) return
        try {
            touches.execute {
                synchronized(this) {
                    try {
                        val root = directory.parentFile ?: return@synchronized
                        if (safe(root, directory)?.isDirectory != true) return@synchronized
                        if (persistSendLease(root, directory, at)) {
                            // A distinct no-follow marker, not an arbitrary file's mtime, survives restart.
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
        val deleted = clean(root, before, manual = true)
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

    /** Null is no lease; unreadable/redirected markers fail closed and are reported by traversal. */
    private fun sendLease(root: File, file: File): Long? {
        if (safe(root, file)?.isDirectory != true) return null
        val marker = File(file, SEND_LEASE_FILE)
        if (attributes(marker) == null) return null
        val attrs = safe(root, marker) ?: throw IOException("发送缓存租约无效")
        check(attrs.isRegularFile && attrs.size() == 0L) { "发送缓存租约无效" }
        return attrs.lastModifiedTime().toMillis()
    }

    private fun protected(root: File, file: File, modified: Long, now: Long, manual: Boolean): Boolean {
        val key = file.absolutePath
        if (key in active) return true
        val lease = released[key]
        if (lease != null) {
            if (retained(lease, now)) return true
            released.remove(key, lease)
        }
        val persisted = sendLease(root, file)
        return persisted != null && retained(persisted, now) || !manual && retained(modified, now)
    }

    private fun scan(root: File, manual: Boolean = true): Scan {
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
                val protected = try { protected(root, file, item.modified, now, manual) }
                    catch (_: Exception) { report.failures += key; true }
                report.groups += Group(item, protected)
                report.totalBytes += item.bytes
                if (protected) report.protectedBytes += item.bytes else report.reclaimableBytes += item.bytes
                if (item.directory && owned) report.activeDirectories++
                else if (item.directory && protected) report.retainedDirectories++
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

    private fun clean(root: File, report: Scan, manual: Boolean): Deleted {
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
                    !manual && retained(attrs.lastModifiedTime().toMillis(), now)) {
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
        report.groups.filterNot { it.protected }.forEach { group ->
            val key = group.node.file.absolutePath
            try {
                // Recheck ownership and published send leases immediately before touching a group.
                if (!protected(root, group.node.file, group.node.modified, now, manual)) remove(group.node)
            } catch (_: Exception) { result.failures += key }
        }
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
    open fun createFile(file: File): Boolean = file.createNewFile()
    open fun delete(file: File): Boolean = file.delete()
    open fun touch(file: File, time: Long): Boolean = file.setLastModified(time)
}
