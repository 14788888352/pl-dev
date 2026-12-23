package t.mma.hooks.items.quoteai.xiaowei

import android.content.Context
import android.os.SystemClock
import com.tencent.mm.vfs.Source
import com.tencent.mm.vfs.z6
import com.tencent.wechat.aff.chatbot.DownloadPlan
import com.tencent.wechat.aff.chatbot.l0
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private lateinit var cache: File
private var assertions = 0
private var sequence = 0
private val loader = XiaoweiMediaDownloader::class.java.classLoader
private val image = XiaoweiImage("https://fixture.invalid/result", null, null, "", 11, 22)

private fun expect(value: Boolean, message: String) {
    check(value) { message }
    assertions++
}

private fun png(width: Int = 12, height: Int = 9, size: Int = 40): ByteArray {
    val bytes = ByteArray(size)
    byteArrayOf(-119,80,78,71,13,10,26,10).copyInto(bytes)
    "IHDR".toByteArray().copyInto(bytes, 12)
    ByteBuffer.wrap(bytes).putInt(16, width).putInt(20, height)
    return bytes
}

private fun directory(): File = File(cache, "request-${++sequence}").apply { mkdirs() }
private fun downloader(current: () -> Boolean = { true }) = XiaoweiMediaDownloader(Context(cache), loader, current)
private fun waitFor(latch: CountDownLatch) { check(latch.await(5, TimeUnit.SECONDS)) { "fixture latch timed out" } }
private fun until(message: String, action: () -> Boolean) {
    val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while (!action() && System.nanoTime() < end) Thread.yield()
    check(action()) { message }
}

private fun plan(path: String? = "/fixture/${++sequence}.png", bytes: ByteArray? = png(), auto: Boolean = true,
                 blockedHost: Boolean = false, blockedRead: Boolean = false): Pair<DownloadPlan, Source?> {
    val source = bytes?.let { Source(it, blockedRead).also { value -> z6.sources[checkNotNull(path)] = value } }
    val value = DownloadPlan(auto, blockedHost).apply { this.path = path }
    l0.plans.add(value)
    return value to source
}

private class Call(val thread: Thread, val result: CompletableFuture<File>, val failure: CompletableFuture<Throwable>)
private fun start(owner: XiaoweiMediaDownloader, target: File, value: XiaoweiImage = image): Call {
    val result = CompletableFuture<File>()
    val failure = CompletableFuture<Throwable>()
    val thread = Thread({
        try { result.complete(owner.download(value, target)) }
        catch (error: Throwable) { failure.complete(error) }
    }, "fixture-request").apply { start() }
    return Call(thread, result, failure)
}

private fun failure(call: Call): Throwable = call.failure.get(5, TimeUnit.SECONDS).also {
    call.thread.join(5000)
    expect(!call.thread.isAlive && !call.result.isDone, "failed request terminates without file")
}

private fun fails(message: String, action: () -> Unit): Throwable {
    try { action() } catch (error: Throwable) { assertions++; return error }
    error(message)
}

private fun successAndOwnership() {
    val target = directory()
    val (p, _) = plan()
    val owner = downloader()
    val file = owner.download(image, target)
    expect(file.parentFile == target && file.extension == "image" && file.readBytes().contentEquals(png()), "validated bytes published in task directory")
    expect(p.callback?.javaClass == uy.b::class.java, "real host callback class, not Proxy")
    expect(p.args == listOf(image.url, "", "", "2", 0L), "exact host API argument order and default fileType")
    expect(p.threadName == "Hchat-Xiaowei-Media", "host invocation on bounded media worker")
    expect(target.listFiles().orEmpty().contentEquals(arrayOf(file)), "only atomic final file remains")
    owner.close()
    expect(file.isFile, "close after callback and delivery preserves caller-owned output")
    file.delete()
    val (second, _) = plan(path = "wcf://fixture/cache/result.png")
    downloader().use { next ->
        val result = next.download(image.copy(url = "", fileId = "opaque-file", key = "opaque-pass-through", fileType = "3"), target)
        expect(second.args == listOf("", "opaque-file", "opaque-pass-through", "3", 0L), "existing opaque resource parameters only passed to host")
        result.delete()
    }
}

private fun inputValidation() {
    for (value in listOf(
        image.copy(url = ""), image.copy(url = " ", fileId = "file", key = ""),
        image.copy(url = "x".repeat(4097)), image.copy(fileId = "x".repeat(4097)),
        image.copy(key = "x".repeat(129)), image.copy(fileType = "x".repeat(33)),
        image.copy(url = "a\u0000b"), image.copy(key = "a\nb")
    )) downloader().use { owner -> fails("invalid descriptor accepted") { owner.download(value, directory()) } }
    val outside = File(cache.parentFile, "outside-${++sequence}")
    downloader().use { owner -> fails("outside output directory accepted") { owner.download(image, outside) } }
    expect(!outside.exists(), "invalid destination has no allocation outside cache")
    val rawTraversal = File(cache, "request/../escape-${++sequence}")
    downloader().use { owner -> fails("noncanonical destination accepted") { owner.download(image, rawTraversal) } }
    expect(l0.plans.isEmpty(), "invalid descriptors/directories never invoke host")
}

