package t.mma.hooks.items.quoteai

import android.content.Context
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

private var assertions = 0
private val counts = linkedMapOf<String, Int>()
private var group = ""
private lateinit var base: File
private fun expect(value: Boolean, label: String) {
    check(value) { "$group: $label" }
    assertions++
    counts[group] = (counts[group] ?: 0) + 1
}
private fun expired(file: File, at: Long) = file.also { expect(it.setLastModified(at), "fixture timestamp ${it.name}") }
private fun folder(parent: File, name: String) = File(parent, name).also { check(it.mkdirs()) }
private fun bytes(parent: File, name: String, count: Int) = File(parent, name).also { it.writeBytes(ByteArray(count) { 0x41 }) }
private fun task(root: File, name: String, size: Int, at: Long): File = folder(root, name).also {
    expired(bytes(it, "image.png", size), at); expired(it, at)
}
private fun root(context: File) = folder(context, "Hchat_quote_ai")
private fun context(name: String): File = folder(base, name)
private fun await(latch: CountDownLatch, label: String) = expect(latch.await(5, TimeUnit.SECONDS), label)

private fun testMissingAndFacade() {
    group = "missing/facade"
    val dir = context("missing")
    val cache = QuoteAiCache()
    val info = cache.cacheInfo(dir)
    expect(info == QuoteAiFiles.CacheInfo(), "missing root is empty")
    expect(cache.clearCache(dir) == QuoteAiFiles.CacheClearResult(), "missing root clear is empty")
    expect(!File(dir, "Hchat_quote_ai").exists(), "inspection/clear never mkdir")
    val application = Context(dir)
    expect(QuoteAiFiles.cacheInfo(application).totalBytes == 0L, "production facade accepts Context")
    val created = QuoteAiFiles.create(application)
    expect(created.isDirectory && created.parentFile.canonicalFile == File(dir, "Hchat_quote_ai").canonicalFile, "create exact app child")
    bytes(created, "preview.png", 17)
    expect(QuoteAiFiles.cacheInfo(application).activeDirectories == 1, "facade active ownership")
    QuoteAiFiles.release(created)
    val result = QuoteAiFiles.clearCache(application)
    expect(result.deletedBytes == 0L && result.remainingBytes == 17L && result.protectedBytes == 17L, "facade release stays retained")
    val outside = bytes(dir, "wechat-other-cache", 7)
    QuoteAiFiles.clearCache(application)
    expect(outside.readBytes().size == 7, "other host cache untouched")
    val emptyRoot = root(context("empty"))
    expect(cache.clearCache(emptyRoot.parentFile).remainingBytes == 0L && emptyRoot.isDirectory, "empty root retained")
}

private fun testRetention() {
    group = "active/recent/expired"
    val now = AtomicLong(System.currentTimeMillis())
    val cache = QuoteAiCache(now::get)
    val dir = context("retention")
    val active = cache.create(dir)
    val root = active.parentFile
    val old = now.get() - 2 * QuoteAiCache.RETAIN_MILLIS
    expired(bytes(active, "preview.png", 11), old); expired(active, old)
    val recent = task(root, "recent", 13, now.get())
    val dead = task(root, "expired", 19, old)
    val nested = folder(root, "nested"); val deep = folder(nested, "deep")
    expired(bytes(deep, "a.png", 23), old); expired(deep, old); expired(nested, old)
    val info = cache.cacheInfo(dir)
    expect(info.totalBytes == 66L && info.protectedBytes == 24L && info.reclaimableBytes == 42L, "exact safe byte accounting")
    expect(info.activeDirectories == 1 && info.retainedDirectories == 1, "active versus recent task counts")
    val clean = cache.clearCache(dir)
    expect(clean.deletedBytes == 42L && clean.deletedFiles == 2 && clean.remainingBytes == 24L, "expired nested bytes deleted")
    expect(clean.failedFiles == 0 && clean.skippedFiles == 0, "ordinary cleanup has no failures")
    expect(active.isDirectory && recent.isDirectory && !dead.exists() && !nested.exists(), "active/recent kept expired removed")
    cache.release(active)
    val sent = cache.clearCache(dir)
    expect(active.isDirectory && sent.protectedBytes == 24L, "long-lived task released now retains output")
    now.addAndGet(QuoteAiCache.RETAIN_MILLIS)
    expect(cache.clearCache(dir).deletedBytes == 0L, "24h inclusive retention")
    now.incrementAndGet()
    val elapsed = cache.clearCache(dir)
    expect(elapsed.deletedBytes == 24L && elapsed.remainingBytes == 0L && !active.exists() && !recent.exists(), "release lease expires after 24h")
}

