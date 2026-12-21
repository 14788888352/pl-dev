package t.mma.hooks.api.media

import t.mma.dexkit.DexMethodCache
import t.mma.dexkit.DexFinder
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.model.WeChatMessage
import t.mma.hooks.core.FeatureContext
import t.mma.utils.RuntimeLogStore

interface NativeProgress { fun number(): Int; fun flag(): Boolean; fun longNumber(): Long }
class NativeScene(val imageId: Long, val messageId: Long, val talker: String, val mode: Int,
    val callback: NativeProgress, val source: Int)
class AnotherScene(val imageId: Long, val messageId: Long, val talker: String, val mode: Int,
    val callback: NativeProgress, val source: Int)
class InvalidScene(val imageId: Long)

interface CdnProgress { fun onC2CDownloadCompleted(fileKey: String, result: CdnResult) }
class CdnResult(@JvmField val errorCode: Int = 0)
class CdnRequest {
    var key = ""; var fileIdValue = ""; var aesValue = ""; var path = ""; var type = 0; var built = false
    fun setFileKey(value: String) { key = value }
    fun setFileid(value: String) { fileIdValue = value }
    fun setAeskey(value: String) { aesValue = value }
    fun setFileType(value: Int) { type = value }
    fun setSavePath2(value: String) { path = value }
    fun setBizid(value: Int) { check(value == 1) }
    fun setApptype(value: Int) { check(value == 1) }
    fun build() { built = true }
}
class CdnManagerFixture {
    val tasks = ConcurrentHashMap<String, Pair<CdnRequest, CdnProgress>>()
    fun startC2CDownload(request: CdnRequest, callback: CdnProgress): Int {
        check(request.built && request.fileIdValue == "fixture-cdn-id" && request.aesValue == "fixture-key")
        return if (tasks.putIfAbsent(request.key, request to callback) == null) 0 else -1
    }
    fun finish(key: String) {
        val (request, callback) = tasks.getValue(key)
        File(request.path).writeBytes(byteArrayOf(request.type.toByte(), 1))
        callback.onC2CDownloadCompleted(key, CdnResult())
    }
    companion object { @JvmField val shared = CdnManagerFixture() }
}
private fun cdnApi(): WeChatImageApi {
    val finder = DexFinder().apply {
        marsReady = true
        marsCdnManagerClass = CdnManagerFixture::class.java
        marsCdnDownloadRequestClass = CdnRequest::class.java
        marsCdnDownloadCallbackClass = CdnProgress::class.java
        marsCdnStartDownloadMethod = CdnManagerFixture::class.java.getMethod("startC2CDownload", CdnRequest::class.java, CdnProgress::class.java)
    }
    return WeChatImageApi(null, finder, null)
}

private var cases = 0
private var assertions = 0
private val failures = mutableListOf<String>()
private lateinit var context: FeatureContext
private lateinit var api: WeChatImageApi
private val db get() = WeChatApis.db!!
private val queue get() = WeChatApis.queue
private fun message(id: Long = 123, svr: Long = 987, type: Int = 3, talker: String = "room@chatroom", send: Int = 0) =
    WeChatMessage(id, svr, type, 2, send, 1, talker, "<msg><img /></msg>", "", "", "", 0)
private fun expect(value: Boolean, reason: String) { assertions++; check(value) { reason } }
private fun setup() {
    WeChatApis.reset(); DexMethodCache.reset(); RuntimeLogStore.messages.clear(); RuntimeLogStore.errors.clear()
    context = FeatureContext()
    context.manager.constructors = listOf(NativeScene::class.java.declaredConstructors.single())
    api = WeChatImageApi(null, null, null)
    db.images["987"] = longArrayOf(17, 29, 12, 12)
    db.parents["29"] = longArrayOf(0, 100)
}
private fun installed() { expect(api.installNativeDownload(context), "native image-only installer ready"); expect(api.canDownloadForMessage(), "real Java service publication") }
private fun nativeScene(): NativeScene = queue.requests.single() as NativeScene
private fun test(name: String, action: () -> Unit) {
    cases++; setup()
    try { action(); println("PASS $name") }
    catch (error: Throwable) { failures += "$name: ${error.javaClass.simpleName}: ${error.message}"; println("FAIL ${failures.last()}"); error.printStackTrace() }
}

