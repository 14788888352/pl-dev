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
// Default to an actual sent group image; received-policy cases opt in with send=0.
private fun msg(path: String = "THUMBNAIL://message-token", send: Int = 1, big: String = "original-cdn",
    hd: Int = original.size, mid: String = "medium-cdn", key: String = "aes-secret", id: Long = 123, svr: Long = 987,
    normal: Int = 0, thumbKey: String = "", thumbLength: Int = 0, thumb: String = "thumbnail-cdn") = WeChatMessage(
    id, svr, 3, 2, send, 1, "room@chatroom",
    "<msg><img md5=\"image-md5\" cdnbigimgurl=\"$big\" cdnmidimgurl=\"$mid\" cdnthumburl=\"$thumb\" aeskey=\"$key\" cdnthumbaeskey=\"$thumbKey\" hdlength=\"$hd\" length=\"$normal\" cdnthumblength=\"$thumbLength\" /></msg>",
    path, "", "", 0
)
private fun prepare(message: WeChatMessage, output: File = directory(), quotedContent: String = "",
    timeoutMillis: Long = if (message.isIncoming()) 1_400 else 45_000) =
    QuoteAiImageSource.prepare(message, output, quotedImageContent = quotedContent, timeoutMillis = timeoutMillis)
private fun received(message: WeChatMessage, output: File = directory(), progress: (String) -> Unit = {},
    timeoutMillis: Long = 1_400, quotedContent: String = "", expectedAccount: String = message.selfWxId,
    allow8080OutgoingStoredPath: Boolean = false,
    isActive: () -> Boolean = { true }) =
    QuoteAiImageSource.prepare(message, output, progress, quotedContent, timeoutMillis, expectedAccount,
        allow8080OutgoingStoredPath, isActive)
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
    val error = runCatching { prepare(message, output, quotedContent, timeoutMillis = 1_400) }.exceptionOrNull()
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
    test("outgoing transient reference cannot inject a path, URL or key", filter) {
        val source = file(original)
        api.nativeReady = true
        val forged = msg(path = source.absolutePath, id = 0)
        incomingFailure(forged, timeoutMillis = 300, quotedContent = forged.content)
        eq(api.bestCalls, 0, "no native lookup for absent message id")
        expect(api.nativeRequests.isEmpty() && api.requests.isEmpty(), "no native or CDN submission before message exists")
        expect(api.sourceInfoMessages.isEmpty() && api.nativeStatusCalls.get() == 0, "no image row query for an unresolved reference")
        expect(api.readablePaths.isEmpty() && api.tokenRequests.isEmpty(), "untrusted path never inspected")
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
        api.nativeLength = original.size.toLong()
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
        eq(api.requests.size, 3, "bounded retries only for rejected admission")
        expect(api.requests.all { it.type == 1 && it.url == "original-cdn" && it.key == "aes-secret" }, "only original retried")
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
    test("8.0.80 native new-directory candidate without XML cannot borrow an unresolved parent length", filter) {
        val source = file(original, "new-directory-HD")
        api.bestPath = source.absolutePath
        api.sourceInfo = sourceInfo(originalPath = "unresolved-parent-key.jpg", normalPath = "normal-key.jpg")
        api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, original.size.toLong(), original.size.toLong())
        val output = directory()
        val error = runCatching { received(msg(hd = 0, big = "", key = ""), output,
            timeoutMillis = 100, allow8080OutgoingStoredPath = true) }.exceptionOrNull()
        expect(error is IOException && output.listFiles().orEmpty().isEmpty(), "generic M2 is not a parent-only source")
        expect(api.requests.isEmpty() && api.nativeRequests.isEmpty(), "no invented transfer credentials")
        bytes(source)
    }
    test("8.0.80 native new-directory HD with independent XML length survives an unresolved parent filename", filter) {
        val source = file(original, "new-directory-XML-HD")
        api.bestPath = source.absolutePath
        api.sourceInfo = sourceInfo(originalPath = "unresolved-parent-key.jpg", normalPath = "normal-key.jpg")
        api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, original.size.toLong(), original.size.toLong())
        val progress = mutableListOf<String>()
        bytes(received(msg(hd = original.size, big = "", key = ""), progress = progress::add,
            allow8080OutgoingStoredPath = true))
        finalProgress(progress, "高清原图")
        expect(api.bestCalls == 1 && WeChatApis.db.requests == listOf(123L), "native M2 of the selected message resolves its new directory")
        expect(api.requests.isEmpty() && api.nativeRequests.isEmpty(), "already-complete native HD avoids both downloads")
        bytes(source)
    }
    test("8.0.80 native new-directory HD still requires independent complete non-thumbnail length", filter) {
        val source = file(original, "new-directory-candidate")
        val thumb = file(thumbnail, "new-directory-thumb")
        api.bestPath = source.absolutePath
        api.sourceInfo = sourceInfo(originalPath = "unresolved-parent-key.jpg")
        for (kind in listOf("partial-parent", "wrong-length", "missing-parent", "known-thumb")) {
            api.nativeInfo = when (kind) {
                "partial-parent" -> ImageDownloadInfo(17, 29, 0, 0, 0, original.size.toLong())
                "wrong-length" -> ImageDownloadInfo(17, 29, 0, 0, original.size.toLong() + 1, original.size.toLong() + 1)
                "missing-parent" -> ImageDownloadInfo(17, 29, 0, 0, original.size.toLong(), original.size.toLong(), false)
                else -> ImageDownloadInfo(17, 29, 0, 0, thumbnail.size.toLong(), thumbnail.size.toLong())
            }
            if (kind == "known-thumb") {
                api.bestPath = thumb.absolutePath
                api.sourceInfo = sourceInfo(originalPath = "unresolved-parent-key.jpg", thumbPath = thumb.absolutePath)
            }
            val output = directory()
            val error = runCatching { received(msg(hd = 0, big = "", key = ""), output,
                timeoutMillis = 100, allow8080OutgoingStoredPath = true) }.exceptionOrNull()
            expect(error is IOException && output.listFiles().orEmpty().isEmpty(), "invalid $kind never becomes an original snapshot")
        }
        expect(api.requests.isEmpty() && api.nativeRequests.isEmpty(), "no invented credentials or native parent admission")
    }
    test("other host profiles retain unresolved parent native-path gating", filter) {
        api.bestPath = file(original).absolutePath
        api.sourceInfo = sourceInfo(originalPath = "unresolved-parent-key.jpg")
        api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, original.size.toLong(), original.size.toLong())
        incomingFailure(msg(hd = 0, big = "", key = ""), timeoutMillis = 100)
        eq(api.bestCalls, 0, "8.0.80 native-directory exception does not affect other profiles")
    }
    test("native download starts with no original XML URL or AES and no gallery preview", filter) {
        api.nativeReady = true
        api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, 0, original.size.toLong())
        val source = File(directory(), "host-original.png")
        api.nativeBeforeDownload = {
            source.writeBytes(original); api.bestPath = source.absolutePath
            api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, original.size.toLong(), original.size.toLong())
        }
        val progress = mutableListOf<String>()
        val prepared = QuoteAiImageSource.prepare(msg(hd = 0, big = "", key = ""), directory(), progress::add)
        bytes(prepared)
        eq(api.nativeRequests.size, 1, "single public message download")
        eq(api.requests.size, 0, "native download works without CDN metadata")
        expect(progress.any { it.contains("自动下载") }, "native download progress exposed")
        bytes(source)
    }
    test("outgoing quoted escaped imgpath is never trusted", filter) {
        api.originalTokenPath = file(original, "quoted-token-original").absolutePath
        bytes(prepare(msg(), quotedContent = "&lt;msg&gt;&lt;img imgpath=&quot;original-vfs-token&quot; /&gt;&lt;/msg&gt;"))
        oneDownload()
        expect("original-vfs-token" !in api.tokenRequests, "untrusted quoted token ignored")
        eq(api.tokenCalls, 0, "generic resolver excluded for outgoing")
    }
    test("outgoing quoted absolute imgpath tag cannot redirect a real message", filter) {
        val source = file(original, "quoted-original")
        bytes(prepare(msg(), quotedContent = "<msg><img><imgpath>${source.absolutePath}</imgpath></img></msg>"))
        oneDownload()
        expect(source.absolutePath !in api.readablePaths, "untrusted quoted absolute path ignored")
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
        bytes(prepare(msg(path = "sent-original-token")))
        eq(api.requests.size, 0, "refreshed exact original avoids network")
    }
    test("unknown direction keeps original-only CDN with normal and thumb metadata", filter) {
        api.failingUrls += "original-cdn"
        failure(msg(send = 2, normal = original.size, thumbKey = "thumb-secret", thumbLength = thumbnail.size))
        oneDownload()
    }
    test("outgoing complete sent normal image retains all bytes without claiming HD", filter) {
        val host = file(original, "outgoing-native-source")
        api.sourceInfo = sourceInfo(normalPath = "sent-full-image2-key")
        api.storagePaths["sent-full-image2-key"] = host.absolutePath
        api.nativeInfo = ImageDownloadInfo(17, 0, original.size.toLong(), original.size.toLong(), 0, 0)
        val progress = mutableListOf<String>()
        bytes(received(msg(hd = 0, big = "", normal = original.size), progress = progress::add))
        finalProgress(progress, "完整发送图（当前无独立高清版本）")
        expect(api.nativeRequests.isEmpty() && api.requests.isEmpty(), "local complete sent image only")
        eq(api.imageTokenModes.size, 0, "outgoing does not enter received normal token branch")
        eq(api.tokenCalls, 0, "outgoing never uses generic preview resolver")
    }
    test("outgoing local id with no server id refreshes and submits native HD", filter) {
        val host = file(original, "outgoing-local-id-original")
        api.nativeReady = true
        api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, 0, original.size.toLong())
        api.sourceInfo = sourceInfo()
        val actual = WeChatMessage(123, 987, 3, 2, 1, 1, "room@chatroom",
            msg(big = "real-HD", key = "real-key").content, "", "", "", 0, "", "me")
        WeChatApis.messages.storeApi.current = actual
        api.nativeOriginalBeforeDownload = {
            api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, original.size.toLong(), original.size.toLong())
            api.sourceInfo = sourceInfo(originalPath = host.absolutePath)
        }
        val selected = msg(svr = 0, send = 1)
        bytes(received(selected, timeoutMillis = 3_000))
        eq(api.nativeModes.toList(), listOf(true), "local id reaches native original mode before server id exists")
        expect(api.nativeRequests.single().msgId == 123L && api.nativeRequests.single().msgSvrId == 987L,
            "local refresh selects same sent row and picks up its published server id")
        expect(api.requests.isEmpty(), "validated native original wins without CDN fallback")
    }
    test("outgoing self quote waits for a matching sent group row and ignores its own untrusted XML", filter) {
        val store = WeChatApis.messages.storeApi
        val injected = file(thumbnail, "appmsg-cover")
        val xml = msg(hd = thumbnail.size, big = "forged-HD", key = "forged-key").content
        val ref = WeChatMessage.fromTransient("room@chatroom", "me", xml, 1, true, 3, 987, "", "me", injected.absolutePath)
        val actual = WeChatMessage(123, 987, 3, 2, 1, 1, ref.talker,
            msg(big = "real-HD", key = "real-key").content, "", "", "", 0, "", "me")
        api.nativeReady = true
        store.beforeRead = { call ->
            if (call == 2) {
                expect(api.requests.isEmpty() && api.nativeRequests.isEmpty() && api.sourceInfoMessages.isEmpty(),
                    "nothing submitted before the real row exists")
                store.current = actual
            }
        }
        val progress = mutableListOf<String>()
        bytes(received(ref, progress = progress::add, quotedContent = xml, timeoutMillis = 3_000))
        expect(progress.any { "等待" in it }, "readiness wait announced instead of immediate failure")
        finalProgress(progress, "高清原图")
        expect(api.sourceInfoMessages.isNotEmpty() && api.sourceInfoMessages.all { it === actual }, "only real sent row used")
        expect(api.readablePaths.none { it == injected.absolutePath } && api.nativeRequests.isEmpty(), "no appmsg cover or blind native call")
        val request = api.requests.single()
        expect(request.url == "real-HD" && request.key == "real-key" && request.type == 1, "never merge quote credentials")
    }
    test("8.0.80 outgoing row path wins over an admitted but incomplete HD parent", filter) {
        val host = file(original, "sent-row-original")
        val selected = msg(path = host.absolutePath, big = "", hd = original.size, key = "")
        api.nativeReady = true
        api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, 0, original.size.toLong(), true)
        api.sourceInfo = sourceInfo()
        bytes(received(selected, timeoutMillis = 1_000, allow8080OutgoingStoredPath = true))
        expect(api.nativeRequests.isEmpty(), "verified 8.0.80 row file avoids the incomplete parent download")
        expect(api.requests.isEmpty(), "verified 8.0.80 row file avoids unrelated CDN fallback")
    }
    test("8.0.80 outgoing complete normal message path survives missing legacy and native paths", filter) {
        val host = file(original, "sent-normal-only-message-path")
        api.sourceInfo = sourceInfo(normalPath = "unresolved-normal-key.jpg")
        api.nativeInfo = ImageDownloadInfo(17, 0, original.size.toLong(), original.size.toLong(), 0, 0)
        val progress = mutableListOf<String>()
        bytes(received(msg(path = host.absolutePath, big = "", hd = 0, key = "", normal = original.size),
            progress = progress::add, timeoutMillis = 350, allow8080OutgoingStoredPath = true))
        finalProgress(progress, "完整发送图（当前无独立高清版本）")
        expect(api.requests.isEmpty() && api.nativeRequests.isEmpty(), "completed sent message uses no transfer")
        bytes(host)
    }
    test("8.0.80 outgoing complete normal VFS message path retains exact row length", filter) {
        val host = file(original, "sent-normal-vfs")
        api.vfsPaths["vfs://self/sent-normal"] = host.absolutePath
        api.nativeInfo = ImageDownloadInfo(17, 0, original.size.toLong(), original.size.toLong(), 0, 0)
        val progress = mutableListOf<String>()
        bytes(received(msg(path = "vfs://self/sent-normal", big = "", hd = 0, key = "", normal = original.size),
            progress = progress::add, timeoutMillis = 350, allow8080OutgoingStoredPath = true))
        finalProgress(progress, "完整发送图（当前无独立高清版本）")
        expect(api.requests.isEmpty(), "VFS path does not synthesize CDN metadata")
    }
    test("8.0.80 outgoing best normal candidate cannot hide a verified stored HD path", filter) {
        val hd = file(original, "message-HD")
        api.bestPath = file(thumbnail, "native-normal-not-HD").absolutePath
        api.nativeInfo = ImageDownloadInfo(17, 29, thumbnail.size.toLong(), thumbnail.size.toLong(),
            original.size.toLong(), original.size.toLong())
        api.sourceInfo = sourceInfo(originalPath = "unresolved-HD-key", normalPath = api.bestPath)
        val progress = mutableListOf<String>()
        bytes(received(msg(path = hd.absolutePath, big = "", hd = original.size, key = ""),
            progress = progress::add, timeoutMillis = 350, allow8080OutgoingStoredPath = true))
        finalProgress(progress, "高清原图")
        expect(api.requests.isEmpty() && api.nativeRequests.isEmpty(), "independent XML length certifies exact stored HD bytes")
    }
    test("8.0.80 outgoing stored file never certifies its own HD length", filter) {
        val host = file(thumbnail, "unverified-stored-preview")
        api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, 0, original.size.toLong())
        val output = directory()
        val error = runCatching { received(msg(path = host.absolutePath, big = "", hd = 0, key = ""), output,
            timeoutMillis = 100, allow8080OutgoingStoredPath = true) }.exceptionOrNull()
        expect(error is IOException && output.listFiles().orEmpty().isEmpty(), "file size alone is never independent HD evidence")
        expect(api.requests.isEmpty(), "unverified stored file does not create credentials")
        bytes(host, thumbnail)
    }
    test("outgoing refresh excludes different accounts, local ids, rooms, directions, types and server ids", filter) {
        val ref = WeChatMessage(123, 987, 3, 2, 1, 1, "room@chatroom", "", "", "", "", 0, "", "me")
        for (kind in listOf("local", "server", "direction", "type", "room", "account", "unknown-account")) {
            WeChatApis.messages.storeApi.current = WeChatMessage(
                if (kind == "local") 777 else ref.msgId, if (kind == "server") 778 else ref.msgSvrId,
                if (kind == "type") 1 else 3, 2, if (kind == "direction") 0 else 1, 1,
                if (kind == "room") "other@chatroom" else ref.talker, msg().content, "", "", "", 0, "",
                when (kind) { "account" -> "other"; "unknown-account" -> ""; else -> "me" })
            incomingFailure(ref, timeoutMillis = 80)
        }
        expect(api.sourceInfoMessages.isNotEmpty() && api.sourceInfoMessages.all { it === ref }, "unrelated row never bound")
        expect(api.requests.isEmpty() && api.nativeRequests.isEmpty(), "foreign credentials never leave the device")
    }
    test("outgoing missing metadata sees the delayed complete same-message normal image without a transfer", filter) {
        val host = file(original)
        val size = host.length()
        api.nativeReady = true
        api.beforeNativeStatus = { n ->
            if (n >= 2) {
                api.sourceInfo = sourceInfo(normalPath = host.absolutePath)
                api.nativeInfo = ImageDownloadInfo(17, 0, if (n == 2) 1 else size, size, 0, 0)
            }
        }
        val progress = mutableListOf<String>()
        bytes(received(msg(hd = 0, big = "", key = ""), progress = progress::add, timeoutMillis = 3_000))
        finalProgress(progress, "完整发送图（当前无独立高清版本）")
        expect(api.sourceInfoCalls.get() >= 3, "waited for completed row")
        expect(api.requests.isEmpty() && api.nativeModes.isEmpty(), "a missing row and incomplete normal image never trigger downloads")
        bytes(host)
    }
    test("outgoing complete normal candidate loses to HD parent published during validation", filter) {
        val small = file(thumbnail, "normal-sent")
        val hd = file(original, "linked-original")
        val size = small.length()
        api.nativeInfo = ImageDownloadInfo(17, 0, size, size, 0, 0)
        api.sourceInfo = sourceInfo(normalPath = small.absolutePath)
        BitmapFactory.beforeDecodeFile = { _, options -> if (options?.inJustDecodeBounds == false) {
            api.sourceInfo = sourceInfo(originalPath = hd.absolutePath, normalPath = small.absolutePath)
            api.nativeInfo = ImageDownloadInfo(17, 29, size, size, hd.length(), hd.length())
        } }
        val progress = mutableListOf<String>()
        val output = directory()
        bytes(received(msg(hd = 0, big = "", key = "", normal = thumbnail.size), output, progress = progress::add))
        finalProgress(progress, "高清原图")
        eq(output.listFiles().orEmpty().size, 1, "discarded draft cleaned")
        expect(api.requests.isEmpty() && api.nativeRequests.isEmpty(), "no unnecessary transfer")
    }
    test("outgoing normal candidates need completion, exact length, non-thumbnail provenance and no HD evidence", filter) {
        val host = file(thumbnail)
        val size = host.length()
        api.nativeReady = true
        for (kind in listOf("no-info", "partial", "wrong-total", "wrong-xml", "thumb-path", "thumb-length", "secondary", "secondary-best",
                "missing-HD-parent", "declared-HD", "missing-path", "unverified-token")) {
            api.bestPath = if (kind == "secondary-best") host.absolutePath else ""
            api.nativeInfo = when (kind) {
                "no-info" -> null
                "partial" -> ImageDownloadInfo(17, 0, 1, size, 0, 0)
                "wrong-total" -> ImageDownloadInfo(17, 0, size + 1, size + 1, 0, 0)
                "missing-HD-parent" -> ImageDownloadInfo(17, 29, size, size, 0, 0, false)
                else -> ImageDownloadInfo(17, 0, size, size, 0, 0)
            }
            api.sourceInfo = when (kind) {
                "thumb-path" -> sourceInfo(normalPath = host.absolutePath, thumbPath = host.absolutePath)
                "secondary", "secondary-best" -> sourceInfo(secondaryPath = host.absolutePath)
                "missing-path", "unverified-token" -> null
                else -> sourceInfo(normalPath = host.absolutePath)
            }
            incomingFailure(msg(path = if (kind == "unverified-token") host.absolutePath else "THUMBNAIL://ref",
                big = "", hd = if (kind == "declared-HD") original.size else 0,
                normal = if (kind == "wrong-xml") original.size else thumbnail.size,
                thumbLength = if (kind == "thumb-length") thumbnail.size else 0), timeoutMillis = 100)
        }
        expect(api.requests.isEmpty() && api.nativeRequests.isEmpty(), "no medium probes or unbound original scene")
        expect(api.imageTokenModes.isEmpty() && api.tokenCalls == 0, "never use preview branches for a sent photo")
    }
    test("outgoing normal native best path needs the actual completed normal row", filter) {
        api.bestPath = file(original).absolutePath
        val size = original.size.toLong()
        val progress = mutableListOf<String>()
        api.nativeInfo = ImageDownloadInfo(17, 0, size, size, 0, 0)
        bytes(received(msg(big = "", hd = 0, normal = original.size), progress = progress::add))
        finalProgress(progress, "完整发送图（当前无独立高清版本）")
        expect(api.bestCalls > 0 && api.requests.isEmpty() && api.nativeRequests.isEmpty(), "reuse exact completed local best path")
    }
    test("outgoing duplicate HD URL in two records submits the one more complete tuple once", filter) {
        api.sourceInfo = sourceInfo(normalMetadata = metadata("original-cdn", key = "aes-secret", hd = original.size))
        bytes(received(msg(hd = 0)))
        val request = api.requests.single()
        expect(request.md5 == "parent-md5" && request.length == original.size && request.type == 1, "one intact document wins")
    }
    test("outgoing never uses a duplicate thumbnail URL or an unknown-length HD carrying the thumbnail", filter) {
        api.payload = thumbnail
        incomingFailure(msg(hd = 0, big = "thumbnail-cdn"), timeoutMillis = 100)
        expect(api.requests.isEmpty(), "reject thumbnail file id")
        incomingFailure(msg(hd = 0, thumbLength = thumbnail.size))
        oneDownload(length = 0)
    }
    test("outgoing HD parent becomes available once and native admission never repeats", filter) {
        api.nativeReady = true; api.nativeParentGuard = true
        val hd = file(original)
        api.beforeNativeStatus = { n ->
            api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, if (n >= 5) hd.length() else 0, hd.length(), n >= 3)
            if (n >= 5) api.sourceInfo = sourceInfo(originalPath = hd.absolutePath)
        }
        bytes(received(msg(big = "", hd = 0, key = ""), timeoutMillis = 3_000))
        eq(api.nativeModes, listOf(true), "start only once for the now-verified parent")
        expect(api.requests.isEmpty(), "no fake type-1 mid URL")
    }
    test("outgoing account cancellation interrupts the readiness wait before any path or request", filter) {
        val output = directory()
        var active = true
        val error = runCatching { received(msg(id = 0), output,
            progress = { if (it.startsWith("等待")) active = false }, isActive = { active }) }.exceptionOrNull()
        expect(error is InterruptedIOException, "account cancellation interrupts polling")
        expect(output.listFiles().orEmpty().isEmpty() && api.requests.isEmpty() && api.nativeRequests.isEmpty(), "no uploads or files")
        expect(api.sourceInfoMessages.isEmpty() && api.readablePaths.isEmpty(), "no stale lookup")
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
        // A successful wait includes host file publication plus real ImageIO decode.
        // Leave headroom for Windows disk/scheduling jitter; deadline cases below
        // still use their explicit short budgets and production remains 45 seconds.
        bytes(prepare(msg(send = 0), output, timeoutMillis = 5_000))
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
    test("incoming readiness waits for late image row without a pending download", filter) {
        api.beforeSourceInfo = { call -> if (call >= 5) {
            api.sourceInfo = sourceInfo(originalMetadata = metadata(big = "ready-HD", key = "ready-aes", hd = original.size))
        } }
        bytes(received(msg(send = 0, hd = 0, big = "", mid = "", key = ""), timeoutMillis = 5_000))
        eq(api.requests.single().url, "ready-HD", "metadata readiness does not require an already accepted download")
        eq(api.requests.single().key, "ready-aes", "late same-document AES retained")
        eq(api.nativeRequests.size, 0, "waiting for metadata does not invent a native request")
    }
    test("incoming readiness sees a late host cache without CDN or native admission", filter) {
        val host = file(original)
        api.canDownload = false
        api.beforeSourceInfo = { call -> if (call >= 5) api.sourceInfo = sourceInfo(normalPath = host.absolutePath) }
        bytes(received(msg(send = 0, big = "", mid = "", key = ""), timeoutMillis = 5_000))
        eq(api.requests.size, 0, "late independently verified cache needs no network")
        eq(api.nativeRequests.size, 0, "late cache does not imply a module download")
    }
    test("incoming readiness retries rejected native admission with unchanged image ids", filter) {
        val host = file(thumbnail)
        api.canDownload = false; api.nativeReady = true; api.nativeOriginalSubmit = false
        api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, 0, original.size.toLong())
        api.sourceInfo = sourceInfo(originalPath = host.absolutePath)
        api.beforeNativeStatus = { call -> if (call >= 5) api.nativeOriginalSubmit = true }
        api.nativeOriginalBeforeDownload = {
            host.writeBytes(original)
            api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, original.size.toLong(), original.size.toLong())
        }
        bytes(received(msg(send = 0, hd = 0, big = "", mid = "", key = ""), timeoutMillis = 5_000))
        eq(api.nativeAcceptedRequests.size, 1, "exactly one accepted native request")
        expect(api.nativeRequests.size in 2..3, "only rejected admissions are retried with a bound")
        expect(api.nativeModes.all { it }, "admission retry remains HD only")
    }
    test("accepted native HD request is rebound when the ImgInfo2 parent changes", filter) {
        val host = file(original)
        api.canDownload = false; api.nativeReady = true
        api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, 0, original.size.toLong(), true)
        api.sourceInfo = sourceInfo()
        var accepted = 0
        api.nativeOriginalBeforeDownload = {
            accepted++
            if (accepted == 1) {
                api.nativeInfo = ImageDownloadInfo(17, 30, 0, 0, 0, original.size.toLong(), true)
            } else {
                host.writeBytes(original)
                api.nativeInfo = ImageDownloadInfo(17, 30, 0, 0, original.size.toLong(), original.size.toLong(), true)
                api.sourceInfo = sourceInfo(originalPath = host.absolutePath)
            }
        }
        bytes(received(msg(send = 0, big = "", hd = 0, mid = "", key = ""), timeoutMillis = 5_000))
        eq(api.nativeAttemptParentIds.toList(), listOf(29L, 30L), "accepted task identity follows the current HD parent")
        expect(api.nativeModes.all { it }, "parent rebinding preserves HD-only quality")
    }
    test("accepted outgoing native HD request is cleared when its parent disappears", filter) {
        api.canDownload = false; api.nativeReady = true
        api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, 0, original.size.toLong(), true)
        api.nativeOriginalBeforeDownload = {
            api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, 0, original.size.toLong(), false)
        }
        val error = runCatching {
            prepare(msg(big = "", hd = 0, mid = "", key = ""), timeoutMillis = 800)
        }.exceptionOrNull()
        expect(error != null, "missing HD parent remains an actionable timeout")
        expect(error?.message?.contains("微信图片下载已提交") == false,
            "a request for the vanished parent is not reported as the current pending task")
        eq(api.nativeAcceptedRequests.size, 1, "vanished parent is not resubmitted")
    }
    test("incoming native admissions stay bounded while ImgInfo2 parent ids oscillate", filter) {
        api.canDownload = false; api.nativeReady = true; api.nativeOriginalSubmit = false
        api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, 0, original.size.toLong(), true)
        api.beforeNativeStatus = { call ->
            api.nativeInfo = ImageDownloadInfo(17, 29L + call, 0, 0, 0, original.size.toLong(), true)
        }
        val error = runCatching {
            received(msg(send = 0, big = "", hd = 0, mid = "", key = ""), timeoutMillis = 2_500)
        }.exceptionOrNull()
        expect(error != null, "changing parent identities retain bounded readiness wait")
        expect(api.nativeRequests.size in 2..8, "changing parent IDs cannot bypass total native admission cap")
        expect(api.nativeAcceptedRequests.isEmpty(), "rejected changing-parent submissions remain unaccepted")
    }
    test("incoming readiness refreshes only the selected message XML", filter) {
        val stale = msg(send = 0, hd = 0, big = "", mid = "", key = "")
        val fresh = msg(send = 0, big = "fresh-message-HD", mid = "", key = "fresh-message-aes")
        WeChatApis.messages.storeApi.beforeRead = { call -> if (call >= 2) WeChatApis.messages.storeApi.current = fresh }
        bytes(received(stale, timeoutMillis = 5_000))
        eq(api.requests.single().url, "fresh-message-HD", "new XML from the same server/local message is visible")
        eq(api.requests.single().key, "fresh-message-aes", "refreshed message tuple stays intact")
    }
    test("incoming complete normal message token works without ImgInfo paths", filter) {
        val host = file(original)
        api.canDownload = false
        api.nativeInfo = ImageDownloadInfo(17, 0, original.size.toLong(), original.size.toLong(), 0, 0)
        api.normalTokenPaths["selected-normal-token"] = host.absolutePath
        val progress = mutableListOf<String>()
        bytes(received(msg(send = 0, path = "selected-normal-token", big = "", hd = 0, mid = "", key = "", normal = original.size),
            progress = progress::add))
        eq(api.requests.size, 0, "complete selected normal cache avoids download")
        eq(api.imageTokenModes.toList(), listOf(false), "normal token requires normal completion and exact length")
        finalProgress(progress, "完整接收图（当前无独立高清版本）")
    }
    test("incoming readiness retries CDN admission but not accepted transfer errors", filter) {
        api.rejectedUrls += "original-cdn"
        api.beforeSourceInfo = { call -> if (call >= 5) api.rejectedUrls.clear() }
        bytes(received(msg(send = 0, mid = ""), timeoutMillis = 5_000))
        eq(api.requests.size, 2, "one rejected CDN admission and one successful transfer")
        expect(api.requests.map { it.path }.distinct().size == 2, "each attempt has an isolated target")
        expect(api.requests.all { it.type == 1 && it.length == original.size }, "retry never changes source quality")
    }
    test("incoming readiness same parent id can appear after rejected admissions", filter) {
        api.canDownload = false; api.nativeReady = true; api.nativeParentGuard = true
        val host = file(thumbnail)
        api.sourceInfo = sourceInfo(originalPath = host.absolutePath)
        api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, 0, 0, false)
        api.beforeNativeStatus = { call -> if (call >= 8) {
            api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, 0, original.size.toLong(), true)
        } }
        api.nativeOriginalBeforeDownload = {
            host.writeBytes(original)
            api.beforeNativeStatus = null
            api.nativeInfo = ImageDownloadInfo(17, 29, 0, 0, original.size.toLong(), original.size.toLong(), true)
        }
        bytes(received(msg(send = 0, big = "", mid = "", key = ""), timeoutMillis = 5_000))
        eq(api.nativeAcceptedRequests.size, 1, "only the now-present parent permits admission")
        expect(api.nativeModes.all { it }, "missing parent never downgrades to mode zero")
    }
    test("incoming readiness can bind a transient reference when its real row appears", filter) {
        val fresh = msg(send = 0, big = "late-message-HD", mid = "", key = "late-message-aes")
        WeChatApis.messages.storeApi.beforeRead = { call -> if (call >= 2) WeChatApis.messages.storeApi.current = fresh }
        bytes(received(msg(send = 0, id = 0, hd = 0, big = "", mid = "", key = ""), timeoutMillis = 5_000))
        eq(api.requests.single().url, "late-message-HD", "server identity resolves to the real selected message")
        expect(api.sourceInfoMessages.all { it.msgId == fresh.msgId && it.msgSvrId == fresh.msgSvrId }, "no fake local id used")
    }
    test("incoming refreshed foreign message never supplies image credentials", filter) {
        val staleBase = msg(send = 0, hd = 0, big = "", mid = "", key = "")
        val stale = WeChatMessage(staleBase.msgId, staleBase.msgSvrId, 3, 2, 0, 1, staleBase.talker,
            staleBase.content, "", "", "", 0, "", "account-a")
        val foreignXml = msg(send = 0, big = "foreign-HD", key = "foreign-aes").content
        for (kind in listOf("local-id", "server-id", "talker", "direction", "type", "account")) {
            WeChatApis.messages.storeApi.current = WeChatMessage(
                if (kind == "local-id") 999 else stale.msgId, if (kind == "server-id") 888 else stale.msgSvrId,
                if (kind == "type") 1 else 3, 2, if (kind == "direction") 1 else 0, 1,
                if (kind == "talker") "other@chatroom" else stale.talker, foreignXml, "", "", "", 0, "",
                if (kind == "account") "account-b" else "account-a")
            incomingFailure(stale, timeoutMillis = 80)
        }
        eq(api.requests.size, 0, "every foreign identity is excluded before CDN submission")
        expect(api.sourceInfoMessages.all { it.msgId == stale.msgId && it.talker == stale.talker && it.selfWxId == "account-a" },
            "source info always uses the original selected identity")
    }
    test("incoming final audit blank account cannot erase the selected account", filter) {
        val base = msg(send = 0, hd = 0, big = "", mid = "", key = "")
        fun account(value: String, content: String = base.content) = WeChatMessage(
            base.msgId, base.msgSvrId, base.type, base.status, base.isSend, base.createTime,
            base.talker, content, "", "", "", 0, "", value)
        WeChatApis.messages.storeApi.beforeRead = { call ->
            WeChatApis.messages.storeApi.current = if (call == 1) account("") else
                account("account-b", metadata(big = "foreign-HD", key = "foreign-aes", hd = original.size))
        }
        val output = directory()
        val error = runCatching { received(account("account-a"), output, timeoutMillis = 700) }.exceptionOrNull()
        eq(api.requests.size, 0, "A to blank to B never submits foreign CDN credentials")
        expect(error is IOException, "foreign refresh cannot complete the selected account task")
        expect(api.sourceInfoMessages.all { it.selfWxId == "account-a" }, "unknown account never replaces the known account")
        expect(output.listFiles().orEmpty().isEmpty(), "rejected foreign refresh leaves no owned image")
    }
    test("incoming final audit first known account stays pinned across blank refreshes", filter) {
        val base = msg(send = 0, hd = 0, big = "", mid = "", key = "")
        WeChatApis.messages.storeApi.beforeRead = { call ->
            WeChatApis.messages.storeApi.current = WeChatMessage(base.msgId, base.msgSvrId, 3, 2, 0, 1,
                base.talker, if (call >= 3) metadata(big = "foreign-HD", key = "foreign-aes", hd = original.size) else base.content,
                "", "", "", 0, "", when (call) { 1 -> "account-a"; 2 -> ""; else -> "account-b" })
        }
        val output = directory()
        val error = runCatching { received(base, output, timeoutMillis = 900) }.exceptionOrNull()
        eq(api.requests.size, 0, "first known account is never forgotten or rebound")
        expect(error is IOException, "foreign account cannot win after a blank refresh")
        expect(api.sourceInfoMessages.all { it.selfWxId == "account-a" }, "all message-bound reads retain the first known account")
        expect(output.listFiles().orEmpty().isEmpty(), "account drift leaves no owned image")
    }
    test("incoming final audit progress cancellation stops before CDN admission", filter) {
        val output = directory()
        val error = runCatching { received(msg(send = 0, mid = ""), output, progress = {
            if (it.startsWith("正在下载")) Thread.currentThread().interrupt()
        }) }.exceptionOrNull()
        expect(Thread.interrupted(), "progress cancellation preserves the interruption flag")
        expect(error is InterruptedIOException, "progress cancellation propagates immediately")
        eq(api.requests.size, 0, "cancelled progress callback never admits a CDN task")
        expect(output.listFiles().orEmpty().isEmpty(), "cancel before admission creates no persistent target")
    }
    test("incoming final audit unavailable parent never certifies completed HD", filter) {
        val length = original.size.toLong()
        api.nativeInfo = ImageDownloadInfo(17, 29, length, length, length, length, false)
        eq(api.originalLengthForMessage(msg(send = 0)), 0L, "missing parent cannot certify even matching offsets")
        eq(api.nativeInfo!!.completeLength(false), length, "parent availability does not affect normal completion")
        api.nativeInfo = ImageDownloadInfo(17, 29, length, length, length, length, true)
        eq(api.originalLengthForMessage(msg(send = 0)), length, "verified parent certifies exact completion")
        eq(ImageDownloadInfo(17, 29, 0, 0, length, length).completeLength(true), length, "legacy six-argument constructor remains compatible")
    }
    test("incoming final audit three CDN families each retain their admission budget", filter) {
        api.sourceInfo = sourceInfo(originalMetadata = metadata(big = "parent-C", key = "key-C", hd = original.size))
        api.rejectedUrls += listOf("primary-A", "quoted-B", "parent-C")
        api.beforeRequest = { request ->
            if (request.url == "parent-C" && api.requests.count { it.url == "parent-C" } == 3) {
                api.rejectedUrls.remove("parent-C")
            }
        }
        bytes(received(msg(send = 0, big = "primary-A", mid = "", key = "key-A"), timeoutMillis = 5_000,
            quotedContent = metadata(big = "quoted-B", key = "key-B", hd = original.size)))
        eq(api.requests.groupingBy { it.url }.eachCount(), mapOf("primary-A" to 3, "quoted-B" to 3, "parent-C" to 3),
            "rejected attempts do not starve another admitted family")
        expect(api.requests.map { it.path }.distinct().size == api.requests.size, "all rejected attempts keep isolated targets")
        expect(api.requests.all { it.type == 1 && it.length == original.size }, "family retries retain strict HD metadata")
    }
    test("incoming final audit task gate cancels before host records or downloads", filter) {
        for (stage in listOf("entry", "message", "status", "source")) {
            WeChatApis.reset()
            var active = stage != "entry"
            when (stage) {
                "message" -> WeChatApis.messages.storeApi.beforeRead = { active = false }
                "status" -> api.beforeNativeStatus = { active = false }
                "source" -> api.beforeSourceInfo = { active = false }
            }
            api.nativeReady = true
            val output = directory()
            val error = runCatching { received(msg(send = 0), output, expectedAccount = "account-a", isActive = { active }) }.exceptionOrNull()
            expect(error is InterruptedIOException, "$stage task revocation propagates as cancellation")
            eq(api.nativeRequests.size, 0, "$stage cancelled task never submits native download")
            eq(api.requests.size, 0, "$stage cancelled task never submits CDN download")
            if (stage in listOf("entry", "message")) eq(api.nativeStatusCalls.get(), 0, "$stage gate precedes current account ImgInfo")
            if (stage != "source") eq(api.sourceInfoCalls.get(), 0, "$stage gate precedes source metadata query")
            expect(output.listFiles().orEmpty().isEmpty(), "$stage cancellation leaves no task files")
        }
    }
    test("incoming final audit explicit task account rejects foreign initial source", filter) {
        val base = msg(send = 0)
        val foreign = WeChatMessage(base.msgId, base.msgSvrId, 3, 2, 0, 1, base.talker, base.content,
            "", "", "", 0, "", "account-b")
        val error = runCatching { received(foreign, expectedAccount = "account-a") }.exceptionOrNull()
        expect(error is IOException, "known foreign source fails immediately")
        eq(WeChatApis.messages.storeApi.reads, 0, "foreign source never queries current account message storage")
        eq(api.sourceInfoCalls.get(), 0, "foreign source never reads ImgInfo2")
        eq(api.requests.size, 0, "foreign source never submits CDN")
    }
    test("incoming complete normal direct and VFS message paths work without ImgInfo paths", filter) {
        val host = file(original)
        api.canDownload = false
        api.nativeInfo = ImageDownloadInfo(17, 0, original.size.toLong(), original.size.toLong(), 0, 0)
        api.vfsPaths["vfs://selected-normal"] = host.absolutePath
        for (path in listOf(host.absolutePath, "vfs://selected-normal")) {
            bytes(received(msg(send = 0, path = path, big = "", hd = 0, mid = "", key = "", normal = original.size)))
        }
        eq(api.requests.size, 0, "complete message paths do not need CDN")
        bytes(host)
    }
    test("incoming readiness admission retries stay bounded and cancellation cleans wait", filter) {
        api.submit = false
        incomingFailure(msg(send = 0, mid = ""), timeoutMillis = 1_200)
        eq(api.requests.size, 3, "persistent CDN admission rejection has three attempts at most")
        expect(api.requests.map { it.path }.distinct().size == 3, "rejected targets never alias")
        WeChatApis.reset()
        val seen = CountDownLatch(1)
        api.beforeSourceInfo = { seen.countDown() }
        val worker = PendingPrepare(msg(send = 0, hd = 0, big = "", mid = "", key = "")).start()
        try {
            expect(seen.await(2, TimeUnit.SECONDS), "read-only metadata wait started")
            worker.close()
            expect(worker.error.get() is InterruptedIOException, "metadata wait remains cancellable")
            expect(worker.output.listFiles().orEmpty().isEmpty(), "metadata wait cancellation leaves no files")
        } finally { worker.close() }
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