private fun testDescendantAndFutureTimes() {
    group = "timestamp safety"
    val now = AtomicLong(System.currentTimeMillis())
    val cache = QuoteAiCache(now::get)
    val dir = context("timestamps"); val root = root(dir)
    val old = now.get() - 2 * QuoteAiCache.RETAIN_MILLIS
    val freshChild = task(root, "new-child", 29, old)
    File(freshChild, "image.png").setLastModified(now.get()); freshChild.setLastModified(old)
    val future = task(root, "future-clock", 31, now.get() + QuoteAiCache.RETAIN_MILLIS)
    val boundary = task(root, "exact-boundary", 37, now.get() - QuoteAiCache.RETAIN_MILLIS)
    val info = cache.cacheInfo(dir)
    expect(info.totalBytes == 97L && info.protectedBytes == 97L && info.reclaimableBytes == 0L, "new child, future clock, inclusive boundary protected")
    expect(cache.clearCache(dir).deletedBytes == 0L && freshChild.exists() && future.exists() && boundary.exists(), "scan does not trust stale parent mtime")
}

private fun testSymlinks() {
    group = "symlink boundaries"
    val now = System.currentTimeMillis()
    val old = now - 2 * QuoteAiCache.RETAIN_MILLIS
    val dir = context("links"); val root = root(dir)
    val external = folder(base, "external")
    val precious = bytes(external, "precious.png", 43)
    val cache = QuoteAiCache({ now })
    val link = File(root, "outside-link")
    val created = runCatching { Files.createSymbolicLink(link.toPath(), external.toPath()); true }.getOrElse {
        // Windows may deny symlink creation without its developer-mode/privilege. A junction
        // is still an actual filesystem redirection and exercises canonical escape rejection.
        if (System.getProperty("os.name").startsWith("Windows")) {
            val process = ProcessBuilder("cmd", "/c", "mklink", "/J", link.absolutePath, external.absolutePath).inheritIO().start()
            process.waitFor() == 0
        } else false
    }
    expect(created, "real filesystem link/junction fixture created")
    val stale = task(root, "stale", 47, old)
    val info = cache.cacheInfo(dir)
    expect(info.totalBytes == 47L && info.skippedFiles > 0, "external bytes excluded and link reported: $info")
    val clean = cache.clearCache(dir)
    expect(clean.deletedBytes == 47L && clean.skippedFiles > 0 && !stale.exists(), "safe sibling cleaned despite rejected escape")
    expect(precious.readBytes().size == 43 && external.isDirectory && Files.exists(link.toPath()), "external tree and redirect untouched")
    expect(runCatching { cache.create(dir) }.isFailure, "admission refuses unknown redirected cache content")
    val redirectedContext = context("root-link")
    val redirectedRoot = File(redirectedContext, "Hchat_quote_ai")
    if (Files.isSymbolicLink(link.toPath())) Files.createSymbolicLink(redirectedRoot.toPath(), external.toPath())
    else check(ProcessBuilder("cmd", "/c", "mklink", "/J", redirectedRoot.absolutePath, external.absolutePath).inheritIO().start().waitFor() == 0)
    expect(cache.cacheInfo(redirectedContext).failedFiles > 0, "redirected root inspection reports failure")
    expect(cache.clearCache(redirectedContext).failedFiles > 0 && precious.isFile, "redirected root is never cleaned")
    expect(runCatching { cache.create(redirectedContext) }.isFailure && precious.isFile, "redirected root cannot create tasks")
    // Remove only the verified fixture redirects, never use recursive traversal through them.
    expect(Files.deleteIfExists(link.toPath()), "fixture leaf redirect removed")
    expect(Files.deleteIfExists(redirectedRoot.toPath()), "fixture root redirect removed")
}

