package t.mma.hooks.items.quoteai

import android.content.Context
import android.graphics.BitmapFactory
import com.tencent.mm.vfs.z6
import t.mma.dexkit.DexFinder
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.core.Version
import t.mma.hooks.api.media.NativeImageMessage
import t.mma.hooks.api.media.WeChatImageApi
import t.mma.hooks.api.model.WeChatMessage
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import javax.imageio.ImageIO

/** Only the host storage resolver is doubled. The public Java API and source policy are real. */
class SourceApiStorage {
    val paths = mutableMapOf<String, String>()
    var bestPath = ""
    fun full(path: String, prefix: String, suffix: String, mkdir: Boolean) = paths[path].orEmpty()
    fun best(message: NativeImageMessage) = bestPath
    fun token(path: String, original: Boolean) = paths[path].orEmpty()
    companion object {
        val shared = SourceApiStorage()
        @JvmStatic fun instance() = shared
    }
}

private lateinit var root: File
private lateinit var normal: ByteArray
private lateinit var hd: ByteArray
private var cases = 0
private var assertions = 0
private val failures = mutableListOf<String>()
private val storage get() = SourceApiStorage.shared
private val db get() = WeChatApis.db!!
private fun expect(value: Boolean, message: String) { assertions++; check(value) { message } }
private fun file(bytes: ByteArray, name: String) = File(root, "$cases-$name.png").apply { writeBytes(bytes) }
private fun msg(path: String = "", xml: String = "<msg><img /></msg>") = WeChatMessage(
    123, 987, 3, 2, 1, 1, "room@chatroom", xml, path, "", "", 0, "", "me")
private fun row(length: Int, path: String = "missing-normal-key") = linkedMapOf<String, Any?>(
    "id" to 17L, "msglocalid" to 123L, "msgSvrId" to 987L, "msgTalker" to "", "reserved1" to 0L,
    "offset" to length.toLong(), "totalLen" to length.toLong(), "bigImgPath" to path,
    "midImgPath" to "", "thumbImgPath" to "", "cdnImgURL" to "")
private fun parent(length: Int, path: String) = linkedMapOf<String, Any?>(
    "id" to 29L, "msglocalid" to 0L, "msgSvrId" to 0L, "msgTalker" to "", "reserved1" to 0L,
    "offset" to length.toLong(), "totalLen" to length.toLong(), "bigImgPath" to path, "cdnImgURL" to "")
private fun seed(record: Map<String, Any?>) { db.sent[listOf("123")] = record }
private fun prepare(message: WeChatMessage, progress: MutableList<String> = mutableListOf(), gate: Boolean = true): File {
    WeChatApis.storeApi.current = message
    return QuoteAiImageSource.prepare(message, File(root, "output-$cases"), progress::add,
        timeoutMillis = 350, expectedAccount = "me", allow8080OutgoingStoredPath = gate)
}
private fun fail(message: WeChatMessage, gate: Boolean = true) {
    val error = runCatching { prepare(message, gate = gate) }.exceptionOrNull()
    expect(error is IOException, "uncertified source fails with IO: $error")
    expect(File(root, "output-$cases").listFiles().orEmpty().isEmpty(), "failure cleans only owned snapshots")
}
private fun bytes(output: File, expected: ByteArray) {
    expect(output.readBytes().contentEquals(expected), "prepared encoded bytes are exact")
}
private fun quality(progress: List<String>, label: String) {
    expect(progress.count { it.startsWith("源图：$label ·") } == 1, "one exact quality report: $progress")
}
private fun test(name: String, body: () -> Unit) {
    cases++
    WeChatApis.reset()
    WeChatApis.hostVersion = Version("8.0.80", 3220)
    WeChatApis.storeApi.current = null
    storage.paths.clear(); storage.bestPath = ""
    mc0.b.shared.reset()
    z6.files.clear(); z6.opens = 0; z6.closed = 0
    yx0.t.migrated = false; yx0.t.failure = false
    BitmapFactory.reset()
    val finder = DexFinder().apply {
        imageStoragePathMethod = SourceApiStorage::class.java.getMethod("full", String::class.java, String::class.java, String::class.java, Boolean::class.javaPrimitiveType)
        imageBestPathMethod = SourceApiStorage::class.java.getMethod("best", NativeImageMessage::class.java)
        imageTokenPathMethod = SourceApiStorage::class.java.getMethod("token", String::class.java, Boolean::class.javaPrimitiveType)
        imageStorageGetterMethod = SourceApiStorage::class.java.getMethod("instance")
    }
    WeChatApis.imageApi = WeChatImageApi(Context(File(root, "cache-$cases").apply { mkdirs() }), finder, null)
    try {
        body()
        expect(db.created == db.closed, "real API closes every row cursor")
        expect(WeChatApis.queue.requests.isEmpty(), "cache-only integration creates no native transfer")
        println("PASS production image API/source: $name")
    } catch (error: Throwable) {
        failures += "$name: ${error.javaClass.simpleName}: ${error.message}"
        println("FAIL ${failures.last()}")
        error.printStackTrace()
    } finally { BitmapFactory.reset(); Thread.interrupted() }
}
private fun png(width: Int, height: Int): ByteArray {
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    try {
        for (y in 0 until height) for (x in 0 until width) image.setRGB(x, y, (x * 97 xor y * 131) and 0xffffff)
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    } finally { image.flush() }
}

