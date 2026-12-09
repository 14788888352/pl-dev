package t.mma.hooks.items.quoteai

import android.graphics.BitmapFactory
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.media.WeChatImageApi.ImageDownloadInfo
import t.mma.hooks.api.media.WeChatImageApi.ImageSourceInfo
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
// Strict-original regression defaults to outgoing; received-policy cases opt in with send=0.
private fun msg(path: String = "THUMBNAIL://message-token", send: Int = 1, big: String = "original-cdn",
    hd: Int = original.size, mid: String = "medium-cdn", key: String = "aes-secret", id: Long = 123,
    normal: Int = 0, thumbKey: String = "", thumbLength: Int = 0, thumb: String = "thumbnail-cdn") = WeChatMessage(
    id, 987, 3, 2, send, 1, "room@chatroom",
    "<msg><img md5=\"image-md5\" cdnbigimgurl=\"$big\" cdnmidimgurl=\"$mid\" cdnthumburl=\"$thumb\" aeskey=\"$key\" cdnthumbaeskey=\"$thumbKey\" hdlength=\"$hd\" length=\"$normal\" cdnthumblength=\"$thumbLength\" /></msg>",
    path, "", "", 0
)
private fun prepare(message: WeChatMessage, output: File = directory(), quotedContent: String = "",
    timeoutMillis: Long = if (message.isIncoming()) 1_400 else 45_000) =
    QuoteAiImageSource.prepare(message, output, quotedImageContent = quotedContent, timeoutMillis = timeoutMillis)
private fun received(message: WeChatMessage, output: File = directory(), progress: (String) -> Unit = {},
    timeoutMillis: Long = 1_400, quotedContent: String = "") =
    QuoteAiImageSource.prepare(message, output, progress, quotedContent, timeoutMillis)
private fun sourceInfo(originalPath: String = "", normalPath: String = "", thumbPath: String = "",
    originalMetadata: String = "", normalMetadata: String = "", secondaryPath: String = "") =
    ImageSourceInfo(originalPath, normalPath, secondaryPath, thumbPath, originalMetadata, normalMetadata)