private fun testFaultsAndPartialSuccess() {
    group = "partial I/O failures"
    val now = System.currentTimeMillis(); val old = now - 2 * QuoteAiCache.RETAIN_MILLIS
    val dir = context("faults"); val root = root(dir)
    val healthy = task(root, "healthy", 53, old)
    val partial = folder(root, "partial")
    expired(bytes(partial, "remove.png", 59), old); val refused = expired(bytes(partial, "refused.png", 61), old); expired(partial, old)
    val unreadable = task(root, "list-fails", 67, old)
    val io = object : QuoteAiCacheIo() {
        var fail = true
        override fun delete(file: File): Boolean = if (fail && file == refused) false else super.delete(file)
        override fun list(file: File): Array<File>? = if (fail && file == unreadable) throw IOException("fixture read failure") else super.list(file)
    }
    val cache = QuoteAiCache({ now }, io)
    val clean = cache.clearCache(dir)
    expect(clean.deletedBytes == 112L && clean.deletedFiles == 2, "partial success reports actual removed bytes only")
    expect(clean.failedFiles == 2 && !healthy.exists() && refused.isFile && unreadable.isDirectory, "delete and list failures counted distinctly")
    expect(clean.remainingBytes == 61L && clean.protectedBytes == 0L, "known remaining bytes reported without fabricating unreadable size")
    expect(cache.cacheInfo(dir).failedFiles == 1, "inspection reflects its own unreadable path")
    io.fail = false
    val retry = cache.clearCache(dir)
    expect(retry.deletedBytes == 128L && retry.remainingBytes == 0L && retry.failedFiles == 0, "failed old files remain immediately retryable")
    val inaccessible = QuoteAiCache({ now }, object : QuoteAiCacheIo() {
        override fun attributes(file: File): BasicFileAttributes = throw SecurityException("fixture metadata denial")
    })
    expect(inaccessible.cacheInfo(dir).failedFiles == 1 && inaccessible.clearCache(dir).failedFiles == 1, "root metadata denial is a truthful failed result")
}

private fun testCapacity() {
    group = "256MiB admission"
    val now = System.currentTimeMillis(); val old = now - 2 * QuoteAiCache.RETAIN_MILLIS
    val dir = context("capacity"); val root = root(dir)
    val huge = File(root, "quota")
    RandomAccessFile(huge, "rw").use { it.setLength(QuoteAiCache.MAX_BYTES) }
    val cache = QuoteAiCache({ now })
    expect(cache.cacheInfo(dir).totalBytes == QuoteAiCache.MAX_BYTES, "exact sparse-file bytes")
    expect(runCatching { cache.create(dir) }.exceptionOrNull() is IllegalArgumentException, "exact 256MiB fails admission")
    expect(cache.clearCache(dir).deletedBytes == 0L && huge.isFile, "manual cleanup preserves recent quota fixture")
    expired(huge, old)
    val created = cache.create(dir)
    expect(!huge.exists() && created.isDirectory, "admission reuses cleanup to recover expired capacity")
    bytes(created, "live.png", 71)
    expect(cache.clearCache(dir).protectedBytes == 71L && created.isDirectory, "newly admitted directory owns active protection")
    cache.release(created)
}

