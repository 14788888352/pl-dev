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
// Strict-original regression defaults to outgoing; received-policy cases opt in with send=0.
private fun msg(path: String = "THUMBNAIL://message-token", send: Int = 1, big: String = "original-cdn",
    hd: Int = original.size, mid: String = "medium-cdn", key: String = "aes-secret", id: Long = 123,
    normal: Int = 0, thumbKey: String = "", thumbLength: Int = 0, thumb: String = "thumbnail-cdn") = WeChatMessage(
    id, 987, 3, 2, send, 1, "room@chatroom",
    "<msg><img md5=\"image-md5\" cdnbigimgurl=\"$big\" cdnmidimgurl=\"$mid\" cdnthumburl=\"$thumb\" aeskey=\"$key\" cdnthumbaeskey=\"$thumbKey\" hdlength=\"$hd\" length=\"$normal\" cdnthumblength=\"$thumbLength\" /></msg>",
    path, "", "", 0
)
private fun prepare(message: WeChatMessage, output: File = directory(), quotedContent: String = "") =
    QuoteAiImageSource.prepare(message, output, quotedImageContent = quotedContent)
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
    test("outgoing and incoming parallel downloads each share one 45 second deadline", filter) {
        api.nativeReady = true
        api.pending = true
        api.submitted = CountDownLatch(4)
        val outputs = listOf(directory(), directory())
        val errors = listOf(AtomicReference<Throwable?>(), AtomicReference<Throwable?>())
        val messages = listOf(msg(), msg(send = 0, thumbKey = "thumb-secret", thumbLength = thumbnail.size))
        val start = System.nanoTime()
        val workers = messages.indices.map { index -> Thread {
            try { prepare(messages[index], outputs[index]) } catch (failure: Throwable) { errors[index].set(failure) }
        } }
        workers.forEach(Thread::start)
        try {
            expect(api.submitted.await(3, TimeUnit.SECONDS), "outgoing HD and all three incoming CDN variants start together")
            workers.forEach { it.join(50_000) }
            val elapsed = (System.nanoTime() - start) / 1_000_000
            expect(workers.none { it.isAlive }, "both deadline workers terminate")
            expect(elapsed in 44_000..50_000, "native and all pending variants use only one 45 second wall budget, actual ${elapsed}ms")
            errors.forEach { error ->
                expect(error.get() is IOException && error.get()!!.message.orEmpty().contains("超时"), "each direction reports a bounded timeout")
                expect(error.get()!!.message.orEmpty().contains("重试"), "timeout retains retry action")
            }
            eq(api.requests.map { it.type }.sorted(), listOf(1, 1, 2, 3), "outgoing original plus incoming three variants are independent")
            eq(api.nativeModes.count { it }, 2, "outgoing and incoming both attempt native HD")
            eq(api.nativeModes.count { !it }, 1, "incoming independently attempts forced native normal")
            api.requests.indices.reversed().forEach { api.completeLate(original, index = it) }
            outputs.forEach { expect(it.listFiles().orEmpty().isEmpty(), "all late timeout callbacks clean task-owned targets") }
        } finally { workers.forEach { it.interrupt(); it.join(2000) } }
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

    test("incoming unknown-length native cache wins before any download", filter) {
        val host = file(thumbnail, "unknown-length-cache")
        api.bestPath = host.absolutePath; api.nativeReady = true
        val progress = mutableListOf<String>()
        bytes(QuoteAiImageSource.prepare(msg(send = 0, hd = 0), directory(), progress::add), thumbnail)
        eq(api.nativeRequests.size, 0, "unknown-length cache short-circuits native HD and normal")
        eq(api.requests.size, 0, "unknown-length cache short-circuits CDN")
        expect(progress.any { it.contains("缓存") }, "unknown-length progress accurately names cached quality")
        expect(progress.none { it.contains("高清原图") }, "cache never advertised as verified HD")
        bytes(host, thumbnail)
    }
    test("incoming declared HD still accepts stable decodable preview cache", filter) {
        api.bestPath = file(thumbnail, "declared-HD-preview").absolutePath
        val progress = mutableListOf<String>()
        bytes(QuoteAiImageSource.prepare(msg(send = 0), directory(), progress::add), thumbnail)
        eq(api.requests.size, 0, "declared HD does not veto usable local preview")
        expect(progress.any { it.contains("缓存") } && progress.none { it.contains("高清原图") }, "preview cache quality stays honest")
    }
    test("incoming partial database row does not veto full decoded cache", filter) {
        api.nativeInfo = ImageDownloadInfo(17, 29, original.size - 1L, original.size.toLong(), 10, original.size.toLong())
        api.bestPath = file(original, "partial-row-cache").absolutePath
        bytes(prepare(msg(send = 0, hd = 0, big = "", key = "", normal = 0)))
        eq(api.nativeRequests.size, 0, "stale partial row never forces duplicate scene over usable cache")
        eq(api.requests.size, 0, "partial row cache avoids CDN")
    }
    test("incoming partial normal row still permits exact normal cache", filter) {
        api.nativeInfo = ImageDownloadInfo(17, 0, original.size - 1L, original.size.toLong(), 0, 0)
        api.bestPath = file(original, "partial-normal-cache").absolutePath
        val progress = mutableListOf<String>()
        bytes(QuoteAiImageSource.prepare(msg(send = 0, hd = 0, big = "", normal = original.size), directory(), progress::add))
        eq(api.requests.size, 0, "exact complete bytes outweigh stale partial database row")
        expect(progress.any { it.contains("接收图片") } && progress.none { it.contains("高清原图") }, "normal cache labelled received image")
    }
    test("incoming exact original token takes priority over best-path preview", filter) {
        api.bestPath = file(thumbnail, "best-preview").absolutePath
        api.originalTokenPath = file(original, "token-original").absolutePath
        bytes(prepare(msg(send = 0)))
        expect(api.originalTokenCalls > 0, "trusted HD token searched before generic cache acceptance")
        eq(api.requests.size, 0, "exact token original needs no download")
    }
    test("incoming exact normal token takes priority over smaller best-path preview", filter) {
        api.bestPath = file(thumbnail, "small-preview").absolutePath
        api.normalTokenPath = file(original, "exact-normal-token").absolutePath
        val progress = mutableListOf<String>()
        bytes(QuoteAiImageSource.prepare(msg(send = 0, hd = original.size + 1, normal = original.size), directory(), progress::add))
        expect(api.imageTokenModes.any { !it }, "normal token searched even when HD declared")
        eq(api.requests.size, 0, "exact normal wins before smaller preview")
        expect(progress.any { it.contains("接收图片") } && progress.none { it.contains("高清原图") }, "normal length never mistaken for HD proof")
    }
    test("incoming unknown-length original token is accepted as cache", filter) {
        api.originalTokenPath = file(thumbnail, "unknown-original-token").absolutePath
        val progress = mutableListOf<String>()
        bytes(QuoteAiImageSource.prepare(msg(send = 0, hd = 0), directory(), progress::add), thumbnail)
        expect(api.originalTokenCalls > 0, "unknown original length still resolves trusted token")
        eq(api.requests.size, 0, "unknown-length decoded token avoids network")
        expect(progress.none { it.contains("高清原图") }, "unknown token never pretends to verify HD")
    }
    test("incoming oversize declared HD still accepts bounded original-token cache", filter) {
        api.originalTokenPath = file(thumbnail, "bounded-original-token").absolutePath
        val progress = mutableListOf<String>()
        bytes(QuoteAiImageSource.prepare(msg(send = 0, hd = (LIMIT + 1).toInt()), directory(), progress::add), thumbnail)
        expect(api.originalTokenCalls > 0, "oversize metadata does not suppress cache lookup")
        eq(api.requests.size, 0, "bounded token cache avoids oversize download")
        expect(progress.none { it.contains("高清原图") }, "oversize-HD fallback labelled cache")
    }
    test("incoming absolute unknown-length cache needs no image API", filter) {
        WeChatApis.mediaReady = false
        val source = file(thumbnail, "absolute-offline-cache")
        bytes(prepare(msg(send = 0, path = source.absolutePath, hd = 0, big = "", key = "")), thumbnail)
        bytes(source, thumbnail)
        eq(api.requests.size, 0, "direct decoded cache works with unavailable media API")
    }
    test("incoming VFS path uses direct absolute-or-VFS resolver", filter) {
        val token = "vfs://quote/received-image"
        api.vfsPaths[token] = file(thumbnail, "vfs-preview").absolutePath
        bytes(prepare(msg(send = 0, path = token, hd = 0)), thumbnail)
        expect(api.readablePaths.contains(token), "VFS passed to new direct resolver")
        eq(api.requests.size, 0, "decoded VFS cache avoids CDN")
    }
    test("incoming relative token resolves separately from direct resolver", filter) {
        api.tokenPath = file(thumbnail, "generic-token-cache").absolutePath
        bytes(prepare(msg(send = 0, path = "relative-cache-token", hd = 0)), thumbnail)
        expect(api.tokenCalls > 0, "relative token uses generic materialization API")
        eq(api.resolveReadableImagePath("relative-cache-token"), "", "direct resolver rejects relative token")
        eq(api.requests.size, 0, "resolved received token avoids network")
    }
    test("incoming normalized quoted escaped imgpath supplies local cache", filter) {
        val source = file(thumbnail, "quoted-normalized-preview")
        val quoted = "&lt;msg&gt;&lt;img imgpath=&quot;${source.absolutePath}&quot; /&gt;&lt;/msg&gt;"
        bytes(prepare(msg(send = 0, hd = 0, path = ""), quotedContent = quoted), thumbnail)
        eq(api.requests.size, 0, "selected quote metadata supplies decoded local preview")
    }
    test("incoming corrupt cache is rejected before CDN HD success", filter) {
        val damaged = original.copyOf()
        java.util.Arrays.fill(damaged, 41, damaged.size, 0.toByte())
        val host = file(damaged, "bad-host-cache"); api.bestPath = host.absolutePath
        bytes(prepare(msg(send = 0))); oneDownload(strict = false)
        expect(host.readBytes().contentEquals(damaged), "failed host decode never deletes or rewrites host cache")
    }
    test("incoming oversized cache is skipped for bounded normal CDN", filter) {
        val host = File(directory(), "large-host-cache.png")
        RandomAccessFile(host, "rw").use { it.write(thumbnail); it.setLength(LIMIT + 1) }
        api.bestPath = host.absolutePath
        bytes(prepare(msg(send = 0, hd = 0, big = "", normal = original.size)))
        eq(api.requests.single().type, 2, "oversized cache cannot veto normal variant")
        expect(host.isFile && host.length() == LIMIT + 1, "oversized host cache remains host-owned")
    }
    test("incoming exact 20MiB unknown-length cache preserves all bytes", filter) {
        val edge = thumbnail.copyOf(LIMIT.toInt()); api.bestPath = file(edge).absolutePath
        bytes(prepare(msg(send = 0, hd = 0)), edge)
        eq(api.requests.size, 0, "inclusive received cache limit is 20MiB")
    }

    test("incoming native HD pending starts forced normal which succeeds immediately", filter) {
        api.nativeReady = true
        api.nativeInfo = ImageDownloadInfo(17, 29, 0, thumbnail.size.toLong(), 0, original.size.toLong())
        val host = file(thumbnail, "native-normal-winner")
        api.nativeNormalBeforeDownload = { api.bestPath = host.absolutePath }
        val progress = mutableListOf<String>(); val start = System.nanoTime()
        bytes(QuoteAiImageSource.prepare(msg(send = 0, normal = thumbnail.size), directory(), progress::add), thumbnail)
        expect((System.nanoTime() - start) / 1_000_000 < 2000, "pending HD never delays native normal")
        eq(api.nativeModes.toList(), listOf(true, false), "HD parent still uses explicit forced-normal API")
        eq(api.requests.size, 0, "synchronous native normal short-circuits CDN")
        expect(progress.filter { it.startsWith("已取得") }.none { it.contains("高清原图") }, "native normal not advertised as HD")
        bytes(host, thumbnail)
    }
    test("incoming native HD submission error does not block forced normal", filter) {
        api.nativeReady = true
        api.nativeOriginalError = IOException("errorCode=-99 aes-secret original-cdn")
        api.nativeNormalBeforeDownload = { api.bestPath = file(thumbnail, "normal-after-HD-error").absolutePath }
        bytes(prepare(msg(send = 0, normal = thumbnail.size)), thumbnail)
        eq(api.nativeModes.toList(), listOf(true, false), "normal starts independently after HD exception")
        eq(api.requests.size, 0, "synchronous normal success short-circuits CDN")
    }
    test("incoming native HD synchronous success short-circuits forced normal", filter) {
        api.nativeReady = true
        api.nativeOriginalBeforeDownload = { api.bestPath = file(original, "native-HD-winner").absolutePath }
        bytes(prepare(msg(send = 0)))
        eq(api.nativeModes.toList(), listOf(true), "normal unnecessary after validated synchronous HD")
        eq(api.requests.size, 0, "synchronous native winner avoids CDN")
    }
    test("incoming no HD evidence starts only forced native normal without length", filter) {
        api.nativeReady = true
        api.nativeNormalBeforeDownload = { api.bestPath = file(thumbnail, "unknown-length-native-normal").absolutePath }
        bytes(prepare(msg(send = 0, hd = 0, big = "", mid = "", key = "")), thumbnail)
        eq(api.nativeModes.toList(), listOf(false), "unknown normal length never invents HD evidence")
        eq(api.requests.size, 0, "native normal needs no XML URL or length")
    }
    test("incoming native HD pending does not delay immediate normal CDN", filter) {
        api.nativeReady = true; api.pendingUrls += "original-cdn"
        api.payloads["medium-cdn"] = thumbnail
        val output = directory(); val start = System.nanoTime()
        bytes(prepare(msg(send = 0, normal = thumbnail.size), output), thumbnail)
        expect((System.nanoTime() - start) / 1_000_000 < 2000, "HD pending never consumes normal startup budget")
        eq(api.nativeModes.toList(), listOf(true, false), "both independent native modes start before wait")
        eq(api.requests.map { it.type }, listOf(1, 2), "normal CDN starts while HD CDN pending")
        api.completeLate(original, index = 0)
        eq(output.listFiles().orEmpty().size, 1, "late HD cannot replace normal winner")
    }
    test("incoming CDN HD pending starts missing-length normal immediately", filter) {
        api.pendingUrls += "original-cdn"; api.payloads["medium-cdn"] = thumbnail
        val output = directory(); val progress = mutableListOf<String>(); val start = System.nanoTime()
        bytes(QuoteAiImageSource.prepare(msg(send = 0, normal = 0), output, progress::add), thumbnail)
        expect((System.nanoTime() - start) / 1_000_000 < 2000, "missing normal length never suppresses independent startup")
        eq(api.requests.map { it.type }, listOf(1, 2), "normal submitted while HD pending")
        eq(api.requests.last().length, 0, "unknown normal length remains zero")
        expect(progress.filter { it.startsWith("已取得") }.any { it.contains("接收图片") }, "normal CDN quality reported accurately")
        api.completeLate(original, index = 0)
        eq(output.listFiles().orEmpty().size, 1, "late HD cleaned after normal win")
    }
    test("incoming HD CDN error immediately starts normal with own length", filter) {
        api.failingUrls += "original-cdn"; api.payloads["medium-cdn"] = thumbnail
        bytes(prepare(msg(send = 0, normal = thumbnail.size)), thumbnail)
        eq(api.requests.map { it.type }, listOf(1, 2), "HD error never blocks independent normal submit")
        eq(api.requests.last().length, thumbnail.size, "normal retains own wire length")
    }
    test("incoming HD synchronous CDN success short-circuits later variants", filter) {
        bytes(prepare(msg(send = 0, thumbKey = "thumb-secret", thumbLength = thumbnail.size)))
        oneDownload(strict = false)
    }
    test("incoming three pending CDN variants submit before any completion", filter) {
        api.pending = true; api.submitted = CountDownLatch(3)
        val output = directory(); val error = AtomicReference<Throwable?>()
        val worker = Thread { try { prepare(msg(send = 0, thumbKey = "thumb-secret", thumbLength = thumbnail.size), output) } catch (failure: Throwable) { error.set(failure) } }
        worker.start()
        try {
            expect(api.submitted.await(2, TimeUnit.SECONDS), "all three variants submit before any callback")
            eq(api.requests.map { it.type }, listOf(1, 2, 3), "HD normal and thumb independently pending")
            worker.interrupt(); worker.join(2000)
            expect(!worker.isAlive && error.get() is InterruptedIOException, "shared pending wait cancels promptly")
            api.requests.indices.reversed().forEach { api.completeLate(original, index = it) }
            api.requests.indices.forEach { api.errorLate("errorCode=-7 aes-secret", index = it) }
            expect(output.listFiles().orEmpty().isEmpty(), "multiple late success/error callbacks clean every owned target")
        } finally { worker.interrupt(); worker.join(2000) }
    }
    test("incoming later normal callback beats HD pending and cleans all late variants", filter) {
        api.pending = true; api.submitted = CountDownLatch(3)
        val output = directory(); val result = AtomicReference<File?>(); val error = AtomicReference<Throwable?>()
        val worker = Thread { try { result.set(prepare(msg(send = 0, normal = thumbnail.size, thumbKey = "thumb-secret"), output)) } catch (failure: Throwable) { error.set(failure) } }
        worker.start()
        try {
            expect(api.submitted.await(2, TimeUnit.SECONDS), "three variants pending before normal completion")
            api.completeLate(thumbnail, index = 1); worker.join(3000)
            expect(!worker.isAlive && error.get() == null, "normal callback ends shared wait without HD")
            bytes(result.get()!!, thumbnail)
            api.completeLate(original, index = 0); api.completeLate(thumbnail, index = 2)
            eq(output.listFiles().orEmpty().size, 1, "late HD and thumb leave only normal snapshot")
            expect(api.requests.none { File(it.path).exists() }, "all per-request CDN targets removed")
        } finally { worker.interrupt(); worker.join(2000) }
    }
    test("incoming completed HD CDN outranks newly published preview cache", filter) {
        api.pending = true
        val tiny = file(thumbnail, "preview-published-with-HD")
        api.beforeRequest = { request -> if (request.type == 3) {
            api.completeLate(original, index = 0); api.bestPath = tiny.absolutePath
        } }
        val output = directory()
        bytes(prepare(msg(send = 0, thumbKey = "thumb-secret"), output))
        eq(api.requests.map { it.type }, listOf(1, 2, 3), "three variants start before controlled HD completion")
        api.completeLate(thumbnail, index = 1); api.completeLate(thumbnail, index = 2)
        eq(output.listFiles().orEmpty().size, 1, "completed original remains sole owned winner")
        bytes(tiny, thumbnail)
    }
    test("incoming native winner cleans three pending CDN late callbacks", filter) {
        api.nativeReady = true; api.pending = true
        val host = file(original, "host-native-three-races")
        api.beforeRequest = { request -> if (request.type == 3) { api.bestPath = host.absolutePath; api.nativeLength = original.size.toLong() } }
        val output = directory()
        bytes(prepare(msg(send = 0, thumbKey = "thumb-secret"), output))
        eq(api.nativeModes.toList(), listOf(true, false), "native HD and forced normal submitted independently")
        eq(api.requests.size, 3, "three CDN variants pending before native cache appears")
        api.requests.indices.forEach { api.completeLate(original, index = it) }
        eq(output.listFiles().orEmpty().size, 1, "all three late callbacks preserve only winner snapshot")
        bytes(host)
    }
    test("incoming cancellation preserves host cache during native and all CDN races", filter) {
        api.nativeReady = true; api.pending = true; api.submitted = CountDownLatch(3)
        val host = file(thumbnail.copyOf(40), "host-owned-incomplete"); api.bestPath = host.absolutePath
        val before = host.readBytes(); val output = directory(); val error = AtomicReference<Throwable?>(); val interrupted = AtomicReference(false)
        val worker = Thread { try { prepare(msg(send = 0, thumbKey = "thumb-secret"), output) } catch (failure: Throwable) { error.set(failure); interrupted.set(Thread.currentThread().isInterrupted) } }
        worker.start()
        try {
            expect(api.submitted.await(3, TimeUnit.SECONDS), "all CDN start while both native modes pending")
            worker.interrupt(); worker.join(2000)
            expect(!worker.isAlive && error.get() is InterruptedIOException && interrupted.get(), "cancel preserves interrupt state")
            api.requests.indices.forEach { api.completeLate(original, index = it) }
            expect(output.listFiles().orEmpty().isEmpty(), "cancel plus late completions retain no task files")
            expect(host.readBytes().contentEquals(before), "cancel never deletes or modifies host cache")
        } finally { worker.interrupt(); worker.join(2000) }
    }
    test("incoming callback naming host cache is rejected without deleting host", filter) {
        api.pending = true
        val host = file(original, "foreign-callback-host")
        api.beforeRequest = { request -> api.completeWithFile(host, index = api.requests.indexOf(request)) }
        failure(msg(send = 0, mid = "", thumb = ""), text = "校验")
        bytes(host)
        expect(api.requests.none { File(it.path).exists() }, "foreign callback cleans only owned download target")
    }

    test("incoming normal-only missing length still downloads normal CDN", filter) {
        bytes(prepare(msg(send = 0, hd = 0, big = "", normal = 0)))
        val request = api.requests.single()
        eq(request.url, "medium-cdn", "normal URL usable without XML length")
        eq(request.type, 2, "normal uses CDN fileType two")
        eq(request.length, 0, "missing normal length stays unknown")
    }
    test("incoming unknown HD length can download original CDN", filter) {
        bytes(prepare(msg(send = 0, hd = 0)))
        oneDownload(0, strict = false)
    }
    test("incoming thumbnail uses only separate thumbnail AES key", filter) {
        api.failingUrls += setOf("original-cdn", "medium-cdn"); api.payloads["thumbnail-cdn"] = thumbnail
        val progress = mutableListOf<String>()
        bytes(QuoteAiImageSource.prepare(msg(send = 0, normal = original.size, thumbKey = "thumb-secret", thumbLength = thumbnail.size), directory(), progress::add), thumbnail)
        eq(api.requests.map { it.type }, listOf(1, 2, 3), "thumb starts independently after immediate higher-variant errors")
        val request = api.requests.last()
        eq(request.url, "thumbnail-cdn", "thumbnail URL used")
        eq(request.key, "thumb-secret", "thumbnail never guesses main key")
        eq(request.length, thumbnail.size, "thumbnail retains separate declared length")
        expect(progress.filter { it.startsWith("已取得") }.any { it.contains("缩略图预览") }, "preview quality disclosed")
    }
    test("incoming missing thumbnail AES never guesses available main AES", filter) {
        api.downloadError = true
        failure(msg(send = 0, thumbKey = "", thumbLength = thumbnail.size), text = "图片")
        eq(api.requests.map { it.type }, listOf(1, 2), "main AES never authorizes thumbnail submission")
    }
    test("incoming thumbnail-only key works with missing main AES", filter) {
        api.payloads["thumbnail-cdn"] = thumbnail
        bytes(prepare(msg(send = 0, key = "", thumbKey = "thumb-secret", thumbLength = 0)), thumbnail)
        eq(api.requests.single().type, 3, "separate thumbnail key needs no main key or declared length")
        eq(api.requests.single().length, 0, "unknown thumb length accepted after full decode")
    }
    test("incoming wrong known normal length never reaccepted as unknown", filter) {
        api.payload = thumbnail
        failure(msg(send = 0, hd = 0, big = "", normal = original.size), text = "校验")
        eq(api.requests.single().type, 2, "normal mismatch terminal without another variant")
    }
    test("incoming wrong known HD length never reaccepted as cache", filter) {
        api.payload = thumbnail
        failure(msg(send = 0, mid = "", thumb = ""), text = "校验")
        oneDownload(strict = false)
    }
    test("incoming wrong known thumbnail length never reaccepted as unknown", filter) {
        api.payload = thumbnail
        failure(msg(send = 0, key = "", thumbKey = "thumb-secret", thumbLength = thumbnail.size + 1), text = "校验")
        eq(api.requests.single().type, 3, "thumbnail length mismatch stays strict")
    }
    test("incoming bad known HD and normal lengths allow valid thumbnail", filter) {
        api.payload = thumbnail
        bytes(prepare(msg(send = 0, normal = original.size, thumbKey = "thumb-secret", thumbLength = thumbnail.size)), thumbnail)
        eq(api.requests.map { it.type }, listOf(1, 2, 3), "strict length failures never prevent independent thumb")
    }
    test("incoming unknown-length header-only CDN rejected by full decode", filter) {
        api.payload = original.copyOf(40)
        failure(msg(send = 0, hd = 0, big = "", normal = 0), text = "校验")
        expect(BitmapFactory.decodes.any { !it.boundsOnly }, "unknown wire length still requires actual decode")
    }
    test("incoming oversized declared HD skips only HD and accepts normal", filter) {
        bytes(prepare(msg(send = 0, hd = (LIMIT + 1).toInt(), normal = original.size)))
        eq(api.requests.single().type, 2, "oversized HD never rejects bounded normal")
    }
    test("incoming oversized HD and normal still use bounded thumbnail", filter) {
        api.nativeReady = true; api.payloads["thumbnail-cdn"] = thumbnail
        bytes(prepare(msg(send = 0, hd = (LIMIT + 1).toInt(), normal = (LIMIT + 1).toInt(), thumbKey = "thumb-secret", thumbLength = thumbnail.size)), thumbnail)
        eq(api.nativeRequests.size, 0, "both known oversized native variants skipped")
        eq(api.requests.single().type, 3, "bounded thumb survives two oversized variants")
    }
    test("incoming oversized unknown HD payload never vetoes bounded normal", filter) {
        api.payloads["original-cdn"] = thumbnail.copyOf((LIMIT + 1).toInt())
        api.payloads["medium-cdn"] = thumbnail
        bytes(prepare(msg(send = 0, hd = 0, normal = thumbnail.size)), thumbnail)
        eq(api.requests.map { it.type }, listOf(1, 2), "actual oversized HD skipped independently")
    }
    test("incoming oversized unknown sole CDN payload fails cleanly", filter) {
        api.payload = thumbnail.copyOf((LIMIT + 1).toInt())
        failure(msg(send = 0, hd = 0, mid = "", thumb = ""), text = "")
        expect(api.requests.none { File(it.path).exists() }, "oversized wire payload cleans owned target")
    }
    test("incoming overflowed HD XML skips HD and preserves normal URL", filter) {
        val base = msg(send = 0, normal = original.size)
        val xml = base.content.replace("hdlength=\"${original.size}\"", "hdlength=\"999999999999999999999999\"")
        val incoming = WeChatMessage(base.msgId, base.msgSvrId, base.type, base.status, 0, base.createTime, base.talker, xml, base.imagePath, "", "", 0)
        bytes(prepare(incoming))
        eq(api.requests.single().type, 2, "overflowed HD never becomes unknown-length submission")
    }
    test("incoming per-variant submission refusal never blocks next variant", filter) {
        api.rejectedUrls += "original-cdn"
        bytes(prepare(msg(send = 0)))
        eq(api.requests.map { it.type }, listOf(1, 2), "normal independently admitted after HD refusal")
    }
    test("incoming group prefix preserves HD XML and CDN arguments", filter) {
        val base = msg(send = 0)
        val incoming = WeChatMessage(base.msgId, base.msgSvrId, 3, 2, 0, 1, base.talker,
            "wxid_other:\n${base.content}", base.imagePath, "", "", 0)
        eq(incoming.sendTalker(), "wxid_other", "group sender extracted before image parse")
        eq(incoming.getImageMsg()!!.bigLength, original.size, "group prefix preserves HD metadata")
        bytes(prepare(incoming)); oneDownload(strict = false)
    }
    test("incoming quoted metadata supplements absent normal CDN fields", filter) {
        val quoted = "wxid_other:\n&lt;msg&gt;&lt;img md5=&quot;image-md5&quot; cdnmidimgurl=&quot;medium-cdn&quot; aeskey=&quot;aes-secret&quot; /&gt;&lt;/msg&gt;"
        bytes(prepare(msg(send = 0, hd = 0, big = "", mid = "", key = ""), quotedContent = quoted))
        eq(api.requests.single().type, 2, "quote-supplied missing-length normal remains downloadable")
    }
    test("incoming quoted second imgpath succeeds after stale first path", filter) {
        val source = file(thumbnail, "second-quote-image")
        val stale = File(directory(), "missing-first.png").absolutePath
        val quoted = "<msg><img imgpath=\"$stale\"/><img imgpath=\"${source.absolutePath}\"/></msg>"
        bytes(prepare(msg(send = 0, path = "", hd = 0), quotedContent = quoted), thumbnail)
        eq(api.requests.size, 0, "all selected quoted imgpath attributes examined")
    }
    test("incoming quoted later VFS imgpath tag succeeds after stale attribute", filter) {
        val token = "vfs://quoted/normalized-href"
        api.vfsPaths[token] = file(thumbnail, "later-vfs-image").absolutePath
        val quoted = "&lt;msg&gt;&lt;img imgpath=&quot;missing-token&quot;/&gt;&lt;imgpath&gt;&lt;![CDATA[$token]]&gt;&lt;/imgpath&gt;&lt;/msg&gt;"
        bytes(prepare(msg(send = 0, path = "", hd = 0), quotedContent = quoted), thumbnail)
        expect(api.readablePaths.contains(token), "later CDATA VFS path materialized")
        eq(api.requests.size, 0, "later normalized quote cache avoids CDN")
    }
    test("primary metadata wins over contradictory quoted CDN metadata", filter) {
        val quoted = "<msg><img cdnbigimgurl=\"wrong-cdn\" aeskey=\"wrong-key\" hdlength=\"1\" /></msg>"
        bytes(prepare(msg(send = 0), quotedContent = quoted)); oneDownload(strict = false)
    }
    test("outgoing CDN error code preserved while credentials sanitized", filter) {
        api.downloadError = true; api.downloadErrorMessage = "errorCode=-510305 aes-secret original-cdn /host/private/path"
        val error = failure(msg())
        expect(error.message!!.contains("-510305"), "native error code retained")
        expect(!error.message!!.contains("/host/private"), "arbitrary callback path stripped")
    }
    test("incoming all variant errors stay short and sanitized", filter) {
        api.downloadError = true
        api.downloadErrorMessage = "errorCode=-510305 aes-secret thumb-secret original-cdn medium-cdn thumbnail-cdn /host/private/path"
        val error = failure(msg(send = 0, thumbKey = "thumb-secret"), text = "图片")
        expect(error.message!!.contains("-510305"), "incoming error retains native code")
        listOf("thumb-secret", "medium-cdn", "thumbnail-cdn", "/host/private").forEach {
            expect(!error.message!!.contains(it), "incoming error strips sensitive callback token $it")
        }
        eq(api.requests.size, 3, "all independent errors handled without another wait")
    }

    expect(cases > 0, "test filter matched cases")
    println("RESULT quote AI original source: $cases cases, $assertions assertions, ${failures.size} failures")
    if (failures.isNotEmpty()) throw AssertionError(failures.joinToString("\n"))
}