private fun badCallbacks() {
    for (path in listOf<String?>(null, "", " ", "relative.png", "//network/file", "file:///tmp/a", "https://fixture/a",
        "/tmp/../a", "/tmp/./a", "/bad\u0000path", "/bad\\path", "/" + "x".repeat(4096),
        "wcf://fixture/%2e%2e/escape", "wcf://user@fixture/a", "wcf://fixture/a?x=1")) {
        val target = directory()
        val opens = z6.opens.get()
        plan(path, bytes = null)
        downloader().use { owner -> fails("invalid callback path accepted: $path") { owner.download(image, target) } }
        expect(target.listFiles().orEmpty().isEmpty() && z6.opens.get() == opens, "bad callback cannot open VFS or create files")
    }
    val target = directory()
    val (p, _) = plan()
    p.success = false
    downloader().use { owner -> fails("host failure accepted") { owner.download(image, target) } }
    expect(target.listFiles().orEmpty().isEmpty(), "failed host reply creates no output")
}

private fun fileValidation() {
    for (bytes in listOf(ByteArray(0), "not an image".toByteArray(), png(0, 9), png(16385, 1), png(6000, 6000), png(1, -1),
        png(size = 16 * 1024 * 1024 + 1))) {
        val target = directory()
        plan(bytes = bytes)
        downloader().use { owner -> fails("invalid image accepted") { owner.download(image, target) } }
        expect(target.listFiles().orEmpty().isEmpty(), "invalid/oversized image leaves no temp/final")
    }
    for (bytes in listOf(png(16384, 1), png(8000, 4000), png(size = 16 * 1024 * 1024))) {
        val target = directory()
        plan(bytes = bytes)
        downloader().use { owner ->
            val result = owner.download(image, target)
            expect(result.length() == bytes.size.toLong(), "exact dimension/pixel/byte boundary accepted")
            result.delete()
        }
    }
}

private fun wxamConversion() {
    val special = "wxgf fixture".toByteArray()
    val target = directory()
    val (_, source) = plan(bytes = special)
    source!!.converted = png()
    val before = r72.z.calls.get()
    downloader().use { owner ->
        val result = owner.download(image, target)
        expect(result.readBytes().contentEquals(png()) && r72.z.calls.get() == before + 1, "wxgf uses exact existing host conversion")
        result.delete()
    }
    for (mode in 0..4) {
        val (_, bad) = plan(bytes = special)
        when (mode) {
            0 -> bad!!.width = -1
            1 -> { bad!!.converted = png(); bad.conversionStatus = -1 }
            2 -> bad!!.converted = "bad converted format".toByteArray()
            3 -> bad!!.converted = ByteArray(0)
            4 -> bad!!.converted = png(size = 16 * 1024 * 1024 + 1)
        }
        downloader().use { owner -> fails("bad wxam accepted") { owner.download(image, target) } }
        expect(target.listFiles().orEmpty().isEmpty(), "bad wxam header/conversion/status/size cleaned")
    }
}

private fun closeBeforeCallback() {
    val target = directory()
    val (p, _) = plan(auto = false)
    val owner = downloader()
    val call = start(owner, target)
    waitFor(p.entered)
    val began = System.nanoTime()
    owner.close()
    expect(System.nanoTime() - began < TimeUnit.MILLISECONDS.toNanos(300), "close performs no wait/file I/O")
    expect(failure(call) is CancellationException, "close cancels local wait")
    val opens = z6.opens.get()
    p.respond()
    expect(target.listFiles().orEmpty().isEmpty() && z6.opens.get() == opens, "late callback after close discarded")
    fails("closed downloader reused") { owner.download(image, target) }
}

private fun callbackBeforeClose() {
    val target = directory()
    val (p, source) = plan(auto = false, blockedRead = true)
    val owner = downloader()
    val call = start(owner, target)
    waitFor(p.entered)
    p.respond()
    waitFor(source!!.entered)
    owner.close()
    expect(failure(call) is CancellationException, "callback success before close does not bypass cancelled copy")
    source.release.countDown()
    waitFor(source.closed)
    until("late VFS cleanup") { target.listFiles().orEmpty().isEmpty() }
    expect(target.listFiles().orEmpty().isEmpty(), "late copy cannot publish after close")
}