fun main() {
    test("real Java API uses Kotlin internal service and preserves six native arguments") {
        installed(); expect(api.downloadForMessage(message()), "native request admitted")
        val scene = nativeScene()
        expect(scene.imageId == 17L && scene.messageId == 123L && scene.talker == "room@chatroom", "image/local-message/talker semantics")
        expect(scene.mode == 1 && scene.source == 0, "original mode=1 and existing source=0")
        expect(scene.callback.number() == 0 && !scene.callback.flag() && scene.callback.longNumber() == 0L, "real proxy primitive returns")
        expect(scene.callback == scene.callback && scene.callback != Any(), "proxy equals identity")
        expect(scene.callback.toString() == "HchatNativeImageDownload", "proxy string")
        expect(db.queries.first().second == listOf("987"), "ImgInfo2 looked up by server id")
        expect(db.closed == db.queries.size, "all query cursors closed")
    }
    test("sent local id submits native HD before its server id is published") {
        val talker = "room@chatroom"
        db.sent[listOf("123", talker)] = mapOf("id" to 41L, "msgSvrId" to 987L, "msglocalid" to 123L,
            "msgTalker" to talker, "reserved1" to 42L, "offset" to 0L, "totalLen" to 12L)
        db.sentParents["42"] = mapOf("id" to 42L, "msgSvrId" to 0L, "msglocalid" to 123L,
            "msgTalker" to talker, "offset" to 0L, "totalLen" to 100L)
        installed()
        val selected = message(svr = 0, send = 1)
        expect(api.downloadForMessage(selected), "message with local identity admits existing native HD path")
        val scene = nativeScene()
        expect(scene.imageId == 41L && scene.messageId == 123L && scene.talker == talker && scene.mode == 1,
            "native constructor receives ImgInfo2 id, local message id, talker and HD mode")
        expect(db.queries.first() == ("SELECT * FROM ImgInfo2 WHERE msglocalid=? AND msgTalker=?") to listOf("123", talker),
            "local id plus conversation is first and authoritative")
        expect(db.queries.none { it.second == listOf("0") }, "zero server id is never queried")
    }
    test("validated runtime cache bypasses DexKit lookup") {
        DexMethodCache.cached = NativeScene::class.java.declaredConstructors.single()
        installed(); expect(context.manager.searches == 0 && DexMethodCache.loads == 1, "cached constructor reused")
    }
    test("wrong cached constructor is discarded and verified shape discovered") {
        DexMethodCache.cached = InvalidScene::class.java.declaredConstructors.single()
        installed(); expect(context.manager.searches == 1 && DexMethodCache.saves == 1, "wrong shape cannot win cache")
    }
    test("runtime key is refreshed on each install") {
        installed(); context.host.runtime = "runtime-b"; installed()
        expect(context.manager.searches == 2 && DexMethodCache.cachedRuntime == "runtime-b", "runtime cache invalidated")
    }
    test("ambiguous native constructors fail closed") {
        context.manager.constructors = listOf(NativeScene::class.java.declaredConstructors.single(), AnotherScene::class.java.declaredConstructors.single())
        expect(!api.installNativeDownload(context) && !api.canDownloadForMessage(), "ambiguous shape is not selected")
        expect(!api.downloadForMessage(message()) && queue.requests.isEmpty(), "no speculative native request")
    }
    test("missing native constructor requires bounded installer retry") {
        context.manager.constructors = emptyList()
        expect(!api.installNativeDownload(context), "missing entry stays unready")
        context.manager.constructors = listOf(NativeScene::class.java.declaredConstructors.single())
        installed()
    }
    test("completed normal image is not an original") {
        db.images["987"] = longArrayOf(17, 0, 12, 12)
        installed(); expect(!api.isDownloadedForMessage(message()) && api.originalLengthForMessage(message()) == 0L, "normal completion does not certify HD")
        expect(!api.downloadForMessage(message()), "mode one without an HD parent is rejected before queue admission")
        expect(queue.requests.isEmpty(), "no id-zero scene and no implicit normal downgrade")
        expect(api.downloadNormalForMessage(message()), "explicit full received-image request remains available")
        expect(nativeScene().mode == 0, "caller chooses received image mode explicitly")
    }
    test("invalid or missing HD parent never queues an id zero scene") {
        installed()
        for (parent in listOf(0L, -1L, 17L)) {
            queue.requests.clear(); db.images["987"] = longArrayOf(17, parent, 0, 100)
            expect(!api.downloadForMessage(message(), true), "invalid HD link rejected: $parent")
            expect(queue.requests.isEmpty(), "invalid HD request has no queue side effect: $parent")
        }
    }
    test("only exact complete HD parent reports original length") {
        installed(); db.parents["29"] = longArrayOf(100, 100)
        expect(api.isDownloadedForMessage(message()) && api.originalLengthForMessage(message()) == 100L, "HD parent complete exact length")
        expect(db.closed == db.queries.size, "HD cursors closed")
    }
    test("partial original remains pending") {
        installed(); db.parents["29"] = longArrayOf(99, 100)
        expect(!api.isDownloadedForMessage(message()) && api.originalLengthForMessage(message()) == 0L, "partial HD not complete")
    }
    test("offset above total does not masquerade as complete") {
        installed(); db.parents["29"] = longArrayOf(101, 100)
        expect(!api.isDownloadedForMessage(message()), "overlong HD status rejected")
    }
    test("zero-length HD and missing parent never certify original") {
        installed(); db.parents["29"] = longArrayOf(0, 0)
        expect(!api.isDownloadedForMessage(message()), "empty HD rejected")
        db.parents.clear(); expect(api.originalLengthForMessage(message()) == 0L, "missing HD rejected")
    }
    test("positive dangling HD link never constructs or queues an original scene") {
        installed(); db.parents.clear()
        expect(!api.downloadForMessage(message()), "positive parent id alone is not a usable original record")
        expect(queue.requests.isEmpty(), "missing positive parent never enters the native queue")
        expect(db.closed == db.queries.size, "missing parent lookup closes every cursor")
        expect(!api.downloadForMessage(message(), false), "legacy HD preference also rejects a dangling parent")
        expect(queue.requests.isEmpty(), "legacy original policy never silently downgrades to normal")
    }
    test("same positive HD parent link becomes admissible after its row appears") {
        installed(); db.parents.clear()
        expect(!api.downloadForMessage(message()), "late parent is initially a transient miss")
        expect(queue.requests.isEmpty(), "initial missing parent has no queue side effects")
        db.parents["29"] = longArrayOf(0, 100)
        expect(api.downloadForMessage(message()), "same image and parent ids recover after parent insertion")
        expect(nativeScene().mode == 1, "recovered parent preserves original mode")
        expect(db.closed == db.queries.size, "missing and later available parent cursors close")
    }
    test("present zero-length HD row is downloadable rather than mistaken for missing") {
        installed(); db.parents["29"] = longArrayOf(0, 0)
        expect(api.downloadForMessage(message()), "existing zero-length HD parent may be filled by native download")
        expect(nativeScene().mode == 1, "zero-length existing parent uses original mode")
        expect(api.originalLengthForMessage(message()) == 0L, "download admission never certifies empty HD completion")
    }
    test("HD parent identity must match its linked id and owning server message") {
        installed(); db.parents["29"] = longArrayOf(100, 100)
        for (identity in listOf(longArrayOf(30, 0), longArrayOf(29, 988), longArrayOf(29, -1))) {
            queue.requests.clear(); db.parentIdentities["29"] = identity
            expect(!api.downloadForMessage(message()), "foreign HD parent cannot enter original queue: ${identity.toList()}")
            expect(queue.requests.isEmpty(), "identity rejection has no scene queue side effects")
            expect(api.originalLengthForMessage(message()) == 0L, "foreign HD progress never certifies this original")
        }
        for (server in listOf(0L, 987L)) {
            queue.requests.clear(); db.parentIdentities["29"] = longArrayOf(29, server)
            expect(api.downloadForMessage(message()) && nativeScene().mode == 1, "historical zero or matching HD server accepted: $server")
        }
        expect(db.closed == db.queries.size, "identity-checked HD cursors all close")
    }
    test("explicit normal request is isolated from missing or foreign HD parent") {
        installed(); db.parents.clear()
        expect(api.downloadNormalForMessage(message()), "normal mode repairs the actual received row with missing HD parent")
        expect(nativeScene().mode == 0, "missing parent does not change forced normal mode")
        queue.requests.clear(); db.parents["29"] = longArrayOf(100, 100)
        db.parentIdentities["29"] = longArrayOf(29, 988)
        expect(api.downloadNormalForMessage(message()), "foreign HD parent never blocks explicit received normal mode")
        expect(nativeScene().mode == 0, "foreign parent cannot redirect explicit normal mode")
    }
    test("completed metadata still permits original redownload for a missing cache file") {
        installed(); db.parents["29"] = longArrayOf(100, 100)
        expect(api.downloadForMessage(message()) && nativeScene().mode == 1, "explicit original request is still dispatched")
    }
    test("invalid identity or non-image cannot cause native side effects") {
        installed()
        for (msg in listOf(message(id = 0), message(svr = 0), message(type = 1), message(talker = ""))) {
            expect(!api.downloadForMessage(msg) && !api.isDownloadedForMessage(msg), "invalid native message rejected")
        }
        expect(queue.requests.isEmpty() && db.queries.isEmpty(), "invalid message skips database/queue")
    }
    test("missing image record and invalid image id never submit") {
        installed(); db.images.clear(); expect(!api.downloadForMessage(message()), "absent image record")
        db.images["987"] = longArrayOf(0, 29, 0, 100); expect(!api.downloadForMessage(message()), "invalid image id")
        expect(queue.requests.isEmpty(), "no queue side effects")
    }
    test("database unready or queue rejection is not reported as success") {
        installed(); WeChatApis.db = null; expect(!api.downloadForMessage(message()), "database unready")
        WeChatApis.db = t.mma.hooks.api.core.Database().also { it.images["987"] = longArrayOf(17, 29, 0, 100) }
        queue.accepted = false; expect(!api.downloadForMessage(message()), "queue rejection surfaced")
    }
    test("legacy AutoCache keeps original preference through shared service") {
        installed(); expect(api.downloadForMessage(message(), false) && nativeScene().mode == 1, "HD parent forces original for AutoCache")
        queue.requests.clear(); db.images["987"] = longArrayOf(17, 0, 12, 12)
        expect(api.isDownloadedForMessage(message(), false), "legacy completed normal image allowed only for AutoCache")
        expect(api.downloadForMessage(message(), false) && nativeScene().mode == 0, "explicit normal repair submits even when its database row is complete")
    }
    test("original throwable is logged once per install stage") {
        val error = IllegalStateException("fixture install failure")
        context.manager.error = error
        repeat(3) { expect(!api.installNativeDownload(context), "install failure propagated") }
        expect(RuntimeLogStore.errors.size == 1 && RuntimeLogStore.errors.single() === error, "original install throwable retained and limited")
    }
    test("status and length failures preserve original throwables without polling log floods") {
        installed(); val error = IllegalStateException("fixture database failure"); db.error = error
        repeat(3) { expect(!api.isDownloadedForMessage(message()), "status read fails closed"); expect(api.originalLengthForMessage(message()) == 0L, "length read fails closed") }
        expect(RuntimeLogStore.errors.size == 2 && RuntimeLogStore.errors.all { it === error }, "one original stack per status/length stage")
    }
    test("native queue throwable is retained once per submit stage") {
        installed(); val error = IllegalStateException("fixture queue failure"); queue.error = error
        repeat(3) { expect(!api.downloadForMessage(message()), "submit error returned false") }
        expect(RuntimeLogStore.errors.size == 1 && RuntimeLogStore.errors.single() === error, "original submit throwable limited")
    }
    test("explicit normal fallback forces mode zero despite HD parent") {
        installed(); db.images["987"] = longArrayOf(17, 29, 0, 100); db.parents["29"] = longArrayOf(100, 100)
        expect(api.downloadNormalForMessage(message()), "normal fallback request admitted with complete HD parent")
        val scene = nativeScene()
        expect(scene.imageId == 17L && scene.messageId == 123L && scene.talker == "room@chatroom", "normal fallback retains received image/message/talker ids")
        expect(scene.mode == 0 && scene.source == 0, "forced normal fallback bypasses HD parent and uses mode zero")
    }
    test("normal fallback honors queue rejection and validates message identity") {
        expect(!api.downloadNormalForMessage(message()) && queue.requests.isEmpty(), "uninstalled normal service has no request")
        installed()
        for (msg in listOf(message(id = 0), message(svr = 0), message(type = 1), message(talker = ""))) {
            expect(!api.downloadNormalForMessage(msg), "invalid normal identity rejected")
        }
        expect(db.queries.isEmpty() && queue.requests.isEmpty(), "invalid normal identity skips database and queue")
        queue.accepted = false
        expect(!api.downloadNormalForMessage(message()), "normal queue rejection returned false")
        expect(nativeScene().mode == 0, "rejected normal request still used mode zero with partial HD parent")
    }
    test("normal fallback and legacy policy stay distinct with a partial HD parent") {
        installed(); db.parents["29"] = longArrayOf(50, 100)
        expect(api.downloadNormalForMessage(message()) && nativeScene().mode == 0, "normal fallback overrides incomplete HD parent")
        queue.requests.clear()
        expect(api.downloadForMessage(message(), false) && nativeScene().mode == 1, "legacy boolean still selects original with HD parent")
        expect(db.closed == db.queries.size, "normal and legacy cursors close")
    }
    test("received normal mode zero preserves exact six scene arguments") {
        installed(); db.images["987"] = longArrayOf(17, 0, 0, 100)
        expect(api.downloadForMessage(message(), false), "normal receive request admitted")
        val scene = nativeScene()
        expect(scene.imageId == 17L && scene.messageId == 123L && scene.talker == "room@chatroom", "normal scene uses normal id/local message/talker")
        expect(scene.mode == 0 && scene.source == 0, "normal scene receives mode zero, source zero")
        expect(!api.isDownloadedForMessage(message(), false), "partial normal remains pending")
        db.images["987"] = longArrayOf(17, 0, 100, 100)
        expect(api.isDownloadedForMessage(message(), false), "exact full normal row completes")
        expect(api.originalLengthForMessage(message()) == 0L, "normal status never masquerades as original")
    }
    test("shared snapshot records normal and partial HD without conflating completion") {
        installed(); db.images["987"] = longArrayOf(17, 29, 12, 12); db.parents["29"] = longArrayOf(50, 100)
        val info = api.imageDownloadInfoForMessage(message())!!
        expect(info.imageId == 17L && info.originalId == 29L, "both native row ids retained")
        expect(info.normalOffset == 12L && info.normalLength == 12L, "normal metadata retained")
        expect(info.originalOffset == 50L && info.originalLength == 100L, "HD progress retained")
        expect(info.completeLength(false) == 12L && info.completeLength(true) == 0L, "quality-specific completion")
        expect(db.closed == db.queries.size, "snapshot closes both cursors")
    }
    test("invalid self HD link cannot force normal request into HD") {
        installed(); db.images["987"] = longArrayOf(17, 17, 100, 100)
        val info = api.imageDownloadInfoForMessage(message())!!
        expect(info.originalId == 0L && info.completeLength(true) == 0L, "self reference normalized to absent HD")
        expect(api.downloadForMessage(message(), false) && nativeScene().mode == 0, "normal repair remains mode zero")
    }
    test("sequential same-id CDN qualities use unique keys and isolated callback routes") {
        val manager = CdnManagerFixture.shared; manager.tasks.clear()
        val api = cdnApi()
        val directory = File(System.getenv("HCHAT_TEST_TMP"), "cdn-sequential").apply { mkdirs() }
        val delivered = ConcurrentHashMap<Int, String>(); val errors = ConcurrentHashMap<Int, String>()
        for (index in 0 until 128) {
            val target = File(directory, "image-$index.bin")
            expect(api.downloadCdn("", "fixture-cdn-id", "fixture-key", target.absolutePath, index % 3 + 1,
                object : WeChatImageApi.DownloadCallback {
                    override fun onSuccess(file: File) { delivered[index] = file.absolutePath }
                    override fun onError(message: String) { errors[index] = message }
                }), "same CDN fileid submits without fileKey deduplication")
        }
        expect(manager.tasks.size == 128 && errors.isEmpty(), "every sequential request owns a unique native route")
        expect(manager.tasks.keys.all { it.startsWith("fk_dl_") && it.length <= 48 }, "FK prefix and compact bounded keys retained")
        for (key in manager.tasks.keys.sortedDescending()) manager.finish(key)
        expect(delivered.size == 128, "each sequential callback delivered")
        for (index in 0 until 128) expect(delivered[index] == File(directory, "image-$index.bin").absolutePath, "callback keeps its own target")
        manager.tasks.clear()
    }
    test("concurrent APIs requesting same CDN id keep all request keys and callback routes") {
        val manager = CdnManagerFixture.shared; manager.tasks.clear()
        val directory = File(System.getenv("HCHAT_TEST_TMP"), "cdn-concurrent").apply { mkdirs() }
        val delivered = ConcurrentHashMap<Int, String>(); val errors = ConcurrentHashMap<Int, String>()
        val apis = listOf(cdnApi(), cdnApi())
        val executor = Executors.newFixedThreadPool(8); val start = CountDownLatch(1)
        try {
            val futures = (0 until 256).map { index -> executor.submit<Boolean> {
                start.await()
                apis[index % apis.size].downloadCdn("", "fixture-cdn-id", "fixture-key",
                    File(directory, "image-$index.bin").absolutePath, index % 3 + 1,
                    object : WeChatImageApi.DownloadCallback {
                        override fun onSuccess(file: File) { delivered[index] = file.absolutePath }
                        override fun onError(message: String) { errors[index] = message }
                    })
            } }
            start.countDown()
            expect(futures.all { it.get(20, TimeUnit.SECONDS) }, "all simultaneous native requests admitted")
            expect(manager.tasks.size == 256 && errors.isEmpty(), "same-millisecond CDN requests never share a fileKey")
            for (key in manager.tasks.keys.sorted()) manager.finish(key)
            expect(delivered.size == 256, "each concurrent callback delivered")
            for (index in 0 until 256) expect(delivered[index] == File(directory, "image-$index.bin").absolutePath, "concurrent callback target remains isolated")
        } finally { executor.shutdownNow(); manager.tasks.clear() }
    }
    println("RESULT native image API: $cases cases, $assertions assertions, ${failures.size} failures")
    if (failures.isNotEmpty()) throw AssertionError(failures.joinToString("\n"))
}
