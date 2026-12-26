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
    expect(result.deletedBytes == 17L && result.remainingBytes == 0L && !created.exists(), "facade idle release is immediately reclaimable")
    val sent = QuoteAiFiles.create(application)
    bytes(sent, "sent.png", 19)
    QuoteAiFiles.release(sent, retainForSend = true)
    val protected = QuoteAiFiles.clearCache(application)
    expect(protected.deletedBytes == 0L && protected.protectedBytes == 19L && sent.isDirectory, "facade explicit host-send lease retained")
    val outside = bytes(dir, "wechat-other-cache", 7)
    QuoteAiFiles.clearCache(application)
    expect(outside.readBytes().size == 7, "other host cache untouched")
    val emptyRoot = root(context("empty"))
    expect(cache.clearCache(emptyRoot.parentFile).remainingBytes == 0L && emptyRoot.isDirectory, "empty root retained")
}

private fun testRetention() {
    group = "manual idle / actual send"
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
    expect(info.totalBytes == 66L && info.protectedBytes == 11L && info.reclaimableBytes == 55L, "manual accounting does not call recent idle files protected")
    expect(info.activeDirectories == 1 && info.retainedDirectories == 0, "active versus actual send task counts")
    val clean = cache.clearCache(dir)
    expect(clean.deletedBytes == 55L && clean.deletedFiles == 3 && clean.remainingBytes == 11L, "manual clears both recent and expired idle bytes")
    expect(clean.failedFiles == 0 && clean.skippedFiles == 0, "ordinary cleanup has no failures")
    expect(active.isDirectory && !recent.exists() && !dead.exists() && !nested.exists(), "only active files survive manual clear")
    cache.release(active, retainForSend = true)
    val sent = cache.clearCache(dir)
    expect(active.isDirectory && sent.protectedBytes == 11L, "long-lived task explicitly sent now retains output")
    val cancelled = cache.create(dir)
    bytes(cancelled, "cancelled.png", 7)
    cache.release(cancelled)
    expect(cache.clearCache(dir).deletedBytes == 7L && !cancelled.exists(), "cancelled task clears immediately without affecting send lease")
    now.addAndGet(QuoteAiCache.RETAIN_MILLIS)
    expect(cache.clearCache(dir).deletedBytes == 0L, "24h inclusive retention")
    now.incrementAndGet()
    val elapsed = cache.clearCache(dir)
    expect(elapsed.deletedBytes == 11L && elapsed.remainingBytes == 0L && !active.exists(), "actual send lease expires after 24h")
}

private fun testDescendantAndFutureTimes() {
    group = "automatic TTL / manual timestamp policy"
    val now = AtomicLong(System.currentTimeMillis())
    val cache = QuoteAiCache(now::get)
    val dir = context("timestamps"); val root = root(dir)
    val old = now.get() - 2 * QuoteAiCache.RETAIN_MILLIS
    val freshChild = task(root, "new-child", 29, old)
    File(freshChild, "image.png").setLastModified(now.get()); freshChild.setLastModified(old)
    val future = task(root, "future-clock", 31, now.get() + QuoteAiCache.RETAIN_MILLIS)
    val boundary = task(root, "exact-boundary", 37, now.get() - QuoteAiCache.RETAIN_MILLIS)
    val obsolete = task(root, "expired-auto", 41, old)
    val admitted = cache.create(dir)
    expect(freshChild.exists() && future.exists() && boundary.exists() && !obsolete.exists(), "automatic cleanup retains fresh descendants/future/inclusive-boundary but deletes expired")
    val info = cache.cacheInfo(dir)
    expect(info.totalBytes == 97L && info.protectedBytes == 0L && info.reclaimableBytes == 97L, "mtime alone does not claim active or send ownership for manual cleanup")
    expect(cache.clearCache(dir).deletedBytes == 97L && !freshChild.exists() && !future.exists() && !boundary.exists(), "manual cleanup bypasses TTL for idle files even with future timestamps")
    expect(admitted.isDirectory, "automatic admission remains actively protected")
    cache.release(admitted)
}

