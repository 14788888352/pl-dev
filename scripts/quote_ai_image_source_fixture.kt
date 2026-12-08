package t.mma.hooks.items.quoteai

import android.graphics.BitmapFactory
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.model.WeChatMessage
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO

private lateinit var root: File
private lateinit var original: ByteArray
private lateinit var thumbnail: ByteArray
private var cases = 0
private var assertions = 0
private val failures = mutableListOf<String>()
private val api get() = WeChatApis.imageApi
private const val LIMIT = 20L * 1024 * 1024

private fun expect(value: Boolean, message: String) { assertions++; check(value) { message } }
private fun eq(actual: Any?, expected: Any?, message: String) = expect(actual == expected, "$message: expected=$expected actual=$actual")
private fun directory() = File(root, "case-${System.nanoTime()}").also { check(it.mkdirs()) }
private fun file(bytes: ByteArray, label: String = "source") = File(directory(), "$label.png").also { it.writeBytes(bytes) }
private fun msg(path: String = "THUMBNAIL://message-token", send: Int = 0, big: String = "original-cdn",
    hd: Int = original.size, mid: String = "medium-cdn", key: String = "aes-secret", id: Long = 123) = WeChatMessage(
    id, 987, 3, 2, send, 1, "room@chatroom",
    "<msg><img md5=\"image-md5\" cdnbigimgurl=\"$big\" cdnmidimgurl=\"$mid\" cdnthumburl=\"thumbnail-cdn\" aeskey=\"$key\" hdlength=\"$hd\" length=\"${thumbnail.size}\" /></msg>",
    path, "", "", 0
)
private fun prepare(message: WeChatMessage, output: File = directory()) = QuoteAiImageSource.prepare(message, output)
private fun bytes(file: File, expected: ByteArray = original) {
    expect(file.isFile, "prepared image exists")
    expect(file.readBytes().contentEquals(expected), "prepared snapshot retains every source byte unchanged")
}
private fun oneDownload(length: Int = original.size) {
    eq(api.requests.size, 1, "single original download")
    val request = api.requests.single()
    eq(request.url, "original-cdn", "only original CDN requested")
    eq(request.type, 1, "native original fileType=1")
    eq(request.length, length, "native original hdlength")
    eq(request.key, "aes-secret", "original AES key")
    eq(request.md5, "image-md5", "original md5")
    eq(api.tokenCalls, 0, "medium/thumbnail resolver never called")
}
private fun failure(message: WeChatMessage, output: File = directory(), text: String = "原图"): Throwable {
    val error = runCatching { prepare(message, output) }.exceptionOrNull()
    expect(error is IOException, "missing/invalid original produces a short IO failure")
    expect(error!!.message.orEmpty().contains(text), "failure explains $text: ${error.message}")
    expect(error.message.orEmpty().length <= 60, "failure stays short")
    expect(!error.message.orEmpty().contains("aes-secret") && !error.message.orEmpty().contains("original-cdn"), "failure contains no credentials or CDN id")
    expect(output.listFiles().orEmpty().isEmpty(), "failure cleans owned snapshots and download")
    return error
}
private fun test(name: String, filter: String, action: () -> Unit) {
    if (!name.contains(filter, ignoreCase = true)) return
    cases++
    WeChatApis.reset()
    api.payload = original
    BitmapFactory.reset()
    try { action(); println("PASS $name") }
    catch (error: Throwable) {
        failures += "$name: ${error.javaClass.simpleName}: ${error.message}"
        println("FAIL ${failures.last()}")
        error.stackTrace.take(4).forEach { println("  at $it") }
    } finally { Thread.interrupted(); BitmapFactory.reset() }
}
private fun png(width: Int, height: Int): ByteArray {
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    try {
        for (y in 0 until height) {
            val row = IntArray(width) { x -> (((x * 13 + y * 7) and 255) shl 16) or
                (((x / 5 + y * 11) and 255) shl 8) or ((x * 3 xor y * 17) and 255) }
            image.setRGB(0, y, width, 1, row, 0, width)
        }
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    } finally { image.flush() }
}