private fun currentAndInterrupt() {
    run {
        val target = directory()
        val active = AtomicBoolean(true)
        val (p, _) = plan(auto = false)
        val owner = downloader { active.get() }
        val call = start(owner, target)
        waitFor(p.entered)
        active.set(false)
        expect(failure(call) is CancellationException, "current=false cancels local wait")
        p.respond()
        owner.close()
        expect(target.listFiles().orEmpty().isEmpty(), "retired callback cannot create output")
    }
    run {
        val target = directory()
        val (p, _) = plan(auto = false)
        val owner = downloader()
        val call = start(owner, target)
        waitFor(p.entered)
        call.thread.interrupt()
        expect(failure(call) is CancellationException && call.thread.isInterrupted, "interrupt exits and retains flag")
        p.respond()
        owner.close()
        expect(target.listFiles().orEmpty().isEmpty(), "interrupted late callback ignored")
    }
}

private fun boundedHostAndDeadline() {
    val target = directory()
    val (p, _) = plan(blockedHost = true)
    val owner = downloader()
    val call = start(owner, target)
    waitFor(p.entered)
    try {
        SystemClock.offset = 120_001L
        expect(failure(call) is SocketTimeoutException, "120s deadline bounds even blocked host invocation")
    } finally {
        owner.close()
        p.gate.countDown()
        waitFor(p.returned)
        SystemClock.offset = 0L
    }
    expect(target.listFiles().orEmpty().isEmpty(), "late host response after timeout cannot publish")
}

private fun independentRequestsAndSingleFlight() {
    val target = directory()
    val (p, _) = plan(auto = false)
    val owner = downloader()
    val call = start(owner, target)
    waitFor(p.entered)
    fails("concurrent download on one owner accepted") { owner.download(image, target) }
    val otherTarget = directory()
    plan()
    downloader().use { other ->
        val result = other.download(image, otherTarget)
        expect(result.isFile, "independent request has independent host callback")
        result.delete()
    }
    owner.close()
    expect(failure(call) is CancellationException, "one owner's close cancels only its request")
    p.respond()
}

private fun repeatedCallbackSnapshot() {
    for (firstSuccess in listOf(true, false)) {
        val target = directory()
        val (p, _) = plan(auto = false, blockedHost = true)
        val owner = downloader()
        val call = start(owner, target)
        waitFor(p.entered)
        p.success = firstSuccess
        p.respond()
        p.success = !firstSuccess
        p.path = "/changed-by-duplicate"
        p.respond()
        p.gate.countDown()
        waitFor(p.returned)
        if (firstSuccess) {
            val result = call.result.get(5, TimeUnit.SECONDS)
            expect(result.readBytes().contentEquals(png()), "first completed callback snapshot cannot be changed by a second callback")
            result.delete()
        } else {
            expect(failure(call) is IOException, "first failure cannot become success through a duplicate callback")
        }
        owner.close()
    }
}

private fun boundedPool() {
    val blocked = (0..1).map {
        val (p, _) = plan(blockedHost = true)
        val owner = downloader()
        val call = start(owner, directory())
        waitFor(p.entered)
        Triple(p, owner, call)
    }
    val queued = (0..3).map {
        val submitted = CountDownLatch(1)
        val owner = downloader { if (Thread.currentThread().name == "fixture-request") submitted.countDown(); true }
        val call = start(owner, directory())
        waitFor(submitted)
        owner to call
    }
    try {
        downloader().use { owner ->
            expect(fails("unbounded media executor accepted seventh concurrent request") {
                owner.download(image, directory())
            } is RejectedExecutionException, "pool has exactly two workers and four queue slots")
        }
        expect(l0.plans.isEmpty(), "queued requests do not enter host while workers are blocked")
    } finally {
        queued.forEach { (owner, _) -> owner.close() }
        blocked.forEach { (_, owner, _) -> owner.close() }
        queued.forEach { (_, call) -> expect(failure(call) is CancellationException, "queued operation cancels locally") }
        blocked.forEach { (_, _, call) -> expect(failure(call) is CancellationException, "blocked host cannot pin local cancellation") }
        blocked.forEach { (p, _, _) -> p.gate.countDown(); waitFor(p.returned) }
    }
}

fun main(args: Array<String>) {
    cache = File(args.single()).apply { mkdirs() }.canonicalFile
    inputValidation()
    successAndOwnership()
    badCallbacks()
    fileValidation()
    wxamConversion()
    closeBeforeCallback()
    callbackBeforeClose()
    currentAndInterrupt()
    boundedHostAndDeadline()
    independentRequestsAndSingleFlight()
    repeatedCallbackSnapshot()
    boundedPool()
    expect(l0.plans.isEmpty(), "all planned host calls consumed exactly once")
    println("PASS: $assertions compiled media assertions; ownership/late callbacks/120s/16MiB/dimensions/wxam")
}