private fun testPersistentSendLease() {
    group = "persistent actual send marker"
    val now = AtomicLong(System.currentTimeMillis())
    val persisted = CountDownLatch(1)
    val io = object : QuoteAiCacheIo() {
        override fun touch(file: File, time: Long): Boolean = super.touch(file, time).also {
            if (file.name == ".hchat-send-lease") persisted.countDown()
        }
    }
    val cache = QuoteAiCache(now::get, io)
    val dir = context("persistent-send")
    val sent = cache.create(dir)
    val old = now.get() - 2 * QuoteAiCache.RETAIN_MILLIS
    expired(bytes(sent, "sent.png", 43), old); expired(sent, old)
    cache.release(sent, retainForSend = true)
    await(persisted, "accepted send marker persisted off-thread")
    cache.release(sent) // A duplicate terminal callback must not revoke its accepted send.
    expired(sent, old)
    val restarted = QuoteAiCache(now::get)
    val info = restarted.cacheInfo(dir)
    expect(info.totalBytes == 43L && info.protectedBytes == 43L && info.retainedDirectories == 1 && info.activeDirectories == 0,
        "restart reads explicit zero-byte marker rather than parent/file mtime")
    expect(restarted.clearCache(dir).deletedBytes == 0L && sent.isDirectory, "restart protects asynchronous WeChat send")
    now.addAndGet(QuoteAiCache.RETAIN_MILLIS + 1)
    expect(restarted.clearCache(dir).deletedBytes == 43L && !sent.exists(), "persisted send lease expires and marker is reclaimed")
}

private fun testSendPreparation() {
    group = "synchronous send preparation / rejection"
    val now = System.currentTimeMillis()
    val dir = context("prepared-send")
    val cache = QuoteAiCache({ now })
    val sent = cache.create(dir)
    bytes(sent, "host-pending.png", 61)
    cache.prepareSend(sent)
    val marker = File(sent, ".hchat-send-lease")
    expect(marker.isFile && marker.length() == 0L, "prepare returns only after zero-byte marker exists")
    val restarted = QuoteAiCache({ now })
    expect(restarted.cacheInfo(dir).retainedDirectories == 1 && restarted.clearCache(dir).deletedBytes == 0L && sent.isDirectory,
        "immediate restart after prepare protects image before asynchronous release can run")
    cache.discardSendPreparation(sent)
    expect(!marker.exists() && cache.cacheInfo(dir).activeDirectories == 1, "definite rejection removes preparation but preserves active review")
    cache.release(sent)
    expect(cache.clearCache(dir).deletedBytes == 61L && !sent.exists(), "rejected preparation leaves no send lease and clears immediately")
    expect(runCatching { cache.prepareSend(sent) }.exceptionOrNull() is IOException, "released directory cannot prepare another send")
    expect(runCatching { cache.discardSendPreparation(sent) }.exceptionOrNull() is IOException, "released directory cannot revoke a detached lease")

    val failedDir = context("prepare-touch-fails")
    val io = object : QuoteAiCacheIo() {
        var failTouch = true
        var failDelete = false
        override fun touch(file: File, time: Long): Boolean = if (failTouch) false else super.touch(file, time)
        override fun delete(file: File): Boolean = if (failDelete && file.name == ".hchat-send-lease") false else super.delete(file)
    }
    val failed = QuoteAiCache({ now }, io)
    val output = failed.create(failedDir)
    bytes(output, "not-yet-sent.png", 67)
    var hostCalls = 0
    val failure = runCatching { failed.prepareSend(output); hostCalls++ }.exceptionOrNull()
    expect(failure is IOException && hostCalls == 0, "failed preparation throws before caller can attempt host send")
    expect(!File(output, ".hchat-send-lease").exists(), "failed timestamp preparation removes incomplete created marker")
    failed.discardSendPreparation(output)
    io.failTouch = false
    failed.prepareSend(output)
    io.failDelete = true
    expect(runCatching { failed.discardSendPreparation(output) }.exceptionOrNull() is IOException,
        "definite-rejection marker delete failure is reported")
    failed.release(output)
    expect(failed.clearCache(failedDir).protectedBytes == 67L && output.isDirectory,
        "failed discard retains protection through terminal release")
    expect(QuoteAiCache({ now }).clearCache(failedDir).protectedBytes == 67L,
        "failed discard preserves durable marker for immediate restart")
}