fun main(args: Array<String>) {
    ImageIO.setUseCache(false)
    root = File(args[0]).apply { mkdirs() }
    normal = png(320, 240); hd = png(960, 720)
    test("complete ordinary ImgInfo row uses absolute message file when both native resolvers miss") {
        val source = file(normal, "message-normal")
        seed(row(normal.size))
        val progress = mutableListOf<String>()
        bytes(prepare(msg(source.absolutePath), progress), normal)
        quality(progress, "完整发送图（当前无独立高清版本）")
        expect(db.queries.all { it.first == "SELECT * FROM ImgInfo2 WHERE msglocalid=?" && it.second == listOf("123") }, "real API binds the selected unmigrated local id")
        bytes(source, normal)
    }
    test("VFS message file is materialized by the real public API and checked against ImgInfo length") {
        seed(row(normal.size))
        z6.files["vfs://self/full-sent"] = normal
        val progress = mutableListOf<String>()
        bytes(prepare(msg("vfs://self/full-sent"), progress), normal)
        quality(progress, "完整发送图（当前无独立高清版本）")
        expect(z6.opens > 0 && z6.opens == z6.closed, "VFS bytes are really read and closed")
    }
    test("8.0.80 newly prepared sent row with offset zero already has an exact complete local file") {
        val source = file(normal, "newly-prepared-send")
        seed(row(normal.size).apply { put("offset", 0L) })
        val progress = mutableListOf<String>()
        bytes(prepare(msg(source.absolutePath), progress), normal)
        quality(progress, "完整发送图（当前无独立高清版本）")
        val snapshot = WeChatApis.imageApi!!.imageDownloadInfoForMessage(msg(source.absolutePath))!!
        expect(snapshot.normalOffset == 0L && snapshot.completeLength(false) == 0L,
            "local sent file does not change public download-completion semantics")
    }
    test("8.0.80 upload progress below total is not evidence that the existing sent file is truncated") {
        seed(row(normal.size).apply { put("offset", 1L) })
        z6.files["vfs://self/locally-complete-uploading"] = normal
        val progress = mutableListOf<String>()
        bytes(prepare(msg("vfs://self/locally-complete-uploading"), progress), normal)
        quality(progress, "完整发送图（当前无独立高清版本）")
    }
    test("8.0.80 native best path can read the exact locally complete file while upload offset is zero") {
        seed(row(normal.size).apply { put("offset", 0L) })
        db.native = NativeImageMessage()
        storage.bestPath = file(normal, "new-directory-prepared-send").absolutePath
        val progress = mutableListOf<String>()
        bytes(prepare(msg("THUMBNAIL://selected-token"), progress), normal)
        quality(progress, "完整发送图（当前无独立高清版本）")
        expect(db.boundNativeRequests.isNotEmpty() && db.boundNativeRequests.all { it == ("room@chatroom" to 123L) },
            "new-directory native lookup is bound to the selected sent row talker and local id")
    }
    test("8.0.80 real send preparation stores the same filename in bigImgPath and midImgPath") {
        val source = file(normal, "same-big-and-mid-send")
        seed(row(normal.size, "same-sent-file-key").apply {
            put("offset", 0L); put("midImgPath", "same-sent-file-key")
        })
        storage.paths["same-sent-file-key"] = source.absolutePath
        val progress = mutableListOf<String>()
        bytes(prepare(msg("THUMBNAIL://selected-token"), progress), normal)
        quality(progress, "完整发送图（当前无独立高清版本）")
    }
    test("native selected-message best path remains a normal candidate rather than automatic HD") {
        seed(row(normal.size))
        db.native = NativeImageMessage()
        storage.bestPath = file(normal, "best-normal").absolutePath
        val progress = mutableListOf<String>()
        bytes(prepare(msg("THUMBNAIL://selected-token"), progress), normal)
        quality(progress, "完整发送图（当前无独立高清版本）")
        expect(db.nativeRequests.isNotEmpty() && db.nativeRequests.all { it == 123L }, "best path uses the selected real native object")
        expect(db.boundNativeRequests.isNotEmpty() && db.boundNativeRequests.all { it == ("room@chatroom" to 123L) },
            "native best-path context never follows a different current conversation")
    }
    test("failed native normal path cannot hide distinct message HD with independent XML length") {
        seed(row(normal.size).apply { put("reserved1", 29L) })
        db.parents["29"] = parent(hd.size, "missing-HD-key")
        db.native = NativeImageMessage()
        storage.bestPath = file(normal, "native-normal").absolutePath
        val source = file(hd, "message-HD")
        val progress = mutableListOf<String>()
        bytes(prepare(msg(source.absolutePath, "<msg><img hdlength='${hd.size}' /></msg>"), progress), hd)
        quality(progress, "高清原图")
    }
    test("complete parent cannot certify equal-length different-payload normal aliases from M2 or message paths") {
        val commonLength = maxOf(normal.size, hd.size) + 16
        val normalBytes = normal.copyOf(commonLength)
        val parentBytes = hd.copyOf(commonLength)
        expect(normalBytes.size == parentBytes.size && !normalBytes.contentEquals(parentBytes), "normal and HD fixtures really have equal lengths but distinct images")
        for (route in listOf("M2", "message")) {
            seed(row(commonLength).apply { put("reserved1", 29L) })
            db.parents["29"] = parent(parentBytes.size, "unresolved-parent-key")
            val source = file(normalBytes, "normal-$route-equal-parent")
            val parentSource = file(parentBytes, "unresolved-parent-$route")
            db.native = if (route == "M2") NativeImageMessage() else null
            storage.bestPath = if (route == "M2") source.absolutePath else ""
            z6.files["vfs://self/normal-alias-$route"] = normalBytes
            fail(msg(if (route == "message") "vfs://self/normal-alias-$route" else ""))
            bytes(source, normalBytes)
            bytes(parentSource, parentBytes)
        }
    }
    test("unknown normal length never makes generic M2 or message paths parent-only") {
        for (route in listOf("M2", "message")) {
            seed(row(0).apply { put("reserved1", 29L) })
            db.parents["29"] = parent(hd.size, "unresolved-parent-key")
            val source = file(hd, "unknown-normal-$route")
            db.native = if (route == "M2") NativeImageMessage() else null
            storage.bestPath = if (route == "M2") source.absolutePath else ""
            fail(msg(if (route == "message") source.absolutePath else ""))
            bytes(source, hd)
        }
    }
    test("complete parent certifies its own selected original path even when normal bytes have equal length") {
        val commonLength = maxOf(normal.size, hd.size) + 16
        val normalBytes = normal.copyOf(commonLength)
        val parentBytes = hd.copyOf(commonLength)
        val parentSource = file(parentBytes, "identity-bound-original")
        seed(row(commonLength).apply { put("reserved1", 29L) })
        db.parents["29"] = parent(commonLength, "selected-original-key")
        storage.paths["selected-original-key"] = parentSource.absolutePath
        db.native = NativeImageMessage()
        storage.bestPath = file(normalBytes, "equal-size-generic-normal").absolutePath
        val progress = mutableListOf<String>()
        bytes(prepare(msg(), progress), parentBytes)
        quality(progress, "高清原图")
        expect(db.nativeRequests.isEmpty(), "identity-bound parent is read without guessing the native best-path branch")
    }
    test("complete parent bare key resolves only the selected native ORIGIN resource in the new directory") {
        val commonLength = maxOf(normal.size, hd.size) + 16
        val normalBytes = normal.copyOf(commonLength)
        val originalBytes = hd.copyOf(commonLength)
        seed(row(commonLength).apply { put("reserved1", 29L) })
        db.parents["29"] = parent(commonLength, "selected-parent-original-key")
        val native = NativeImageMessage().also { db.native = it }
        val original = file(originalBytes, "native-origin-new-directory")
        mc0.b.shared.originals[native to "selected-parent-original-key"] = original.absolutePath
        storage.bestPath = file(normalBytes, "native-M2-normal-equal-length").absolutePath
        val progress = mutableListOf<String>()
        bytes(prepare(msg("THUMBNAIL://selected-token"), progress), originalBytes)
        quality(progress, "高清原图")
        expect(mc0.b.shared.calls.single().let { it.message === native && it.name == "selected-parent-original-key" },
            "the exact parent key and existing selected native message reach ORIGIN, not generic M2")
        expect(db.boundNativeRequests.all { it == ("room@chatroom" to 123L) }, "native owner lookup remains conversation-bound")
        bytes(original, originalBytes)
    }
    test("new-directory ORIGIN VFS bytes remain exact without independent XML hdlength") {
        seed(row(normal.size).apply { put("reserved1", 29L) })
        db.parents["29"] = parent(hd.size, "parent-vfs-key")
        val native = NativeImageMessage().also { db.native = it }
        mc0.b.shared.originals[native to "parent-vfs-key"] = "vfs://self/selected-origin"
        z6.files["vfs://self/selected-origin"] = hd
        val progress = mutableListOf<String>()
        bytes(prepare(msg(), progress), hd)
        quality(progress, "高清原图")
        expect(z6.opens > 0 && z6.opens == z6.closed, "native original VFS is materialized and closed")
    }
    test("invalid legacy parent file does not hide the valid new-directory ORIGIN") {
        seed(row(normal.size).apply { put("reserved1", 29L) })
        db.parents["29"] = parent(hd.size, "parent-key-with-stale-legacy-file")
        val stale = file(normal, "stale-legacy-original")
        storage.paths["parent-key-with-stale-legacy-file"] = stale.absolutePath
        val native = NativeImageMessage().also { db.native = it }
        mc0.b.shared.originals[native to "parent-key-with-stale-legacy-file"] = file(hd, "real-new-origin").absolutePath
        bytes(prepare(msg()), hd)
        expect(mc0.b.shared.calls.size == 1, "failed byte validation still tries the explicit origin service")
        bytes(stale, normal)
    }
    test("new-directory ORIGIN partial parent never certifies its own readable file") {
        seed(row(normal.size).apply { put("reserved1", 29L) })
        db.parents["29"] = parent(hd.size, "partial-parent-key").apply { put("offset", 1L) }
        val native = NativeImageMessage().also { db.native = it }
        val original = file(hd, "partial-origin")
        mc0.b.shared.originals[native to "partial-parent-key"] = original.absolutePath
        fail(msg())
        expect(mc0.b.shared.calls.isEmpty(), "without complete parent or XML length no path probing certifies HD")
        bytes(original, hd)
    }
    test("new-directory ORIGIN still accepts independent XML length while parent transfer is incomplete") {
        seed(row(normal.size).apply { put("reserved1", 29L) })
        db.parents["29"] = parent(hd.size, "partial-parent-XML-key").apply { put("offset", 1L) }
        val native = NativeImageMessage().also { db.native = it }
        mc0.b.shared.originals[native to "partial-parent-XML-key"] = file(hd, "XML-certified-origin").absolutePath
        val progress = mutableListOf<String>()
        bytes(prepare(msg(xml = "<msg><img hdlength='${hd.size}' /></msg>"), progress), hd)
        quality(progress, "高清原图")
    }
    test("new-directory ORIGIN rejects wrong byte lengths and undecodable complete files") {
        seed(row(normal.size).apply { put("reserved1", 29L) })
        db.parents["29"] = parent(hd.size, "invalid-parent-key")
        val native = NativeImageMessage().also { db.native = it }
        for ((name, payload) in listOf("short" to hd.copyOf(hd.size - 1), "corrupt" to ByteArray(hd.size))) {
            val source = file(payload, "invalid-origin-$name")
            mc0.b.shared.originals[native to "invalid-parent-key"] = source.absolutePath
            fail(msg())
            bytes(source, payload)
        }
    }
    test("new-directory ORIGIN cannot promote a known thumbnail or secondary alias") {
        seed(row(normal.size).apply { put("reserved1", 29L) })
        db.parents["29"] = parent(hd.size, "aliased-parent-key")
        val native = NativeImageMessage().also { db.native = it }
        val alias = file(hd, "known-preview-origin-alias")
        mc0.b.shared.originals[native to "aliased-parent-key"] = alias.absolutePath
        for (field in listOf("thumbImgPath", "midImgPath")) {
            seed(row(normal.size).apply { put("reserved1", 29L); put(field, "known-preview-key") })
            storage.paths["known-preview-key"] = alias.absolutePath
            fail(msg())
        }
        bytes(alias, hd)
    }
    test("new-directory ORIGIN decode cannot hand off a replaced parent identity") {
        val firstBytes = hd + byteArrayOf(1)
        val nextBytes = hd + byteArrayOf(2)
        val record = row(normal.size).apply { put("reserved1", 29L) }
        seed(record)
        db.parents["29"] = parent(firstBytes.size, "old-parent-key")
        val native = NativeImageMessage().also { db.native = it }
        val first = file(firstBytes, "origin-before-replacement")
        val next = file(nextBytes, "origin-after-replacement")
        mc0.b.shared.originals[native to "old-parent-key"] = first.absolutePath
        mc0.b.shared.originals[native to "new-parent-key"] = next.absolutePath
        var replaced = false
        BitmapFactory.beforeDecodeFile = { _, options ->
            if (!replaced && options?.inJustDecodeBounds == false) {
                replaced = true
                record["reserved1"] = 30L
                db.parents["30"] = parent(nextBytes.size, "new-parent-key").apply { put("id", 30L) }
            }
        }
        bytes(prepare(msg()), nextBytes)
        expect(replaced && mc0.b.shared.calls.map { it.name } == listOf("old-parent-key", "new-parent-key"),
            "old decoded original is revoked, then the newly bound parent is read")
        expect(File(root, "output-$cases").listFiles().orEmpty().size == 1, "only the selected snapshot remains")
        bytes(first, firstBytes)
    }
    test("new-directory ORIGIN cancellation during resolution never returns or retains a snapshot") {
        seed(row(normal.size).apply { put("reserved1", 29L) })
        db.parents["29"] = parent(hd.size, "cancelled-parent-key")
        val native = NativeImageMessage().also { db.native = it }
        val original = file(hd, "cancelled-native-origin")
        mc0.b.shared.originals[native to "cancelled-parent-key"] = original.absolutePath
        mc0.b.shared.beforeResolve = { Thread.currentThread().interrupt() }
        val error = runCatching { prepare(msg()) }.exceptionOrNull()
        expect(error is java.io.InterruptedIOException, "interrupted native lookup stops source preparation")
        expect(File(root, "output-$cases").listFiles().orEmpty().isEmpty(), "cancelled resolution leaves no owned snapshot")
        Thread.interrupted()
        bytes(original, hd)
    }
    test("new-directory ORIGIN always rereads selected-message metadata before handing off decoded bytes") {
        seed(row(normal.size).apply { put("reserved1", 29L) })
        db.parents["29"] = parent(hd.size, "metadata-refresh-parent-key")
        val native = NativeImageMessage().also { db.native = it }
        mc0.b.shared.originals[native to "metadata-refresh-parent-key"] = file(hd, "metadata-refresh-origin").absolutePath
        val initial = msg(xml = "<msg><img hdlength='${hd.size}' marker='before' /></msg>")
        val updated = msg(xml = "<msg><img hdlength='${hd.size}' marker='after' /></msg>")
        var replaced = false
        BitmapFactory.beforeDecodeFile = { _, options ->
            if (!replaced && options?.inJustDecodeBounds == false) {
                replaced = true
                WeChatApis.storeApi.current = updated
            }
        }
        bytes(prepare(initial), hd)
        expect(replaced && mc0.b.shared.calls.size == 2, "metadata replacement revokes the first snapshot without waiting for the normal refresh interval")
        expect(File(root, "output-$cases").listFiles().orEmpty().size == 1, "metadata refresh retains only the new snapshot")
    }
    test("new-directory ORIGIN is discarded when forced selected-message reread misses") {
        seed(row(normal.size).apply { put("reserved1", 29L) })
        db.parents["29"] = parent(hd.size, "missing-refresh-parent-key")
        val native = NativeImageMessage().also { db.native = it }
        mc0.b.shared.originals[native to "missing-refresh-parent-key"] = file(hd, "missing-refresh-origin").absolutePath
        val initial = msg()
        WeChatApis.storeApi.current = initial
        var replaced = false
        BitmapFactory.beforeDecodeFile = { _, options ->
            if (!replaced && options?.inJustDecodeBounds == false) {
                replaced = true
                WeChatApis.storeApi.current = null
            }
        }
        fail(initial)
        expect(replaced && mc0.b.shared.calls.isNotEmpty(), "missing current message cannot reuse the pre-refresh identity")
    }
    test("new-directory ORIGIN preview alias published during decode revokes the selected original") {
        val record = row(normal.size).apply { put("reserved1", 29L) }
        seed(record)
        db.parents["29"] = parent(hd.size, "new-preview-parent-key")
        val native = NativeImageMessage().also { db.native = it }
        val original = file(hd, "origin-newly-preview")
        mc0.b.shared.originals[native to "new-preview-parent-key"] = original.absolutePath
        storage.paths["new-preview-key"] = original.absolutePath
        var replaced = false
        BitmapFactory.beforeDecodeFile = { _, options ->
            if (!replaced && options?.inJustDecodeBounds == false) {
                replaced = true
                record["thumbImgPath"] = "new-preview-key"
            }
        }
        fail(msg())
        expect(replaced, "the new preview alias was published during real decode")
        bytes(original, hd)
    }
    test("explicit ORIGIN API is isolated to exact host version and rejects absent context or thumbnail keys") {
        val api = WeChatApis.imageApi!!
        val native = NativeImageMessage()
        for (profile in listOf(Version("8.0.78", 3180), Version("8.0.80", 3221), Version("8.0.81", 3220))) {
            WeChatApis.hostVersion = profile
            expect(api.resolveOriginalImageStoragePath(native, "selected-parent-key").isEmpty(), "other profiles preserve existing path handling")
        }
        WeChatApis.hostVersion = Version("8.0.80", 3220)
        expect(api.resolveOriginalImageStoragePath(null, "selected-parent-key").isEmpty(), "missing native message is not synthesized")
        for (key in listOf("", "THUMBNAIL://token", "thumbnail_dirpath://token")) {
            expect(api.resolveOriginalImageStoragePath(native, key).isEmpty(), "thumbnail and empty keys are not ORIGIN resources")
        }
        expect(fi5.n0.calls == 0 && mc0.b.shared.calls.isEmpty(), "guarded calls never acquire the host image service")
    }
    test("partial parent and arbitrary stored file do not self-certify HD") {
        seed(row(normal.size).apply { put("reserved1", 29L) })
        db.parents["29"] = parent(hd.size, "missing-HD-key").apply { put("offset", 1L) }
        val source = file(normal, "not-an-original")
        fail(msg(source.absolutePath))
        bytes(source, normal)
    }
    test("independent selected-message hdlength validates original while parent transfer is incomplete") {
        seed(row(normal.size).apply { put("reserved1", 29L) })
        db.parents["29"] = parent(hd.size, "missing-HD-key").apply { put("offset", 1L) }
        val progress = mutableListOf<String>()
        bytes(prepare(msg(file(hd, "verified-HD").absolutePath,
            "<msg><img hdlength='${hd.size}' /></msg>"), progress), hd)
        quality(progress, "高清原图")
    }
    test("complete normal row with mismatching file byte length remains rejected") {
        seed(row(normal.size + 1))
        fail(msg(file(normal, "wrong-normal-length").absolutePath))
    }
    test("negative or oversized transport offsets do not certify a normal local file") {
        val source = file(normal, "invalid-offset")
        for (offset in listOf(-1L, normal.size.toLong() + 1)) {
            seed(row(normal.size).apply { put("offset", offset) })
            fail(msg(source.absolutePath))
        }
    }
    test("normal metadata length conflict remains rejected even with a readable sent file") {
        seed(row(normal.size).apply { put("offset", 0L) })
        fail(msg(file(normal, "conflicting-normal-length").absolutePath,
            "<msg><img length='${normal.size + 1}' /></msg>"))
    }
    test("independent secondary path alone remains excluded despite matching byte length") {
        val source = file(normal, "secondary-normal")
        seed(row(normal.size).apply { put("midImgPath", "preview-key") })
        storage.paths["preview-key"] = source.absolutePath
        fail(msg(source.absolutePath))
    }
    test("secondary field is not independent HD evidence while a parent is incomplete") {
        val source = file(normal, "secondary-not-HD")
        seed(row(normal.size).apply { put("reserved1", 29L); put("midImgPath", "secondary-key") })
        db.parents["29"] = parent(hd.size, "missing-HD-key").apply { put("offset", 1L) }
        storage.paths["secondary-key"] = source.absolutePath
        fail(msg(source.absolutePath))
    }
    test("a known thumbnail alias cannot win through the secondary field or message path") {
        val source = file(normal, "known-thumbnail-alias")
        seed(row(normal.size).apply { put("midImgPath", "secondary-key"); put("thumbImgPath", "thumb-key") })
        storage.paths["secondary-key"] = source.absolutePath
        storage.paths["thumb-key"] = source.absolutePath
        fail(msg(source.absolutePath))
    }
    test("normal snapshot loses when the real ImgInfo row publishes HD during decode") {
        val normalSource = file(normal, "before-HD")
        val hdSource = file(hd, "after-HD")
        val record = row(normal.size)
        seed(record)
        var switched = false
        BitmapFactory.beforeDecodeFile = { _, options ->
            if (!switched && options?.inJustDecodeBounds == false) {
                switched = true
                record["reserved1"] = 29L
                db.parents["29"] = parent(hd.size, hdSource.absolutePath)
            }
        }
        val progress = mutableListOf<String>()
        bytes(prepare(msg(normalSource.absolutePath), progress), hd)
        quality(progress, "高清原图")
        expect(switched && progress.none { it.startsWith("源图：完整发送图") }, "late HD invalidates the normal snapshot before handoff")
    }
    test("secondary path published during decode revokes the old normal message-path snapshot") {
        val source = file(normal, "late-secondary-alias")
        val record = row(normal.size).apply { put("offset", 0L) }
        seed(record)
        var switched = false
        BitmapFactory.beforeDecodeFile = { _, options ->
            if (!switched && options?.inJustDecodeBounds == false) {
                switched = true
                record["midImgPath"] = "late-secondary-key"
                storage.paths["late-secondary-key"] = source.absolutePath
            }
        }
        fail(msg(source.absolutePath))
        expect(switched, "the secondary identity changed after the local snapshot was decoded")
        bytes(source, normal)
    }
    test("separate source and length API reads do not bind two replacement ImgInfo rows") {
        val before = file(normal + byteArrayOf(1), "before-row-replacement")
        val afterBytes = normal + byteArrayOf(2)
        val after = file(afterBytes, "after-row-replacement")
        seed(row(afterBytes.size, before.absolutePath).apply { put("offset", 0L) })
        db.beforeQuery = { count -> if (count == 2) {
            seed(row(afterBytes.size, after.absolutePath).apply { put("id", 18L); put("offset", 0L) })
        } }
        val progress = mutableListOf<String>()
        bytes(prepare(msg(), progress), afterBytes)
        quality(progress, "完整发送图（当前无独立高清版本）")
        expect(db.queries.size >= 8, "changed source/length pair is discarded and both APIs are re-read")
        bytes(before, normal + byteArrayOf(1))
    }
    test("racing HD snapshot cannot be erased into a normal-only result") {
        val source = file(normal, "normal-after-parent-race")
        seed(row(normal.size, source.absolutePath).apply { put("reserved1", 29L) })
        db.parents["29"] = parent(hd.size, "missing-parent-path")
        db.beforeQuery = { count -> if (count == 5) seed(row(normal.size, source.absolutePath)) }
        fail(msg())
        expect(db.queries.size >= 8, "HD was observed before its row link changed")
        bytes(source, normal)
    }
    test("other host profiles keep their existing normal message-path policy") {
        WeChatApis.hostVersion = Version("8.0.78", 3180)
        seed(row(normal.size))
        db.sent[listOf("123", "room@chatroom")] = row(normal.size).apply { put("msgTalker", "room@chatroom") }
        fail(msg(file(normal, "other-host-normal").absolutePath), gate = false)
    }
    println("RESULT production public image API/source: $cases cases, $assertions assertions, ${failures.size} failures")
    if (failures.isNotEmpty()) throw AssertionError(failures.joinToString("\n"))
}
