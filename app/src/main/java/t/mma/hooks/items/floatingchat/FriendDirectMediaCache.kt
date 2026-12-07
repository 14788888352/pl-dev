package t.mma.hooks.items.floatingchat

import java.io.File
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.StandardOpenOption
import java.util.UUID

/** Process-lifetime send-input leases; deliberately independent of bridge/dialog lifetimes. */
internal object FriendDirectMediaCache {
    private const val ROOT_NAME = "hchat_friend_direct_v2"
    private val sessionName = Regex("session_[0-9a-f]{32}")
    private class Session(val directory: File, val channel: FileChannel, val lease: FileLock)
    private val monitor = Any()
    // Strong references are intentional: host async send tasks have no final-completion callback.
    private val sessions = HashMap<String, Session>()
    private val processLeases = ArrayList<Session>()
    private val overlappingPaths = HashSet<String>()
    private val overlappingChannels = ArrayList<FileChannel>()

    /** All bridges sharing this cache root in this process/module loader share one live session. */
    fun directory(cacheDir: File): File = synchronized(monitor) {
        val root = root(cacheDir)
        check(root.isDirectory || root.mkdirs()) { "快捷回复缓存目录创建失败" }
        val key = root.absolutePath
        val current = sessions[key]
        val session = current?.takeIf { it.lease.isValid && it.directory.isDirectory }
            ?: openSession(root).also { sessions[key] = it; processLeases.add(it) }
        sweep(root)
        session.directory
    }

    /** Best-effort maintenance on the materialization worker, never on the UI thread. */
    fun cleanInactive(cacheDir: File): Int = synchronized(monitor) {
        val root = root(cacheDir)
        if (root.isDirectory) sweep(root) else 0
    }

    private fun root(cacheDir: File): File {
        val parent = cacheDir.canonicalFile
        val root = File(parent, ROOT_NAME)
        // Do not follow an externally replaced cache-root symlink into unrelated directories.
        check(root.canonicalFile == root) { "快捷回复缓存目录异常" }
        return root
    }

    private fun openSession(root: File): Session {
        val name = "session_" + UUID.randomUUID().toString().replace("-", "")
        val directory = File(root, name)
        val marker = File(root, "$name.lock")
        val channel = FileChannel.open(marker.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
        var lease: FileLock? = null
        try {
            val acquired = channel.tryLock() ?: error("快捷回复缓存会话占用")
            lease = acquired
            check(directory.mkdir()) { "快捷回复缓存会话创建失败" }
            return Session(directory, channel, acquired)
        } catch (error: Throwable) {
            runCatching { lease?.release() }
            runCatching { channel.close() }
            // Keep the marker inode stable even after failed initialization.
            throw error
        }
    }

    private fun sweep(root: File): Int {
        var removed = 0
        for (directory in root.listFiles().orEmpty()) {
            if (!sessionName.matches(directory.name) || !directory.isDirectory) continue
            if (runCatching { directory.canonicalFile != directory.absoluteFile }.getOrDefault(true)) continue
            val marker = File(root, directory.name + ".lock")
            val key = marker.absolutePath
            // Avoid opening/closing another descriptor for a live lock already known here.
            if (processLeases.any { it.directory == directory } || key in overlappingPaths) continue
            if (!marker.isFile || runCatching { marker.canonicalFile != marker.absoluteFile }.getOrDefault(true)) continue
            var channel: FileChannel? = null
            var lease: FileLock? = null
            var preserveDescriptor = false
            try {
                // WRITE without CREATE: a directory without an existing lease marker is never reclaimed.
                val opened = FileChannel.open(marker.toPath(), StandardOpenOption.WRITE)
                channel = opened
                lease = opened.tryLock()
                if (lease == null) continue // Another process still owns this session.
                // Sessions contain flat materialized files only. Never descend into unknown subdirectories/symlinks.
                for (file in directory.listFiles().orEmpty()) {
                    if (file.isFile && file.canonicalFile == file.absoluteFile) file.delete()
                }
                if (directory.delete()) removed++
            } catch (_: OverlappingFileLockException) {
                // This JVM, possibly another module loader, still owns the lease. On some POSIX
                // systems closing ANY descriptor to that inode releases the process's locks.
                // Keep this probe open as well; never accidentally unlock another live instance.
                channel?.let { overlappingChannels.add(it); overlappingPaths.add(key); preserveDescriptor = true }
            } catch (_: Exception) {
                // Missing marker, permission race or unsupported locks: keep the directory unchanged.
            } finally {
                runCatching { lease?.release() }
                if (!preserveDescriptor) runCatching { channel?.close() }
            }
            // Lock marker files intentionally remain: deleting/recreating them would split lock identity
            // for concurrent cleaners on Linux. UUID session names are never reused.
        }
        return removed
    }
}
