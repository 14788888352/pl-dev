package t.mma.hooks.api.media

import t.mma.dexkit.DexMethodCache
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

private var cases = 0
private var assertions = 0
private val failures = mutableListOf<String>()
private lateinit var context: FeatureContext
private lateinit var api: WeChatImageApi
private val db get() = WeChatApis.db!!
private val queue get() = WeChatApis.queue
private fun message(id: Long = 123, svr: Long = 987, type: Int = 3, talker: String = "room@chatroom") =
    WeChatMessage(id, svr, type, 2, 0, 1, talker, "<msg><img /></msg>", "", "", "", 0)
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
        expect(api.downloadForMessage(message()), "native original still requested")
        expect(nativeScene().mode == 1, "never falls back to medium mode 0")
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
    println("RESULT native image API: $cases cases, $assertions assertions, ${failures.size} failures")
    if (failures.isNotEmpty()) throw AssertionError(failures.joinToString("\n"))
}