private fun testLeaseMarkerFaults() {
    group = "send marker fault isolation"
    val now = System.currentTimeMillis()
    val dir = context("marker-faults"); val root = root(dir)
    val malformed = task(root, "malformed", 47, now)
    val marker = bytes(malformed, ".hchat-send-lease", 1)
    val healthy = task(root, "healthy", 53, now)
    val cache = QuoteAiCache({ now })
    val info = cache.cacheInfo(dir)
    expect(info.failedFiles == 1 && info.protectedBytes == 48L && info.reclaimableBytes == 53L,
        "malformed send marker is reported rather than interpreted as idle")
    val cleaned = cache.clearCache(dir)
    expect(cleaned.failedFiles == 1 && cleaned.deletedBytes == 53L && !healthy.exists() && malformed.isDirectory,
        "invalid lease fails closed without blocking safe sibling cleanup")
    expect(marker.delete(), "remove only verified malformed fixture marker")
    expect(cache.clearCache(dir).deletedBytes == 47L && !malformed.exists(), "repairing marker restores immediate idle cleanup")

    val attempted = CountDownLatch(1)
    val failedIo = object : QuoteAiCacheIo() {
        override fun createFile(file: File): Boolean { attempted.countDown(); return false }
    }
    val failed = QuoteAiCache({ now }, failedIo)
    val failedDir = context("marker-write-fails")
    val sent = failed.create(failedDir)
    bytes(sent, "pending-wechat.png", 59)
    failed.release(sent, retainForSend = true)
    await(attempted, "marker creation failure exercised off-thread")
    expect(failed.clearCache(failedDir).protectedBytes == 59L && sent.isDirectory,
        "marker creation failure retains in-process real send lease")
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
    val now = System.currentTimeMillis()
    val dir = context("faults"); val root = root(dir)
    val healthy = task(root, "healthy", 53, now)
    val partial = folder(root, "partial")
    expired(bytes(partial, "remove.png", 59), now); val refused = expired(bytes(partial, "refused.png", 61), now); expired(partial, now)
    val unreadable = task(root, "list-fails", 67, now)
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
    expect(retry.deletedBytes == 128L && retry.remainingBytes == 0L && retry.failedFiles == 0, "recent failed files remain immediately retryable without TTL")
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
    expect(cache.clearCache(dir).deletedBytes == QuoteAiCache.MAX_BYTES && !huge.exists(), "manual cleanup immediately recovers recent idle quota")
    RandomAccessFile(huge, "rw").use { it.setLength(QuoteAiCache.MAX_BYTES) }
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
        val released = pool.submit { cache.release(active, retainForSend = true) }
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
    cache.release(created, retainForSend = true); await(touchAttempted, "touch failure executed in background")
    expect(cache.clearCache(dir).protectedBytes == 83L && created.isDirectory, "in-memory lease survives failed persistence")
    now.addAndGet(QuoteAiCache.RETAIN_MILLIS + 1)
    expect(cache.clearCache(dir).deletedBytes == 83L && !created.exists(), "failed persistence lease still expires deterministically")
}

fun main(args: Array<String>) {
    base = File(args[0]).also { check(it.mkdirs()) }
    testMissingAndFacade(); testRetention(); testDescendantAndFutureTimes(); testPersistentSendLease(); testSendPreparation(); testLeaseMarkerFaults(); testSymlinks()
    testFaultsAndPartialSuccess(); testCapacity(); testRaceAndNonblockingRelease(); testTouchFailureLease()
    println("PASS quote AI production cache: $assertions assertions")
    counts.forEach { (name, count) -> println("  $name: $count") }
    println("Boundary: production cache and verbatim Runtime facade; real JVM filesystem/link tests, injected narrow I/O failures, no Android/device/Gradle")
}