private class PendingPrepare(val message: WeChatMessage, val output: File = directory(),
    val timeoutMillis: Long = 2_000, val progress: (String) -> Unit = {}) {
    val result = AtomicReference<File?>()
    val error = AtomicReference<Throwable?>()
    val thread = Thread { try { result.set(received(message, output, progress, timeoutMillis)) } catch (failure: Throwable) { error.set(failure) } }
    fun start() = apply { thread.start() }
    fun await(timeout: Long = 3_000): File {
        thread.join(timeout)
        expect(!thread.isAlive, "controlled image worker completes")
        expect(error.get() == null, "controlled image worker succeeds: ${error.get()}")
        return result.get() ?: error("controlled image worker returned no file")
    }
    fun close() { thread.interrupt(); thread.join(2_000) }
}
private fun bytes(file: File, expected: ByteArray = original) {
    expect(file.isFile, "prepared image exists")
    expect(file.readBytes().contentEquals(expected), "prepared snapshot retains every source byte unchanged")
}
private fun oneDownload(length: Int = original.size, strict: Boolean = true) {
    eq(api.requests.size, 1, "single original download")
    val request = api.requests.single()
    eq(request.url, "original-cdn", "only original CDN requested")
    eq(request.type, 1, "native original fileType=1")
    eq(request.length, length, "native original hdlength")
    eq(request.key, "aes-secret", "original AES key")
    eq(request.md5, "image-md5", "original md5")
    if (strict) eq(api.tokenCalls, 0, "medium/thumbnail resolver never called")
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
private fun finalProgress(progress: List<String>, label: String, data: ByteArray = original, width: Int = 2048, height: Int = 1536) {
    eq(progress.filter { it.startsWith("源图：") }, listOf("源图：$label · ${width}×${height} · ${(data.size + 1023) / 1024}KB"), "one final source quality/dimensions/ceil-KB report")
}
private fun noThumb() = expect(api.requests.none { it.type == 3 }, "thumbnail CDN fileType=3 is never submitted")
private fun incomingFailure(message: WeChatMessage, output: File = directory(), timeoutMillis: Long = 500,
    quotedContent: String = ""): Throwable {
    val error = runCatching { received(message, output, timeoutMillis = timeoutMillis, quotedContent = quotedContent) }.exceptionOrNull()
    expect(error is IOException, "incoming missing/invalid complete image fails with IO: $error")
    expect(output.listFiles().orEmpty().isEmpty(), "incoming failure removes every owned task file")
    noThumb()
    return error!!
}
private fun metadata(big: String = "", mid: String = "", key: String = "", hd: Int = 0, normal: Int = 0) =
    "<msg><img md5=\"parent-md5\" cdnbigimgurl=\"$big\" cdnmidimgurl=\"$mid\" aeskey=\"$key\" hdlength=\"$hd\" length=\"$normal\" /></msg>"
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
    test("unknown direction absolute path is not an original credential", filter) {
        val originalPath = file(original).absolutePath
        api.tokenPath = originalPath
        failure(msg(path = originalPath, send = 2, big = "", hd = 0))
        eq(api.tokenCalls, 0, "unknown-direction path never resolved")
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
    test("outgoing quoted escaped imgpath resolves original-only token", filter) {
        api.originalTokenPath = file(original, "quoted-token-original").absolutePath
        bytes(prepare(msg(), quotedContent = "&lt;msg&gt;&lt;img imgpath=&quot;original-vfs-token&quot; /&gt;&lt;/msg&gt;"))
        eq(api.requests.size, 0, "resolved quoted original avoids CDN")
        expect(api.originalTokenCalls > 0, "original-only token consulted")
        eq(api.tokenCalls, 0, "generic resolver excluded for outgoing")
    }
    test("outgoing quoted absolute imgpath tag reuses exact original", filter) {
        val source = file(original, "quoted-original")
        bytes(prepare(msg(), quotedContent = "<msg><img><imgpath>${source.absolutePath}</imgpath></img></msg>"))
        eq(api.requests.size, 0, "quoted exact original avoids CDN")
    }
    test("outgoing native winner cleans pending CDN and late success", filter) {
        api.nativeReady = true; api.pending = true
        val host = file(original, "outgoing-host-original")
        api.beforeDownload = { api.bestPath = host.absolutePath; api.nativeLength = original.size.toLong() }
        val output = directory()
        bytes(prepare(msg(), output)); oneDownload()
        expect(!File(api.requests.single().path).exists(), "pending owned CDN removed after native win")
        api.completeLate(original)
        eq(output.listFiles().orEmpty().size, 1, "late CDN leaves only validated original snapshot")
        bytes(host)
    }
    test("outgoing original token refresh can complete same materialized path", filter) {
        val shared = file(thumbnail, "refreshed-original")
        api.bestPath = shared.absolutePath; api.originalTokenPath = shared.absolutePath
        api.beforeOriginalToken = { shared.writeBytes(original) }
        bytes(prepare(msg()))
        eq(api.requests.size, 0, "refreshed exact original avoids network")
    }
    test("unknown direction keeps original-only CDN with normal and thumb metadata", filter) {
        api.failingUrls += "original-cdn"
        failure(msg(send = 2, normal = original.size, thumbKey = "thumb-secret", thumbLength = thumbnail.size))
        oneDownload()
    }
    test("outgoing normal metadata retains original-only source policy", filter) {
        api.bestPath = file(thumbnail, "outgoing-native-source").absolutePath
        bytes(prepare(msg(hd = 0, big = "", key = "", normal = thumbnail.size)), thumbnail)
        eq(api.imageTokenModes.size, 0, "outgoing does not enter received normal token branch")
        eq(api.tokenCalls, 0, "outgoing never uses generic preview resolver")
    }

    test("incoming thumbnail cache never blocks original download", filter) {
        val host = file(thumbnail)
        api.bestPath = host.absolutePath; api.sourceInfo = sourceInfo(thumbPath = host.absolutePath)
        val progress = mutableListOf<String>()
        bytes(received(msg(send = 0, path = host.absolutePath), progress = progress::add))
        eq(api.requests.map { it.type }, listOf(1), "only FULLSIZE is requested")
        finalProgress(progress, "高清原图"); bytes(host, thumbnail)
    }
    test("incoming complete normal cache waits for delayed original CDN", filter) {
        val host = file(thumbnail)
        api.bestPath = host.absolutePath; api.sourceInfo = sourceInfo(normalPath = host.absolutePath)
        api.pending = true
        val worker = PendingPrepare(msg(send = 0, normal = thumbnail.size)).start()
        try {
            expect(api.submitted.await(2, TimeUnit.SECONDS), "original CDN submitted despite normal cache")
            expect(worker.result.get() == null, "normal cache was never handed off")
            api.completeLate(original)
            bytes(worker.await()); bytes(host, thumbnail)
            eq(api.nativeModes.size, 0, "native unavailable does not invent normal request")
        } finally { worker.close() }
    }
    test("incoming HD failure never falls back to normal or thumbnail", filter) {
        val host = file(thumbnail)
        api.sourceInfo = sourceInfo(normalPath = host.absolutePath, thumbPath = host.absolutePath)
        api.bestPath = host.absolutePath; api.failingUrls += "original-cdn"
        incomingFailure(msg(send = 0, normal = thumbnail.size, thumbKey = "thumb-secret"))
        eq(api.requests.map { it.type }, listOf(1), "type2/type3 are excluded even after original failure")
        bytes(host, thumbnail)
    }
    test("incoming pending HD times out rather than returning normal", filter) {
        val host = file(thumbnail); api.bestPath = host.absolutePath
        api.sourceInfo = sourceInfo(normalPath = host.absolutePath)
        api.pending = true
        val output = directory(); val start = System.nanoTime()
        val error = incomingFailure(msg(send = 0, normal = thumbnail.size), output, 450)
        expect(error.message.orEmpty().contains("超时"), "original timeout is visible")
        expect((System.nanoTime() - start) / 1_000_000 in 350..2000, "single shared 450ms budget")
        api.completeLate(original); expect(output.listFiles().orEmpty().isEmpty(), "late original cleans target")
    }
    test("incoming unknown-only preview is rejected", filter) {
        val host = file(thumbnail); api.bestPath = host.absolutePath; api.originalTokenPath = host.absolutePath
        incomingFailure(msg(send = 0, hd = 0, big = "", mid = "", key = "", path = "raw-token"))
        eq(api.requests.size, 0, "missing original credentials never make a preview valid")
        bytes(host, thumbnail)
    }
    test("incoming only thumbnail credentials never use type3", filter) {
        incomingFailure(msg(send = 0, hd = 0, big = "", mid = "", key = "", thumbKey = "thumb-secret"))
        eq(api.requests.size, 0, "thumbnail URL/AES never submitted")
    }
    test("incoming native original gets no ordinary mode request", filter) {
        api.nativeReady = true; api.nativeSubmit = false; api.pending = true
        val host = file(thumbnail); api.sourceInfo = sourceInfo(normalPath = host.absolutePath)
        val worker = PendingPrepare(msg(send = 0, normal = thumbnail.size)).start()
        try {
            expect(api.submitted.await(2, TimeUnit.SECONDS), "CDN original supplements rejected native request")
            eq(api.nativeModes.toList(), listOf(true), "original mode only")
            api.completeLate(original); bytes(worker.await())
            eq(api.nativeNormalSubmitted.count, 1L, "forced normal never called")
        } finally { worker.close() }
    }
    test("incoming native rejection still tries original CDN", filter) {
        api.nativeReady = true; api.nativeOriginalError = IOException("aes-secret /private original-cdn")
        bytes(prepare(msg(send = 0)))
        eq(api.nativeModes.toList(), listOf(true), "native exception never causes normal download")
        eq(api.requests.single().type, 1, "CDN original survives native rejection")
    }
    test("incoming completed parent raw image2 path is expanded", filter) {
        val host = file(original)
        api.sourceInfo = sourceInfo(originalPath = "image2-HD", normalPath = "image2-normal")
        api.storagePaths["image2-HD"] = host.absolutePath
        api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, original.size.toLong(), original.size.toLong())
        val progress = mutableListOf<String>()
        bytes(received(msg(send = 0, hd = 0, big = "", mid = "", key = ""), progress = progress::add))
        expect("image2-HD" in api.storageRequests, "DB basename uses storage resolver")
        eq(api.requests.size, 0, "complete original cache avoids network"); finalProgress(progress, "高清原图")
    }
    test("incoming partial HD parent is refreshed until complete", filter) {
        val host = file(thumbnail); api.nativeReady = true; api.canDownload = false
        api.sourceInfo = sourceInfo(originalPath = "late-parent")
        api.storagePaths["late-parent"] = host.absolutePath
        api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, 1, original.size.toLong())
        api.nativeOriginalBeforeDownload = {
            host.writeBytes(original)
            api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, original.size.toLong(), original.size.toLong())
        }
        bytes(prepare(msg(send = 0, hd = 0, big = "", mid = "", key = "")))
        eq(api.nativeModes.toList(), listOf(true), "partial original triggers native original")
    }
    test("incoming parent completion alone cannot authenticate generic cache", filter) {
        val host = file(thumbnail); api.bestPath = host.absolutePath
        api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, thumbnail.size.toLong(), thumbnail.size.toLong())
        incomingFailure(msg(send = 0, hd = 0, big = "", mid = "", key = ""))
        bytes(host, thumbnail)
    }
    test("incoming own row exact independent HD length works without parent", filter) {
        val host = file(original); api.bestPath = host.absolutePath
        api.sourceInfo = sourceInfo(normalPath = host.absolutePath)
        api.nativeInfo = ImageDownloadInfo(17, 0, original.size.toLong(), original.size.toLong(), 0, 0)
        val progress = mutableListOf<String>()
        bytes(received(msg(send = 0, normal = original.size), progress = progress::add)); bytes(host)
        eq(api.requests.size, 0, "independent hdlength authenticates own row without a parent or CDN")
        eq(api.nativeRequests.size, 0, "cache hit is independent of native installer")
        finalProgress(progress, "高清原图")
    }
    test("incoming message thumbnail token both bool branches are excluded", filter) {
        val host = file(original); api.bestPath = host.absolutePath
        api.originalTokenPath = host.absolutePath; api.normalTokenPath = host.absolutePath
        api.failingUrls += "original-cdn"
        incomingFailure(msg(send = 0)); bytes(host)
    }
    test("incoming independent record thumbnail token is also excluded", filter) {
        val host = file(original)
        api.bestPath = host.absolutePath; api.sourceInfo = sourceInfo(thumbPath = "THUMBNAIL://different-record")
        api.originalTokenPaths["THUMBNAIL://different-record"] = host.absolutePath
        api.normalTokenPaths["THUMBNAIL://different-record"] = host.absolutePath
        api.failingUrls += "original-cdn"
        incomingFailure(msg(send = 0, path = "unrelated-raw-token")); bytes(host)
    }
    test("incoming bool true alone never authenticates unknown length", filter) {
        api.originalTokenPath = file(thumbnail).absolutePath
        bytes(prepare(msg(send = 0, path = "raw-token", hd = 0, mid = "")))
        eq(api.requests.single().type, 1, "real FULLSIZE request required")
    }
    test("incoming raw token with independent HD XML length is accepted", filter) {
        val host = file(original); api.originalTokenPaths["raw-original"] = host.absolutePath
        api.sourceInfo = sourceInfo(originalPath = "raw-original")
        api.storagePaths["raw-original"] = host.absolutePath
        bytes(prepare(msg(send = 0, path = "raw-original")))
        eq(api.requests.size, 0, "HD parent path and independent exact length validated")
    }
    test("incoming VFS original path retains original bytes", filter) {
        val host = file(original); api.vfsPaths["vfs://HD"] = host.absolutePath
        api.sourceInfo = sourceInfo(originalPath = "vfs://HD")
        bytes(prepare(msg(send = 0, path = "vfs://HD")))
        eq(api.requests.size, 0, "verified VFS HD avoids network")
    }
    test("incoming stale first quoted path does not hide later exact HD", filter) {
        val host = file(original)
        bytes(prepare(msg(send = 0, path = "missing-token"), quotedContent = "<img imgpath='missing'/><img imgpath='${host.absolutePath}'/>"))
        eq(api.requests.size, 0, "identity-checked quoted path with independent hdlength avoids CDN")
    }
    test("incoming no parent secondary image2 path matches independent hdlength", filter) {
        val host = file(original)
        api.sourceInfo = sourceInfo(secondaryPath = "secondary-original")
        api.storagePaths["secondary-original"] = host.absolutePath
        api.canDownload = false
        bytes(prepare(msg(send = 0, big = "", mid = "", key = "")))
        eq(api.requests.size, 0, "secondary current-row source needs no HD parent")
    }
    test("incoming no parent direct and VFS message paths match independent hdlength", filter) {
        val host = file(original)
        api.canDownload = false
        for (path in listOf(host.absolutePath, "vfs://unparented-HD")) {
            api.vfsPaths["vfs://unparented-HD"] = host.absolutePath
            bytes(prepare(msg(send = 0, path = path, big = "", mid = "", key = "")))
        }
        eq(api.nativeRequests.size, 0, "path cache works before native installer")
        eq(api.tokenCalls, 0, "generic preview resolver remains unused")
    }
    test("incoming no parent raw token only uses independently validated branch", filter) {
        val host = file(original)
        api.originalTokenPaths["selected-original"] = host.absolutePath
        api.normalTokenPaths["selected-original"] = file(thumbnail).absolutePath
        api.canDownload = false
        bytes(prepare(msg(send = 0, path = "selected-original", big = "", mid = "", key = "")))
        expect("selected-original" in api.tokenRequests, "selected original token resolved")
        expect(api.imageTokenModes.none { !it }, "normal token branch excluded for selected source")
    }
    test("incoming no parent rejected native still observes external same row HD", filter) {
        val host = file(thumbnail)
        api.nativeReady = true; api.nativeParentGuard = true; api.pending = true
        api.sourceInfo = sourceInfo(normalPath = host.absolutePath)
        api.nativeInfo = ImageDownloadInfo(17, 0, 1, original.size.toLong(), 0, 0)
        api.nativeOriginalBeforeDownload = { error("guarded original request must never execute scene side effects") }
        api.beforeSourceInfo = { call -> if (call >= 5) {
            // Independent host/cache producer, not an effect of the rejected module scene.
            host.writeBytes(original)
            api.nativeInfo = ImageDownloadInfo(17, 0, original.size.toLong(), original.size.toLong(), 0, 0)
        } }
        val output = directory()
        bytes(prepare(msg(send = 0), output))
        eq(api.nativeModes.toList(), listOf(true), "original request attempted without inventing a normal request")
        eq(api.nativeAcceptedRequests.size, 0, "parent zero admits no native scene or side effects")
        eq(api.requests.size, 1, "real original CDN keeps one shared wait active")
        api.completeLate(original)
        eq(output.listFiles().orEmpty().size, 1, "native rejected cache winner cleans late CDN target")
    }
    test("incoming group member prefix preserves original tuple and current row cache", filter) {
        val host = file(original)
        val base = msg(send = 0, path = host.absolutePath, big = "", mid = "", key = "")
        val grouped = WeChatMessage(base.msgId, base.msgSvrId, 3, 2, 0, 1, base.talker,
            "other-member:\n${base.content}", base.imagePath, "", "", 0)
        api.canDownload = false
        bytes(prepare(grouped))
        eq(grouped.sendTalker(), "other-member", "actual group member retained")
        eq(grouped.getImageMsg()?.bigLength, original.size, "member prefix removed before image XML parsing")
    }
    test("incoming same thumbnail encoded length never authenticates own row HD", filter) {
        val host = file(original)
        api.sourceInfo = sourceInfo(normalPath = host.absolutePath)
        api.canDownload = false
        incomingFailure(msg(send = 0, thumbLength = original.size))
        bytes(host)
    }
    test("incoming no parent corrupt own row falls through to real CDN original", filter) {
        val damaged = original.copyOf(); java.util.Arrays.fill(damaged, 41, damaged.size, 0.toByte())
        val host = file(damaged)
        api.sourceInfo = sourceInfo(normalPath = host.absolutePath)
        bytes(prepare(msg(send = 0)))
        eq(api.requests.single().type, 1, "exact length still requires real sampled decode")
    }
    test("incoming credentials never mix primary URL with quote AES or length", filter) {
        val primary = msg(send = 0, big = "stored-HD", mid = "", key = "", hd = 0)
        val quote = metadata(big = "quoted-HD", key = "quoted-aes", hd = original.size)
        bytes(prepare(primary, quotedContent = quote))
        val request = api.requests.single()
        eq(request.url, "quoted-HD", "complete fallback document selected as a whole")
        eq(request.key, "quoted-aes", "AES belongs to selected URL document")
        eq(request.length, original.size, "length belongs to selected URL document")
    }
    test("incoming credentials never fill missing tuple fields from another document", filter) {
        api.canDownload = true
        incomingFailure(msg(send = 0, big = "stored-HD", mid = "", key = ""),
            quotedContent = metadata(key = "quote-only-aes", hd = original.size))
        eq(api.requests.size, 0, "split URL and AES never submit a fabricated CDN request")
    }
    test("incoming CDN documents keep independent known and unknown HD lengths", filter) {
        val primary = msg(send = 0, big = "unknown-HD", mid = "", hd = 0)
        // Two full ImageIO payloads can outlive the short fixture budget under concurrent JVMs.
        // Production still uses its unchanged 45s limit; only this success fixture gets 5s.
        bytes(prepare(primary, quotedContent = metadata(big = "known-HD", key = "known-key", hd = original.size), timeoutMillis = 5_000))
        eq(api.requests.map { it.url to it.length }, listOf("unknown-HD" to 0, "known-HD" to original.size),
            "quote length never leaks onto stored URL")
    }
    test("incoming normal only complete own row succeeds with honest quality", filter) {
        val host = file(original)
        api.sourceInfo = sourceInfo(normalPath = host.absolutePath)
        api.nativeInfo = ImageDownloadInfo(17, 0, original.size.toLong(), original.size.toLong(), 0, 0)
        api.canDownload = false
        val progress = mutableListOf<String>()
        bytes(received(msg(send = 0, big = "", hd = 0, normal = original.size), progress = progress::add))
        finalProgress(progress, "完整接收图（当前无独立高清版本）")
        eq(api.requests.size, 0, "complete received cache avoids nonexistent original request")
        eq(api.nativeRequests.size, 0, "complete cache works before native installer")
    }
    test("incoming normal only native mode zero fills same received row", filter) {
        val host = file(thumbnail)
        api.nativeReady = true; api.canDownload = false
        api.sourceInfo = sourceInfo(secondaryPath = "received-secondary")
        api.storagePaths["received-secondary"] = host.absolutePath
        api.nativeInfo = ImageDownloadInfo(17, 0, 1, original.size.toLong(), 0, 0)
        api.nativeNormalBeforeDownload = {
            host.writeBytes(original)
            api.nativeInfo = ImageDownloadInfo(17, 0, original.size.toLong(), original.size.toLong(), 0, 0)
        }
        val progress = mutableListOf<String>()
        bytes(received(msg(send = 0, big = "", hd = 0, mid = "", key = "", normal = original.size), progress = progress::add))
        eq(api.nativeModes.toList(), listOf(false), "complete normal receive requests native mode zero")
        finalProgress(progress, "完整接收图（当前无独立高清版本）")
    }
    test("incoming normal partial cache cannot hand off even exact readable bytes", filter) {
        val host = file(original)
        api.sourceInfo = sourceInfo(normalPath = host.absolutePath)
        api.nativeInfo = ImageDownloadInfo(17, 0, 1, original.size.toLong(), 0, 0)
        api.canDownload = false
        incomingFailure(msg(send = 0, big = "", hd = 0, mid = "", key = "", normal = original.size))
        bytes(host)
    }
    test("incoming normal mismatched and thumbnail caches stay excluded", filter) {
        val host = file(thumbnail)
        api.sourceInfo = sourceInfo(normalPath = host.absolutePath, thumbPath = host.absolutePath)
        api.nativeInfo = ImageDownloadInfo(17, 0, original.size.toLong(), original.size.toLong(), 0, 0)
        api.canDownload = false
        incomingFailure(msg(send = 0, big = "", hd = 0, mid = "", key = "", normal = original.size))
        bytes(host, thumbnail)
    }
    test("incoming normal CDN cannot win after HD metadata appears", filter) {
        api.beforeRequest = { request -> if (request.type == 2) {
            api.sourceInfo = sourceInfo(originalMetadata = metadata(big = "new-HD", key = "new-HD-key", hd = original.size))
        } }
        api.payloadsByType["medium-cdn" to 2] = thumbnail
        val progress = mutableListOf<String>()
        // This upgrade validates two different encoded payloads; do not impose a 1.4s decoder benchmark.
        bytes(received(msg(send = 0, big = "", hd = 0, normal = thumbnail.size), progress = progress::add, timeoutMillis = 5_000))
        eq(api.requests.map { it.type }, listOf(2, 1), "new HD evidence upgrades rather than returning old normal")
        finalProgress(progress, "高清原图")
    }
    test("incoming HD parent evidence blocks normal only fallback", filter) {
        val host = file(original)
        api.sourceInfo = sourceInfo(normalPath = host.absolutePath)
        api.nativeInfo = ImageDownloadInfo(17, 29, original.size.toLong(), original.size.toLong(), 1, original.size.toLong())
        api.canDownload = false
        incomingFailure(msg(send = 0, big = "", hd = 0, mid = "", key = "", normal = original.size))
        eq(api.nativeNormalSubmitted.count, 1L, "partial parent never opts into normal fallback")
    }
    test("incoming third party HD metadata blocks ordinary receive while parent is late", filter) {
        val host = file(original)
        api.sourceInfo = sourceInfo(normalPath = host.absolutePath)
        api.nativeInfo = ImageDownloadInfo(17, 0, original.size.toLong(), original.size.toLong(), 0, 0)
        val base = msg(send = 0, big = "", hd = 0, normal = original.size)
        for (extra in listOf("tphdlength='1234'", "tphdurl='third-party-HD'", "tphdlength='999999999999999999999'")) {
            val raw = base.content.replace("<img ", "<img $extra ")
            val message = WeChatMessage(base.msgId, base.msgSvrId, 3, 2, 0, 1, base.talker,
                "other-member:\n$raw", base.imagePath, "", "", 0)
            incomingFailure(message)
        }
        eq(api.requests.size, 0, "TPHD never reinterprets mid URL as verified original or normal")
        eq(api.nativeNormalSubmitted.count, 1L, "late TPHD parent never triggers mode zero")
    }
    test("incoming late HD evidence invalidates an already pending unknown probe", filter) {
        api.pending = true
        api.beforeRequest = {
            api.sourceInfo = sourceInfo(originalMetadata = "<msg><img tphdlength=\"1234\" /></msg>")
        }
        val started = System.nanoTime()
        val error = incomingFailure(msg(send = 0, big = "", hd = 0, mid = "medium-cdn", key = "aes-secret", normal = 0), timeoutMillis = 1_200)
        eq(api.requests.map { it.type }, listOf(1), "late HD evidence does not create a normal request")
        expect(!error.message.orEmpty().contains("超时"), "an ineligible pending probe is not kept alive as a real download")
        expect((System.nanoTime() - started) / 1_000_000 < 1_000, "invalid pending probe exits without consuming its deadline")
        api.completeLate(thumbnail)
        expect(!File(api.requests.single().path).exists(), "late stale probe callback cleans its owned target")
    }
    test("incoming late HD evidence rejects an already completed unknown probe before copy", filter) {
        api.pending = true
        api.beforeSourceInfo = { call -> if (call >= 4 && api.requests.isNotEmpty()) {
            api.sourceInfo = sourceInfo(originalMetadata = "<msg><img tphdlength=\"1234\" /></msg>")
            api.completeLate(thumbnail)
        } }
        incomingFailure(msg(send = 0, big = "", hd = 0, mid = "medium-cdn", key = "aes-secret", normal = 0))
        eq(api.requests.map { it.type }, listOf(1), "old fullsize probe cannot replace newly required HD")
    }
    test("incoming HD evidence during probe decode revokes result before handoff", filter) {
        BitmapFactory.beforeDecodeFile = { _, options -> if (options?.inJustDecodeBounds == false) {
            api.sourceInfo = sourceInfo(originalMetadata = "<msg><img tphdurl=\"third-party-HD\" /></msg>")
        } }
        incomingFailure(msg(send = 0, big = "", hd = 0, mid = "medium-cdn", key = "aes-secret", normal = 0))
        eq(api.requests.map { it.type }, listOf(1), "decoded probe is discarded when HD metadata arrives")
    }
    test("incoming CDN error survives accepted native wait deadline", filter) {
        api.nativeReady = true; api.downloadError = true
        api.downloadErrorMessage = "errorCode=-510305 aes-secret original-cdn /private/path"
        val error = incomingFailure(msg(send = 0), timeoutMillis = 350)
        expect(error.message.orEmpty().contains("-510305"), "exact CDN error code survives native pending timeout")
        expect(error.message.orEmpty().contains("缓存仍未完成"), "native accepted is not called completion")
        expect(!error.message.orEmpty().contains("aes-secret"), "credentials remain redacted")
    }
    test("incoming normal source cancellation removes owned snapshot", filter) {
        val host = file(original)
        api.sourceInfo = sourceInfo(normalPath = host.absolutePath)
        api.nativeInfo = ImageDownloadInfo(17, 0, original.size.toLong(), original.size.toLong(), 0, 0)
        BitmapFactory.beforeDecodeFile = { _, options -> if (options?.inJustDecodeBounds == false) Thread.currentThread().interrupt() }
        val error = incomingFailure(msg(send = 0, big = "", hd = 0, normal = original.size))
        expect(error is InterruptedIOException, "normal source decode cancellation propagates")
        bytes(host)
    }
    test("incoming dynamic parent XML reveals separate original AES and URL", filter) {
        api.nativeReady = true; api.canDownload = true
        api.nativeOriginalBeforeDownload = {
            api.sourceInfo = sourceInfo(originalMetadata = metadata(big = "dynamic-HD", key = "parent-aes", hd = original.size))
        }
        val progress = mutableListOf<String>()
        bytes(received(msg(send = 0, hd = 0, big = "", mid = "", key = ""), progress = progress::add))
        val request = api.requests.single()
        eq(request.url, "dynamic-HD", "refreshed parent URL used")
        eq(request.key, "parent-aes", "parent AES paired with parent URL")
        eq(request.length, original.size, "original length from same metadata")
        finalProgress(progress, "高清原图")
    }
    test("incoming late metadata during native wait is downloaded", filter) {
        api.nativeReady = true
        api.beforeSourceInfo = { call ->
            if (call >= 5) api.sourceInfo = sourceInfo(originalMetadata = metadata(big = "late-HD", key = "late-aes", hd = original.size))
        }
        bytes(prepare(msg(send = 0, hd = 0, big = "", mid = "", key = "")))
        eq(api.requests.single().url, "late-HD", "newly created row is not missed")
        expect(api.sourceInfoCalls.get() >= 5, "fresh record polls executed")
    }
    test("incoming explicit parent original suppresses mid fileid probe", filter) {
        api.sourceInfo = sourceInfo(originalMetadata = metadata(big = "parent-HD", key = "parent-key", hd = original.size))
        api.failingUrls += "parent-HD"
        incomingFailure(msg(send = 0, hd = 0, big = ""))
        eq(api.requests.map { it.url }, listOf("parent-HD"), "normal fileid never competes with explicit HD")
    }
    test("incoming normal only CDN uses its complete received resource honestly", filter) {
        val progress = mutableListOf<String>(); api.payload = thumbnail
        bytes(received(msg(send = 0, hd = 0, big = "", normal = thumbnail.size), progress = progress::add), thumbnail)
        val request = api.requests.single()
        eq(request.url, "medium-cdn", "actual received fileid reused without URL guessing")
        eq(request.type, 2, "no original evidence requests complete received type2")
        eq(request.length, thumbnail.size, "independent same-document normal length")
        finalProgress(progress, "完整接收图（当前无独立高清版本）", thumbnail, 24, 16)
    }
    test("incoming known HD length remains strict on mid fileid probe", filter) {
        api.payload = thumbnail
        incomingFailure(msg(send = 0, big = "", normal = thumbnail.size))
        eq(api.requests.single().length, original.size, "independent HD length retained")
        eq(api.requests.single().type, 1, "no type2 retry after wrong FULLSIZE length")
    }
    test("incoming tiny genuine original is valid without pixel heuristic", filter) {
        api.payload = thumbnail; val progress = mutableListOf<String>()
        bytes(received(msg(send = 0, hd = thumbnail.size, mid = ""), progress = progress::add), thumbnail)
        finalProgress(progress, "高清原图", thumbnail, 24, 16)
    }
    test("incoming unknown HD length still uses original request", filter) {
        bytes(prepare(msg(send = 0, hd = 0, mid = "")))
        eq(api.requests.single().length, 0, "no fabricated wire length")
    }
    test("incoming known wrong original length never reaccepted unknown", filter) {
        api.payload = original + byteArrayOf(1)
        incomingFailure(msg(send = 0)); eq(api.requests.size, 1, "no lower-quality retry")
    }
    test("incoming original decoder rejects header-only payload", filter) {
        api.payload = original.copyOf(40)
        incomingFailure(msg(send = 0, hd = 0, mid = ""))
    }
    test("incoming oversize original declaration never uses bounded normal", filter) {
        val host = file(thumbnail); api.bestPath = host.absolutePath
        api.sourceInfo = sourceInfo(normalPath = host.absolutePath)
        val error = incomingFailure(msg(send = 0, hd = LIMIT.toInt() + 1, normal = thumbnail.size))
        expect(error.message.orEmpty().contains("20MB"), "oversize original is explicit")
        eq(api.requests.size, 0, "oversize HD avoids download and ordinary fallback")
    }
    test("incoming exact 20MiB original payload preserves encoded bytes", filter) {
        val edge = thumbnail.copyOf(LIMIT.toInt()); api.payload = edge
        bytes(prepare(msg(send = 0, hd = edge.size, mid = "")), edge)
    }
    test("incoming transient reference avoids native identity fabrication", filter) {
        bytes(prepare(msg(send = 0, id = 0, path = "", mid = "")))
        eq(api.nativeRequests.size, 0, "msgId0 never submitted natively")
        eq(api.sourceInfoMessages.size, 0, "msgId0 never used to select DB row")
    }
    test("incoming cancellation and two late original callbacks clean targets", filter) {
        api.sourceInfo = sourceInfo(originalMetadata = metadata(big = "second-HD", key = "second-key", hd = original.size))
        api.pending = true; api.submitted = CountDownLatch(2)
        val worker = PendingPrepare(msg(send = 0)).start()
        try {
            expect(api.submitted.await(2, TimeUnit.SECONDS), "two original tasks independently pending")
            worker.close()
            expect(worker.error.get() is InterruptedIOException, "cancellation propagates")
            expect(worker.output.listFiles().orEmpty().isEmpty(), "cancel removes all owned files")
            api.completeLate(original, 0); api.completeLate(original, 1)
            expect(worker.output.listFiles().orEmpty().isEmpty(), "late callbacks repeat target cleanup")
        } finally { worker.close() }
    }
    test("incoming callback foreign host path is rejected and never deleted", filter) {
        api.pending = true
        val host = file(original); val worker = PendingPrepare(msg(send = 0, mid = "")).start()
        try {
            expect(api.submitted.await(2, TimeUnit.SECONDS), "original request pending")
            api.completeWithFile(host)
            worker.thread.join(2_000)
            expect(worker.error.get() is IOException, "foreign callback file is rejected")
            bytes(host); expect(worker.output.listFiles().orEmpty().isEmpty(), "foreign callback creates no snapshot")
        } finally { worker.close() }
    }
    test("incoming cancellation during image decode cleans snapshot", filter) {
        api.payload = original
        BitmapFactory.beforeDecodeFile = { _, options -> if (options?.inJustDecodeBounds == false) Thread.currentThread().interrupt() }
        val error = incomingFailure(msg(send = 0))
        expect(error is InterruptedIOException, "decode cancellation propagates")
    }
    test("incoming progress failure deletes the chosen snapshot", filter) {
        val output = directory()
        val error = runCatching { received(msg(send = 0), output, progress = { if (it.startsWith("源图：")) throw IOException("panel closed") }) }.exceptionOrNull()
        expect(error is IOException, "progress exception retained")
        expect(output.listFiles().orEmpty().isEmpty(), "handoff failure cleans owned snapshot")
    }
    test("incoming errors remain short and sanitized", filter) {
        api.downloadError = true; api.downloadErrorMessage = "errorCode=-510305 aes-secret original-cdn /private/path"
        val error = incomingFailure(msg(send = 0))
        expect(error.message.orEmpty().contains("-510305"), "native error code retained")
        expect(!error.message.orEmpty().contains("aes-secret") && !error.message.orEmpty().contains("/private"), "secrets and paths removed")
    }
    test("outgoing pending original respects the production 45 second deadline", filter) {
        api.pending = true; val output = directory(); val start = System.nanoTime()
        val error = runCatching { prepare(msg(mid = ""), output) }.exceptionOrNull()
        val elapsed = (System.nanoTime() - start) / 1_000_000
        expect(error is IOException && error.message.orEmpty().contains("超时"), "outgoing reports original timeout")
        expect(elapsed in 44_000..49_000, "one real production budget, elapsed=$elapsed")
        expect(output.listFiles().orEmpty().isEmpty(), "timeout removes owned target")
        api.completeLate(original)
        expect(output.listFiles().orEmpty().isEmpty(), "late callback after timeout leaves no files")
    }

    test("outgoing CDN error code preserved while credentials sanitized", filter) {
        api.downloadError = true; api.downloadErrorMessage = "errorCode=-510305 aes-secret original-cdn /host/private/path"
        val error = failure(msg())
        expect(error.message!!.contains("-510305"), "native error code retained")
        expect(!error.message!!.contains("/host/private"), "arbitrary callback path stripped")
    }
    expect(cases > 0, "test filter matched cases")
    println("RESULT quote AI original source: $cases cases, $assertions assertions, ${failures.size} failures")
    if (failures.isNotEmpty()) throw AssertionError(failures.joinToString("\n"))
}