private fun testRaceAndNonblockingRelease() {
    group = "cleanup/create/release ordering"
    val now = System.currentTimeMillis(); val old = now - 2 * QuoteAiCache.RETAIN_MILLIS
    val dir = context("race"); val root = root(dir)
    val stale = task(root, "old", 73, old)
    val entered = CountDownLatch(1); val unblock = CountDownLatch(1)
    val touched = CountDownLatch(1)
    val io = object : QuoteAiCacheIo() {
        override fun delete(file: File): Boolean {
            if (file.name == "image.png" && file.parentFile == stale) { entered.countDown(); check(unblock.await(5, TimeUnit.SECONDS)) }
            return super.delete(file)
        }
        override fun touch(file: File, time: Long): Boolean {
            expect(Thread.currentThread().name != "main", "release timestamp I/O stays off caller thread")
            return super.touch(file, time).also { touched.countDown() }
        }
    }
    val cache = QuoteAiCache({ now }, io)
    // Admit a live preview first, before adding expired work that admission auto-reclaims.
    val active = cache.create(context("race-active"))
    val pool = Executors.newFixedThreadPool(3)
    try {
        val clearing = pool.submit<QuoteAiFiles.CacheClearResult> { cache.clearCache(dir) }
        await(entered, "cleanup reaches deterministic delete barrier")
        val creating = pool.submit<File> { cache.create(dir) }
        val released = pool.submit { cache.release(active) }
        released.get(2, TimeUnit.SECONDS)
        expect(!creating.isDone, "create waits while cleanup owns disk monitor")
        expect(active.isDirectory, "release returns while unrelated cleanup is blocked")
        unblock.countDown()
        val result = clearing.get(5, TimeUnit.SECONDS); val created = creating.get(5, TimeUnit.SECONDS)
        expect(result.deletedBytes == 73L && created.isDirectory && !stale.exists(), "serialized create survives cleanup")
        await(touched, "deferred lease persisted after monitor released")
        bytes(created, "active.png", 79)
        expect(cache.clearCache(dir).deletedBytes == 0L && created.isDirectory, "cleanup never removes concurrent admitted active task")
        cache.release(created)
    } finally { unblock.countDown(); pool.shutdownNow(); expect(pool.awaitTermination(5, TimeUnit.SECONDS), "race workers terminate") }
}

private fun testTouchFailureLease() {
    group = "lease persistence failures"
    val now = AtomicLong(System.currentTimeMillis())
    val touchAttempted = CountDownLatch(1)
    val io = object : QuoteAiCacheIo() {
        override fun touch(file: File, time: Long): Boolean { touchAttempted.countDown(); return false }
    }
    val cache = QuoteAiCache(now::get, io)
    val dir = context("touch-failure"); val created = cache.create(dir)
    val old = now.get() - 2 * QuoteAiCache.RETAIN_MILLIS
    expired(bytes(created, "host-send.png", 83), old); expired(created, old)
    cache.release(created); await(touchAttempted, "touch failure executed in background")
    expect(cache.clearCache(dir).protectedBytes == 83L && created.isDirectory, "in-memory lease survives failed persistence")
    now.addAndGet(QuoteAiCache.RETAIN_MILLIS + 1)
    expect(cache.clearCache(dir).deletedBytes == 83L && !created.exists(), "failed persistence lease still expires deterministically")
}

fun main(args: Array<String>) {
    base = File(args[0]).also { check(it.mkdirs()) }
    testMissingAndFacade(); testRetention(); testDescendantAndFutureTimes(); testSymlinks()
    testFaultsAndPartialSuccess(); testCapacity(); testRaceAndNonblockingRelease(); testTouchFailureLease()
    println("PASS quote AI production cache: $assertions assertions")
    counts.forEach { (name, count) -> println("  $name: $count") }
    println("Boundary: production cache and verbatim Runtime facade; real JVM filesystem/link tests, injected narrow I/O failures, no Android/device/Gradle")
}