fun main(args: Array<String>) {
    ImageIO.setUseCache(false)
    root = File(args[0]).also { check(it.mkdirs() || it.isDirectory) }
    val filter = args.getOrNull(1).orEmpty()
    original = png(2048, 1536)
    thumbnail = png(24, 16)

    test("thumbnail exists plus original metadata still downloads full original", filter) {
        val tiny = file(thumbnail, "incoming-thumbnail")
        api.tokenPath = tiny.absolutePath
        val output = directory()
        bytes(prepare(msg(path = tiny.absolutePath), output))
        oneDownload()
        eq(WeChatApis.db.requests, listOf(123L), "native message looked up by message id")
        eq(api.bestCalls, 1, "try trusted native original first")
        eq(output.listFiles()!!.size, 1, "only validated full snapshot remains")
        expect(!File(api.requests.single().path).exists(), "native download temp removed after snapshot")
        expect(tiny.readBytes().contentEquals(thumbnail), "incoming thumbnail untouched")
    }
    test("bad medium token never used or downloaded when original CDN missing", filter) {
        val invalid = file(thumbnail.copyOf(40), "broken-medium")
        api.tokenPath = invalid.absolutePath
        failure(msg(big = "", path = "THUMBNAIL://bad-medium"))
        eq(api.tokenCalls, 0, "medium path API never invoked")
        eq(api.requests.size, 0, "medium/thumbnail CDN never requested")
    }
    test("trusted native full image preferred and copied independent of source", filter) {
        val native = file(original)
        api.bestPath = native.absolutePath
        val prepared = prepare(msg())
        bytes(prepared)
        expect(prepared.absolutePath != native.absolutePath, "always own a stable snapshot")
        native.writeBytes(thumbnail)
        bytes(prepared)
        eq(api.requests.size, 0, "cached exact-length native original avoids CDN")
        eq(api.downloadReadyCalls, 0, "cached original does not require downloader")
        eq(api.tokenCalls, 0, "thumbnail path ignored")
    }
    test("trusted native HD parent works with no original CDN metadata", filter) {
        api.bestPath = file(original).absolutePath
        bytes(prepare(msg(big = "", key = "", hd = 0)))
        eq(api.requests.size, 0, "native original survives absent CDN metadata")
    }
    test("native source trust is not a pixel-size heuristic", filter) {
        api.bestPath = file(thumbnail).absolutePath
        bytes(prepare(msg(big = "", hd = thumbnail.size)), thumbnail)
        eq(api.requests.size, 0, "legitimate small native original retained")
    }
    test("native valid HD parent with short hdlength mismatch fetches original", filter) {
        api.bestPath = file(thumbnail).absolutePath
        bytes(prepare(msg()))
        oneDownload()
    }
    test("native trailing bytes hdlength mismatch fetches original", filter) {
        api.bestPath = file(original + byteArrayOf(1, 2, 3)).absolutePath
        bytes(prepare(msg()))
        oneDownload()
    }
    test("native corruption with intact header fails full sampled decode", filter) {
        val damaged = original.copyOf()
        java.util.Arrays.fill(damaged, 41, damaged.size, 0.toByte())
        api.bestPath = file(damaged).absolutePath
        bytes(prepare(msg()))
        oneDownload()
        expect(BitmapFactory.decodes.count { !it.boundsOnly } >= 2, "bad header-only native and original both undergo real decode")
    }
    test("native unreadable missing source fetches original", filter) {
        api.bestPath = File(directory(), "absent.png").absolutePath
        bytes(prepare(msg()))
        oneDownload()
    }
    test("no original gives actionable retry instead of medium fallback", filter) {
        api.tokenPath = file(thumbnail).absolutePath
        val error = failure(msg(big = "", hd = 0))
        expect(error.message!!.contains("先点开原图") && error.message!!.contains("重试"), "actionable open-original guidance")
        eq(api.tokenCalls, 0, "no token fallback")
        eq(api.requests.size, 0, "no medium CDN fallback")
    }
    test("incoming absolute path is not an original credential", filter) {
        val originalPath = file(original).absolutePath
        api.tokenPath = originalPath
        failure(msg(path = originalPath, big = "", hd = 0))
        eq(api.tokenCalls, 0, "incoming path never resolved")
    }
    test("outgoing explicit absolute source copied without CDN metadata", filter) {
        val source = file(original)
        bytes(prepare(msg(path = source.absolutePath, send = 1, big = "", key = "", hd = 0, id = 0)))
        eq(api.bestCalls, 0, "no native lookup for absent message id")
        eq(api.requests.size, 0, "self absolute source avoids CDN")
    }
    test("outgoing relative token is not trusted source", filter) {
        api.tokenPath = file(original).absolutePath
        failure(msg(path = "relative-image-token", send = 1, big = "", hd = 0))
        eq(api.tokenCalls, 0, "self token resolver also excluded")
    }
    test("unknown direction does not trust absolute path", filter) {
        failure(msg(path = file(original).absolutePath, send = 2, big = "", hd = 0))
    }
    test("outgoing absolute incomplete source falls through to original CDN", filter) {
        bytes(prepare(msg(path = file(thumbnail).absolutePath, send = 1)))
        oneDownload()
    }
    test("native is preferred over arbitrary outgoing absolute source", filter) {
        api.bestPath = file(original).absolutePath
        bytes(prepare(msg(path = file(thumbnail).absolutePath, send = 1, hd = 0)))
        eq(api.requests.size, 0, "trusted native source wins")
    }
    test("original URL without AES key does not downgrade", filter) {
        failure(msg(key = ""))
        eq(api.requests.size, 0, "missing original key never submits CDN")
        eq(api.tokenCalls, 0, "missing key never resolves thumbnail")
    }
    test("downloader unavailable gives original retry guidance", filter) {
        api.canDownload = false
        failure(msg())
        eq(api.requests.size, 0, "unavailable CDN never submits")
    }
    test("download submission failure cleans temp and never downgrades", filter) {
        api.submit = false
        failure(msg())
        oneDownload()
    }
    test("original CDN failure cleans temp and never tries medium", filter) {
        api.downloadError = true
        failure(msg())
        oneDownload()
    }
    test("download success shorter than hdlength rejected", filter) {
        api.payload = thumbnail
        failure(msg())
        oneDownload()
    }
    test("download success larger than hdlength rejected", filter) {
        api.payload = original + byteArrayOf(1)
        failure(msg())
        oneDownload()
    }
    test("header-only CDN image rejected by actual decode", filter) {
        api.payload = original.copyOf(40)
        failure(msg(hd = 40))
        oneDownload(40)
        expect(BitmapFactory.decodes.any { !it.boundsOnly }, "header dimensions alone never accepted")
    }
    test("empty CDN image rejected", filter) {
        api.payload = byteArrayOf()
        failure(msg(hd = 0))
        oneDownload(0)
    }
    test("original hdlength above 20MiB rejected before native work", filter) {
        api.bestPath = file(original).absolutePath
        failure(msg(hd = (LIMIT + 1).toInt()), text = "20MB")
        eq(api.bestCalls, 0, "declared oversize rejected before resolving native")
        eq(api.requests.size, 0, "declared oversize avoids network")
    }
    test("native unknown length above 20MiB rejected without copying", filter) {
        val oversized = File(directory(), "oversized.png")
        RandomAccessFile(oversized, "rw").use { it.write(thumbnail); it.setLength(LIMIT + 1) }
        api.bestPath = oversized.absolutePath
        failure(msg(hd = 0), text = "20MB")
        eq(api.requests.size, 0, "oversized native fails before network")
    }
    test("download unknown length above 20MiB rejected", filter) {
        api.payload = thumbnail.copyOf((LIMIT + 1).toInt())
        failure(msg(hd = 0), text = "20MB")
        oneDownload(0)
    }
    test("exact 20MiB preserves all encoded bytes at accepted boundary", filter) {
        val edge = thumbnail.copyOf(LIMIT.toInt())
        api.bestPath = file(edge).absolutePath
        bytes(prepare(msg(hd = LIMIT.toInt())), edge)
        eq(api.requests.size, 0, "20MiB boundary accepted")
    }
    test("high resolution validation is sampled but output bytes remain full", filter) {
        api.bestPath = file(original).absolutePath
        bytes(prepare(msg()))
        val decoded = BitmapFactory.decodes.filter { !it.boundsOnly }
        expect(decoded.isNotEmpty() && decoded.all { it.width == 2048 && it.height == 1536 && it.sample > 1 }, "real sampled validation sees original dimensions")
    }
    test("new output directory created and source remains byte identical", filter) {
        api.bestPath = file(original).absolutePath
        val newDir = File(directory(), "created-on-demand")
        bytes(prepare(msg(), newDir))
        expect(newDir.isDirectory, "missing output directory created")
    }
    test("source mutation after copying never changes prepared snapshot", filter) {
        val native = file(original)
        api.bestPath = native.absolutePath
        BitmapFactory.beforeDecodeFile = { _, options ->
            if (options?.inJustDecodeBounds == true) native.writeBytes(thumbnail)
        }
        bytes(prepare(msg()))
        // Native mutation after the completed copy cannot change the owned full-byte snapshot.
        eq(api.requests.size, 0, "stable copy independent of later native mutation")
    }
    test("missing image API is actionable", filter) {
        WeChatApis.mediaReady = false
        failure(msg())
        eq(api.requests.size, 0, "no network without image API")
    }
    test("database unavailable still downloads original metadata", filter) {
        WeChatApis.databaseReady = false
        bytes(prepare(msg()))
        oneDownload()
    }
    test("pre-interrupted worker stops before native or download access", filter) {
        val error = AtomicReference<Throwable?>()
        val restored = AtomicReference(false)
        val output = directory()
        val worker = Thread {
            Thread.currentThread().interrupt()
            try { prepare(msg(), output) } catch (failure: Throwable) { error.set(failure); restored.set(Thread.currentThread().isInterrupted) }
        }
        worker.start(); worker.join(2000)
        expect(!worker.isAlive && error.get() is InterruptedIOException, "pre-interrupt aborts promptly")
        expect(restored.get(), "interrupt flag preserved")
        eq(api.bestCalls, 0, "pre-interrupt skips native lookup")
        eq(api.requests.size, 0, "pre-interrupt skips download")
        expect(output.listFiles().orEmpty().isEmpty(), "pre-interrupt creates no snapshot")
    }
    test("interrupt pending CDN wait terminates and late callback cleans download", filter) {
        api.pending = true
        val output = directory()
        val error = AtomicReference<Throwable?>()
        val interrupted = AtomicReference(false)
        val worker = Thread {
            try { prepare(msg(), output) }
            catch (failure: Throwable) { error.set(failure); interrupted.set(Thread.currentThread().isInterrupted) }
        }
        worker.start()
        try {
            expect(api.submitted.await(2, TimeUnit.SECONDS), "CDN request entered wait")
            val start = System.nanoTime()
            worker.interrupt(); worker.join(2000)
            expect(!worker.isAlive, "cancel interrupts 45-second CDN wait")
            expect((System.nanoTime() - start) / 1_000_000 < 2000, "cancel completes promptly")
            expect(error.get() is InterruptedIOException && interrupted.get(), "wait preserves cancellation flag and reason")
            expect(output.listFiles().orEmpty().isEmpty(), "cancel removes pending owned download")
            api.completeLate(original)
            expect(output.listFiles().orEmpty().isEmpty(), "late native success never resurrects a cancelled original")
            oneDownload()
        } finally { worker.interrupt(); worker.join(2000) }
    }
    test("original CDN deadline remains bounded to 45 seconds", filter) {
        api.pending = true
        val output = directory()
        val start = System.nanoTime()
        val error = failure(msg(), output, "超时")
        val elapsed = (System.nanoTime() - start) / 1_000_000
        expect(elapsed in 44_000..50_000, "native CDN wait is 45 seconds, actual ${elapsed}ms")
        expect(error.message!!.contains("先点开原图"), "timeout retains original retry action")
        api.completeLate(original)
        expect(output.listFiles().orEmpty().isEmpty(), "late timeout callback cleans owned native download")
        oneDownload()
    }
    test("interrupt during sampled validation cleans owned snapshot", filter) {
        api.bestPath = file(original).absolutePath
        val output = directory()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val error = AtomicReference<Throwable?>()
        BitmapFactory.beforeDecodeFile = { _, options ->
            if (options?.inJustDecodeBounds == false) {
                entered.countDown()
                try { release.await() } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            }
        }
        val worker = Thread { try { prepare(msg(), output) } catch (failure: Throwable) { error.set(failure) } }
        worker.start()
        try {
            expect(entered.await(3, TimeUnit.SECONDS), "validation enters real sampled decode")
            worker.interrupt(); release.countDown(); worker.join(2000)
            expect(!worker.isAlive && error.get() is InterruptedIOException, "cancelled validation exits without image result")
            expect(output.listFiles().orEmpty().isEmpty(), "cancelled validation snapshot removed")
            eq(api.requests.size, 0, "cancel never falls through to CDN")
        } finally { release.countDown(); worker.interrupt(); worker.join(2000) }
    }
    expect(cases > 0, "test filter matched cases")
    println("RESULT quote AI original source: $cases cases, $assertions assertions, ${failures.size} failures")
    if (failures.isNotEmpty()) throw AssertionError(failures.joinToString("\n"))
}
