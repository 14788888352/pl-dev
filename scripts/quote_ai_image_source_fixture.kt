package t.mma.hooks.items.quoteai

import android.graphics.BitmapFactory
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.media.WeChatImageApi.ImageDownloadInfo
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
    hd: Int = original.size, mid: String = "medium-cdn", key: String = "aes-secret", id: Long = 123,
    normal: Int = 0) = WeChatMessage(
    id, 987, 3, 2, send, 1, "room@chatroom",
    "<msg><img md5=\"image-md5\" cdnbigimgurl=\"$big\" cdnmidimgurl=\"$mid\" cdnthumburl=\"thumbnail-cdn\" aeskey=\"$key\" hdlength=\"$hd\" length=\"$normal\" /></msg>",
    path, "", "", 0
)
private fun prepare(message: WeChatMessage, output: File = directory(), quotedContent: String = "") =
    QuoteAiImageSource.prepare(message, output, quotedImageContent = quotedContent)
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
private fun failure(message: WeChatMessage, output: File = directory(), text: String = "原图", quotedContent: String = ""): Throwable {
    val error = runCatching { prepare(message, output, quotedContent) }.exceptionOrNull()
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
    test("bad medium token never used or downloaded when declared original CDN missing", filter) {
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
        api.nativeLength = original.size.toLong()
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
        expect(error.message!!.contains("重试") && !error.message!!.contains("先点开原图"), "automatic-original retry guidance never requires gallery preview")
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
        api.nativeLength = LIMIT + 1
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
        expect(error.message!!.contains("重试"), "timeout retains original retry action")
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

    test("native complete HD parent with absent XML length avoids CDN", filter) {
        api.nativeReady = true
        api.nativeLength = original.size.toLong()
        val source = file(original, "native-original")
        api.bestPath = source.absolutePath
        bytes(prepare(msg(hd = 0, big = "", key = "")))
        eq(api.nativeRequests.size, 0, "complete original avoids native resubmission")
        eq(api.requests.size, 0, "complete original avoids CDN")
        bytes(source)
    }
    test("native download starts with no original XML URL or AES and no gallery preview", filter) {
        api.nativeReady = true
        val source = File(directory(), "host-original.png")
        api.nativeBeforeDownload = { source.writeBytes(original);api.bestPath=source.absolutePath;api.nativeLength=original.size.toLong() }
        val progress = mutableListOf<String>()
        val prepared = QuoteAiImageSource.prepare(msg(hd = 0, big = "", key = ""), directory(), progress::add)
        bytes(prepared)
        eq(api.nativeRequests.size, 1, "single public message download")
        eq(api.requests.size, 0, "native download works without CDN metadata")
        expect(progress.any { it.contains("自动下载") }, "native download progress exposed")
        bytes(source)
    }
    test("native original pending never accepts cached medium with unknown hdlength", filter) {
        api.nativeReady = true
        val medium = file(thumbnail, "cached-medium")
        api.bestPath = medium.absolutePath
        val output = directory()
        val result = AtomicReference<File?>()
        val error = AtomicReference<Throwable?>()
        val worker = Thread { try { result.set(prepare(msg(hd = 0, big = "", key = ""), output)) } catch (failure:Throwable) { error.set(failure) } }
        worker.start()
        try {
            expect(api.nativeSubmitted.await(2, TimeUnit.SECONDS), "native original request admitted")
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (api.nativeStatusCalls.get() < 3) { expect(System.nanoTime() < deadline, "native worker enters bounded polling");Thread.yield() }
            expect(worker.isAlive && result.get() == null, "cached medium cannot end pending original wait")
            eq(api.bestCalls, 0, "medium path is not even resolved before HD completion")
            val source = file(original, "completed-host-original")
            api.bestPath = source.absolutePath;api.nativeLength = original.size.toLong()
            worker.join(3000)
            expect(!worker.isAlive && error.get() == null, "native completion releases background wait")
            bytes(result.get()!!)
            eq(api.requests.size, 0, "no CDN duplicate after native success")
            expect(medium.readBytes().contentEquals(thumbnail), "host medium cache untouched")
            eq(output.listFiles().orEmpty().size, 1, "only owned complete snapshot remains")
        } finally { worker.interrupt();worker.join(2000) }
    }
    test("unknown incoming cached source without native HD status uses full CDN", filter) {
        api.bestPath = file(thumbnail, "unknown-medium").absolutePath
        bytes(prepare(msg(hd = 0)))
        oneDownload(0)
        eq(api.bestCalls, 0, "unknown hdlength never trusts incoming medium")
    }
    test("quoted XML absolute imgpath reuses exact original before CDN", filter) {
        val source = file(original, "quoted-local-original")
        val quoted = "<msg><img imgpath=\"${source.absolutePath}\" /></msg>"
        bytes(prepare(msg(hd = original.size), quotedContent = quoted))
        eq(api.requests.size, 0, "quoted local original avoids CDN")
        eq(api.nativeRequests.size, 0, "transient quote avoids unrelated native download")
    }
    test("quoted XML imgpath tag reuses exact original before CDN", filter) {
        val source = file(original, "quoted-tag-original")
        val quoted = "<msg><img><imgpath>${source.absolutePath}</imgpath></img></msg>"
        bytes(prepare(msg(hd = original.size), quotedContent = quoted))
        eq(api.requests.size, 0, "quoted imgpath tag avoids CDN")
        eq(api.tokenCalls, 0, "absolute image path needs no token resolver")
    }
    test("quoted XML escaped imgpath resolves native original token", filter) {
        val source = file(original, "quoted-token-original")
        api.originalTokenPath = source.absolutePath
        val quoted = "&lt;msg&gt;&lt;img imgpath=&quot;original-vfs-token&quot; /&gt;&lt;/msg&gt;"
        bytes(prepare(msg(hd = original.size), quotedContent = quoted))
        eq(api.requests.size, 0, "resolved quoted original avoids CDN")
        eq(api.originalTokenCalls, 1, "quoted VFS token resolves through original-only lookup")
        eq(api.tokenCalls, 0, "generic medium/thumbnail resolver is bypassed")
    }
    test("quoted XML medium path cannot bypass missing HD length proof", filter) {
        val medium = file(thumbnail, "quoted-medium")
        val quoted = "<msg><img imgpath=\"${medium.absolutePath}\" /></msg>"
        failure(msg(big = "", key = "", hd = 0), quotedContent = quoted)
        eq(api.tokenCalls, 0, "unverified quoted medium token is not resolved")
        eq(api.requests.size, 0, "missing original metadata fails without download")
    }
    test("native submission refusal still downloads original CDN", filter) {
        api.nativeReady = true;api.nativeSubmit = false
        bytes(prepare(msg()))
        eq(api.nativeRequests.size, 1, "native original tried exactly once")
        oneDownload()
    }
    test("native cancellation preserves host cache and creates no late task snapshot", filter) {
        api.nativeReady = true
        val host = file(thumbnail, "host-owned-medium")
        api.bestPath = host.absolutePath
        val output = directory()
        val error = AtomicReference<Throwable?>()
        val worker = Thread { try { prepare(msg(hd = 0, big = "", key = ""), output) } catch (failure:Throwable) { error.set(failure) } }
        worker.start()
        try {
            expect(api.nativeSubmitted.await(2, TimeUnit.SECONDS), "native wait entered")
            worker.interrupt();worker.join(2000)
            expect(!worker.isAlive && error.get() is InterruptedIOException, "cancel stops native original wait promptly")
            expect(output.listFiles().orEmpty().isEmpty(), "cancel leaves no owned download/snapshot")
            expect(host.isFile && host.readBytes().contentEquals(thumbnail), "cancel never deletes WeChat-owned cache")
            host.writeBytes(original);api.nativeLength = original.size.toLong()
            expect(output.listFiles().orEmpty().isEmpty(), "late native success never resurrects canceled task")
            eq(api.requests.size, 0, "cancel never uploads or starts CDN fallback")
        } finally { worker.interrupt();worker.join(2000) }
    }
    test("pending native starts independent original CDN immediately", filter) {
        api.nativeReady = true
        api.bestPath = file(thumbnail, "still-medium").absolutePath
        val output = directory()
        val progress = mutableListOf<String>()
        val start = System.nanoTime()
        val prepared = QuoteAiImageSource.prepare(msg(), output, progress::add)
        val elapsed = (System.nanoTime() - start) / 1_000_000
        expect(elapsed < 2000, "native pending never delays ready CDN, actual ${elapsed}ms")
        bytes(prepared)
        eq(api.nativeRequests.size, 1, "single native original attempt")
        oneDownload()
        expect(progress.any { it.contains("自动下载") }, "automatic-original progress is visible")
        eq(output.listFiles().orEmpty().size, 1, "only complete snapshot retained after CDN win")
    }
    test("native-ready cache with missing HD parent reuses exact XML original length", filter) {
        api.nativeReady = true
        api.bestPath = file(original, "complete-cached-original").absolutePath
        api.nativeLength = 0
        val start = System.nanoTime()
        bytes(prepare(msg()))
        expect((System.nanoTime() - start) / 1_000_000 < 2000, "complete cached original returns promptly")
        eq(api.nativeRequests.size, 0, "complete original avoids duplicate native scene")
        eq(api.requests.size, 0, "complete original avoids CDN")
    }
    test("stale HD metadata does not veto a complete exact XML original", filter) {
        api.nativeReady = true
        api.nativeLength = thumbnail.size.toLong()
        api.bestPath = file(original).absolutePath
        bytes(prepare(msg()))
        eq(api.nativeRequests.size, 0, "exact cached original takes priority over stale HD status")
        eq(api.requests.size, 0, "stale status does not force redownload")
    }
    test("original-only token can recover complete original when best path is medium", filter) {
        api.nativeReady = true
        api.bestPath = file(thumbnail, "host-medium").absolutePath
        api.originalTokenPath = file(original, "host-original-token").absolutePath
        bytes(prepare(msg()))
        expect(api.originalTokenCalls > 0, "original-only token branch consulted")
        eq(api.tokenCalls, 0, "generic thumbnail/medium resolver excluded")
        eq(api.nativeRequests.size, 0, "token original avoids native download")
        eq(api.requests.size, 0, "token original avoids CDN")
    }
    test("original token refresh can complete same materialized best path", filter) {
        val shared = file(thumbnail, "same-vfs-materialized-path")
        api.bestPath = shared.absolutePath
        api.originalTokenPath = shared.absolutePath
        api.beforeOriginalToken = { shared.writeBytes(original) }
        bytes(prepare(msg()))
        eq(api.requests.size, 0, "fresh original at same path avoids CDN")
        eq(api.nativeRequests.size, 0, "fresh original at same path avoids native download")
    }
    test("incoming absolute cache is usable only with exact original length", filter) {
        val source = file(original)
        bytes(prepare(msg(path = source.absolutePath)))
        eq(api.nativeRequests.size, 0, "complete exact absolute cache avoids native request")
        eq(api.requests.size, 0, "complete exact absolute cache avoids CDN")
        bytes(source)
    }
    test("original-only token never accepts partial or thumbnail files", filter) {
        api.nativeReady = true
        api.originalTokenPath = file(thumbnail, "partial-token").absolutePath
        bytes(prepare(msg()))
        oneDownload()
        expect(api.originalTokenCalls > 0, "candidate original path checked against exact HD length")
    }
    test("unknown original length does not trust original-only token", filter) {
        api.originalTokenPath = file(thumbnail, "unknown-token").absolutePath
        bytes(prepare(msg(hd = 0)))
        oneDownload(0)
        eq(api.originalTokenCalls, 0, "token without independent original length stays untrusted")
    }
    test("native winner cleans owned pending CDN and its late success", filter) {
        api.nativeReady = true
        api.pending = true
        val host = file(original, "host-original")
        api.beforeDownload = { api.bestPath = host.absolutePath; api.nativeLength = original.size.toLong() }
        val output = directory()
        bytes(prepare(msg(), output))
        eq(api.nativeRequests.size, 1, "native original requested once")
        oneDownload()
        expect(!File(api.requests.single().path).exists(), "pending CDN removed after native wins")
        api.completeLate(original)
        eq(output.listFiles().orEmpty().size, 1, "late CDN callback leaves only validated snapshot")
        bytes(host)
    }
    test("CDN error still allows native original to win", filter) {
        api.nativeReady = true
        api.downloadError = true
        val host = file(original, "host-original-after-CDN-error")
        api.beforeDownload = { api.bestPath = host.absolutePath; api.nativeLength = original.size.toLong() }
        bytes(prepare(msg()))
        oneDownload()
        bytes(host)
    }
    test("cancel racing native and CDN cleans late success and preserves host cache", filter) {
        api.nativeReady = true
        api.pending = true
        val host = file(thumbnail, "host-medium")
        api.bestPath = host.absolutePath
        val output = directory()
        val error = AtomicReference<Throwable?>()
        val worker = Thread { try { prepare(msg(), output) } catch (failure: Throwable) { error.set(failure) } }
        worker.start()
        try {
            expect(api.submitted.await(2, TimeUnit.SECONDS), "CDN starts while native is pending")
            worker.interrupt(); worker.join(2000)
            expect(!worker.isAlive && error.get() is InterruptedIOException, "racing downloads cancel promptly")
            expect(output.listFiles().orEmpty().isEmpty(), "cancel removes owned download and snapshots")
            api.completeLate(original)
            expect(output.listFiles().orEmpty().isEmpty(), "late CDN cannot resurrect cancelled task")
            expect(host.readBytes().contentEquals(thumbnail), "cancel preserves host-owned cache")
        } finally { worker.interrupt(); worker.join(2000) }
    }
    test("native and CDN share one 45 second deadline", filter) {
        api.nativeReady = true
        api.pending = true
        api.bestPath = file(thumbnail, "pending-medium").absolutePath
        val output = directory()
        val start = System.nanoTime()
        failure(msg(), output, "超时")
        val elapsed = (System.nanoTime() - start) / 1_000_000
        expect(elapsed in 44_000..50_000, "both pending have one 45 second budget, actual ${elapsed}ms")
        eq(api.nativeRequests.size, 1, "one native submission")
        oneDownload()
        api.completeLate(original)
        expect(output.listFiles().orEmpty().isEmpty(), "late shared-deadline callback cleaned")
    }

    test("group incoming prefix preserves HD XML and original CDN arguments", filter) {
        val base = msg()
        val incoming = WeChatMessage(base.msgId, base.msgSvrId, 3, 2, 0, 1, base.talker,
            "wxid_other:\n${base.content}", base.imagePath, "", "", 0)
        eq(incoming.sendTalker(), "wxid_other", "group sender extracted before image parse")
        eq(incoming.getImageMsg()!!.bigLength, original.size, "group prefix does not hide HD length")
        bytes(prepare(incoming)); oneDownload()
    }
    test("normal-only complete received row uses full local image immediately", filter) {
        val source = file(original, "received-normal")
        api.nativeInfo = ImageDownloadInfo(17, 0, original.size.toLong(), original.size.toLong(), 0, 0)
        api.bestPath = source.absolutePath
        val progress = mutableListOf<String>()
        val start = System.nanoTime()
        bytes(QuoteAiImageSource.prepare(msg(hd = 0, big = "", normal = original.size), directory(), progress::add))
        expect((System.nanoTime() - start) / 1_000_000 < 2000, "complete normal never enters 45-second HD wait")
        expect(progress.any { it.contains("发送者未上传原图") }, "normal quality explained")
        eq(api.nativeRequests.size, 0, "complete normal avoids native scene")
        eq(api.requests.size, 0, "complete normal avoids CDN")
    }
    test("normal-only complete native row supplies missing XML length", filter) {
        api.nativeInfo = ImageDownloadInfo(17, 0, original.size.toLong(), original.size.toLong(), 0, 0)
        api.bestPath = file(original, "normal-without-xml-length").absolutePath
        bytes(prepare(msg(hd = 0, big = "", key = "", normal = 0)))
        eq(api.requests.size, 0, "verified normal length works independently of XML")
    }
    test("normal-only transient group image downloads normal CDN without database", filter) {
        WeChatApis.databaseReady = false
        val incoming = WeChatMessage.fromTransient("room@chatroom", "wxid_other",
            "<msg><img md5=\"image-md5\" cdnmidimgurl=\"medium-cdn\" cdnthumburl=\"thumbnail-cdn\" aeskey=\"aes-secret\" hdlength=\"0\" length=\"${original.size}\" cdnthumblength=\"${thumbnail.size}\" /></msg>",
            1, false, 3, 987)
        bytes(prepare(incoming))
        val request = api.requests.single()
        eq(request.url, "medium-cdn", "normal-only requests the full normal URL")
        eq(request.type, 2, "normal CDN fileType=2")
        eq(request.length, original.size, "normal download uses length, never thumb length")
        eq(api.nativeRequests.size, 0, "transient image needs no native local id")
        eq(api.tokenCalls, 0, "generic thumbnail resolver excluded")
    }
    test("normal-only native request uses mode zero and waits for complete received row", filter) {
        api.nativeReady = true
        api.nativeInfo = ImageDownloadInfo(17, 0, 10, original.size.toLong(), 0, 0)
        val source = file(thumbnail, "partial-normal")
        api.bestPath = source.absolutePath
        api.nativeBeforeDownload = {
            source.writeBytes(original)
            api.nativeInfo = ImageDownloadInfo(17, 0, original.size.toLong(), original.size.toLong(), 0, 0)
        }
        bytes(prepare(msg(hd = 0, big = "", key = "", normal = original.size)))
        eq(api.nativeModes.toList(), listOf(false), "normal-only submits mode zero policy")
        eq(api.requests.size, 0, "native normal success avoids CDN")
    }
    test("normal-only token selects normal branch with full length proof", filter) {
        api.nativeInfo = ImageDownloadInfo(17, 0, original.size.toLong(), original.size.toLong(), 0, 0)
        api.bestPath = file(thumbnail, "normal-thumb").absolutePath
        api.originalTokenPath = file(thumbnail, "wrong-HD-branch").absolutePath
        api.normalTokenPath = file(original, "full-normal-token").absolutePath
        bytes(prepare(msg(hd = 0, big = "", normal = original.size)))
        eq(api.imageTokenModes.toList(), listOf(false), "normal-only selects exactly false branch")
        eq(api.originalTokenCalls, 0, "normal-only does not select HD token")
        eq(api.requests.size, 0, "normal token avoids download")
    }
    test("normal-only thumbnail CDN result fails exact full normal length", filter) {
        api.payload = thumbnail
        failure(msg(hd = 0, big = "", normal = original.size), text = "完整图片")
        eq(api.requests.single().type, 2, "normal URL has normal type")
        eq(api.requests.single().url, "medium-cdn", "thumb URL is never downloaded")
    }
    test("normal-only partial row never accepts leftover full-size cache", filter) {
        api.nativeInfo = ImageDownloadInfo(17, 0, original.size - 1L, original.size.toLong(), 0, 0)
        api.bestPath = file(original, "stale-complete-looking-normal").absolutePath
        bytes(prepare(msg(hd = 0, big = "", normal = original.size)))
        eq(api.bestCalls, 0, "partial normal status prevents cached-file acceptance")
        eq(api.requests.single().type, 2, "full normal CDN can complete independently of host partial status")
    }
    test("declared HD never downgrades to complete received normal", filter) {
        api.nativeInfo = ImageDownloadInfo(17, 0, thumbnail.size.toLong(), thumbnail.size.toLong(), 0, 0)
        api.bestPath = file(thumbnail, "complete-normal-with-declared-HD").absolutePath
        bytes(prepare(msg(normal = thumbnail.size))); oneDownload()
        eq(api.imageTokenModes.size, 0, "HD never asks normal token")
    }
    test("complete HD parent without XML length resolves original-only token", filter) {
        api.nativeInfo = ImageDownloadInfo(17, 29, thumbnail.size.toLong(), thumbnail.size.toLong(),
            original.size.toLong(), original.size.toLong())
        api.bestPath = file(thumbnail, "best-is-normal").absolutePath
        api.originalTokenPath = file(original, "complete-HD-token").absolutePath
        bytes(prepare(msg(hd = 0, big = "", key = "", normal = thumbnail.size)))
        expect(api.originalTokenCalls > 0, "HD parent independently proves token length")
        eq(api.requests.size, 0, "verified HD token avoids duplicate download")
        eq(api.imageTokenModes.size, 0, "HD does not ask normal token")
    }
    test("quoted image XML supplements absent original metadata after group prefix", filter) {
        val base = msg(hd = 0, big = "", mid = "", key = "", normal = 0)
        val quoted = "wxid_other:\n&lt;msg&gt;&lt;img md5=&quot;image-md5&quot; cdnbigimgurl=&quot;original-cdn&quot; aeskey=&quot;aes-secret&quot; hdlength=&quot;${original.size}&quot; /&gt;&lt;/msg&gt;"
        bytes(prepare(base, quotedContent = quoted)); oneDownload()
    }
    test("primary image metadata wins over contradictory quoted metadata", filter) {
        val fallback = "<msg><img cdnbigimgurl=\"wrong-cdn\" aeskey=\"wrong-key\" hdlength=\"1\" /></msg>"
        bytes(prepare(msg(), quotedContent = fallback)); oneDownload()
    }
    test("overflowing HD XML length cannot become unknown and bypass image limit", filter) {
        val incoming = WeChatMessage(123, 987, 3, 2, 0, 1, "room@chatroom",
            "wxid_other:\n<msg><img cdnbigimgurl=\"original-cdn\" aeskey=\"aes-secret\" hdlength=\"999999999999999999999999\" /></msg>", "", "", "", 0)
        failure(incoming, text = "20MB")
        eq(api.requests.size, 0, "oversized declared original never downloads")
    }
    test("CDN failure preserves sanitized native error code", filter) {
        api.downloadError = true
        api.downloadErrorMessage = "CDN下载失败 errorCode=-510305 aes-secret original-cdn"
        val error = failure(msg())
        expect(error.message!!.contains("-510305"), "native CDN code identifies failure without credentials")
    }
    test("outgoing normal metadata retains original-only source policy", filter) {
        api.bestPath = file(thumbnail, "outgoing-unknown-normal").absolutePath
        val source = file(original, "outgoing-source")
        bytes(prepare(msg(send = 1, path = source.absolutePath, hd = 0, big = "", key = "", normal = thumbnail.size)), thumbnail)
        eq(api.imageTokenModes.size, 0, "outgoing does not enter received normal token branch")
    }

    expect(cases > 0, "test filter matched cases")
    println("RESULT quote AI original source: $cases cases, $assertions assertions, ${failures.size} failures")
    if (failures.isNotEmpty()) throw AssertionError(failures.joinToString("\n"))
}
