package t.mma.hooks.items.quoteai.xiaowei

import android.content.Context
import android.os.Handler
import com.tencent.wechat.aff.chatbot.*
import com.tencent.wechat.zidl2.DestructorThread
import com.tencent.wechat.zidl2.ZidlBaseCaller
import de.robv.android.xposed.Hooks
import java.io.File
import t.mma.utils.HLog
import t.mma.utils.KavaReflector

object Host {
    val events = ArrayList<String>()
    val references = ArrayList<b3>()
    val launch = ZIDL__nzUsqdwB()
    var request = ""
    var key = ""
    var configured = false
    var emitLaunch = true
    var emitEarly = true
    var sidReady = true
    var roundSid = "sid"
    var keySid = "sid"
    var round = 1L
    var startError = 0L
    var claimSid = "sid"
    var claimRevision = 1L
    var claimPending = true
    var pictureRevision = 1L
    var pictureError = 0L
    var pictureReport = false
    var submitRevision = 1L
    var submitError = 0L
    var changeRevision = false
    var imageBusy = false
    var serviceMissing = false
    var serviceRegisters = true
    var serviceFailure: Throwable? = null
    var missingSingleton = ""
    var zeroHandle = false
    var constructorBeforeLifecycle = false
    var constructorAfterLifecycle = false
    var constructForeign = false
    var concurrentForeign = false
    var allowOffMain = false
    var foreignObserver: c3? = null
    var dropThrows = false
    var synchronousFence = false
    var startHook: (() -> Unit)? = null
    var encodingHook: (() -> Unit)? = null
    var reportStub: ZIDL_E4jAvA0rDGB? = null
    var attached: c3? = null
    var detached: ZidlBaseCaller? = null
    var cancelled = 0L
    var destroyedReuse = ""
    var fence: r0? = null
    var alive = true
    var originalLifecycle = 0
    var originalReports = 0
    var originalLaunch = 0
    var originalDismiss = 0
    var originalDestroy = 0
    val presentations = ArrayList<Pair<String, Long>>()
    fun native(event: String) { check(Handler.executing || allowOffMain) { "JNI off main: $event" }; events.add(event) }
    fun emit(type: Int, sid: String, query: Long, answer: Long, trace: String) {
        reportStub?.ZIDL_A(type, sid.toByteArray(), query, answer, 777, 888, trace.toByteArray())
    }
    fun fenceComplete() {
        val callback = fence ?: return
        val thread = Thread { callback.complete(true) }; thread.start(); thread.join()
    }
    fun drop() {
        for (reference in references.toList()) if (reference.isEnqueued) {
            DestructorThread.DestructorList.drop(reference)
        }
    }
    fun reset() {
        Handler.reset(); Hooks.reset(); HLog.errors.clear(); KavaReflector.wrongDescriptor = false
        events.clear(); references.clear(); presentations.clear(); request = ""; key = ""; configured = false
        emitLaunch = true; emitEarly = true; sidReady = true; roundSid = "sid"; keySid = "sid"
        round = 1; startError = 0; claimSid = "sid"; claimRevision = 1; claimPending = true
        pictureRevision = 1; pictureError = 0; pictureReport = false; submitRevision = 1; submitError = 0
        changeRevision = false; imageBusy = false; constructorBeforeLifecycle = false
        serviceMissing = false; serviceRegisters = true
        serviceFailure = null; missingSingleton = ""; zeroHandle = false
        constructorAfterLifecycle = false; dropThrows = false; synchronousFence = false
        constructForeign = false; concurrentForeign = false; allowOffMain = false; foreignObserver = null
        startHook = null; encodingHook = null; reportStub = null; attached = null; detached = null
        cancelled = 0; destroyedReuse = ""; fence = null; alive = true
        originalLifecycle = 0; originalReports = 0; originalLaunch = 0; originalDismiss = 0; originalDestroy = 0
        n8.a = null // Cold start: normal service lookup runs host-owned onCreate registration.
    }
}

internal object XiaoweiWire {
    fun imageMd5(file: File) = "fixture-image-md5"
    fun textRequest(business: String, reuse: String, input: XiaoweiInput): ByteArray {
        Host.encodingHook?.invoke(); return "$business|text|${input.marker}".toByteArray()
    }
    fun pictureRequest(business: String, input: XiaoweiInput) = "$business|image|${input.marker}".toByteArray()
    fun readStart(bytes: ByteArray): XiaoweiStart {
        val values = bytes.toString(Charsets.UTF_8).split(','); return XiaoweiStart(values[0].toLong(), values[1].toLong())
    }
    fun readReceipt(bytes: ByteArray, claim: Boolean): XiaoweiReceipt {
        val values = bytes.toString(Charsets.UTF_8).split('|')
        return XiaoweiReceipt(values[0], values[1].toLong(), values[2].toLong(), values[3].toBoolean())
    }
}

private class TestSession(loader: ClassLoader = Context::class.java.classLoader) {
    var current = true
    var cleaned = 0
    val reports = ArrayList<XiaoweiReport>()
    val errors = ArrayList<Throwable>()
    val coordinator = XiaoweiRequestCoordinator()
    val session = XiaoweiHostSession(Context(), loader, { current }, object : XiaoweiHostSession.Listener {
        override fun report(report: XiaoweiReport) { reports.add(report); coordinator.report(report) }
        override fun error(error: Throwable) { errors.add(error) }
        override fun cleaned() { cleaned++ }
    })
    fun start(image: Boolean = false) {
        check(session.cleanupComplete) { "constructor without JNI is already idle" }
        session.start(XiaoweiInput("question", "quoted", if (image) File("fixture.img") else null, "marker"))
        check(!session.cleanupComplete) { "start clears cleanup gate synchronously" }
    }
    fun finish(observer: Boolean = true) {
        session.close()
        val before = Host.events.toList()
        session.cancel(); session.close()
        check(Host.events == before) { "cancel/close must enqueue only" }
        Handler.drain()
        if (observer) {
            check(!session.cleanupComplete) { "observer drop must precede lease release" }
            Host.fenceComplete(); Handler.drain(); Host.drop(); Handler.drain()
        }
        check(session.cleanupComplete) { "owned lifecycle complete: ${Host.events}" }
        check(cleaned == 1) { "one cleanup callback" }
        check(Hooks.count() == 0) { "all request hooks released" }
        session.close(); Handler.drain(); check(cleaned == 1)
    }
}

private fun textIdentity() {
    Host.reset(); Host.sidReady = false
    val test = TestSession(); test.start(); check(Host.events.isEmpty()); Handler.drain()
    check(test.reports.isEmpty() && Host.originalLifecycle == 0 && Host.references.size == 1)
    check(Host.attached != null && Host.reportStub!!.a is ia3.y5)
    Host.launch.ZIDL_A("other_2".toByteArray(), 1, 0, ByteArray(0)); check(Host.originalLaunch == 1)
    ZIDL_E4jAvA0rDGB(ia3.y5(ia3.a6.a)).ZIDL_A(1, "sid".toByteArray(), 7, 0, 0, 0, "trace".toByteArray())
    check(Host.originalReports == 1) { "foreign marker proceeds to host bridge" }
    Host.sidReady = true; Handler.advance(50)
    check(test.reports == listOf(XiaoweiReport(7, 0, "trace"))) { "early report waits for dual SID" }
    Host.emit(1, "foreign-sid", 99, 0, "wrong"); Handler.drain(); check(test.reports.size == 1)
    Host.emit(1, "sid", 7, 0, "trace"); Handler.drain(); check(test.reports.size == 1)
    Host.emit(3, "sid", 7, 55, "trace"); Handler.drain(); check(test.reports.last().answerId == 55L)
    test.session.presentation(true); Handler.drain(); check(Host.presentations.size == 1)
    test.session.presentation(false); test.session.presentation(true); Handler.drain(); check(Host.presentations.size == 1)
    Host.launch.ZIDL_A(Host.key.toByteArray(), 2, 0, ByteArray(0)); Handler.drain()
    check(Host.presentations.map { it.second } == listOf(1L, 2L))
    test.finish(); check(Host.cancelled == 1L && Host.detached === Host.attached)
    check(Host.events.indexOf("detach") < Host.events.indexOf("fence"))
    check(Host.events.indexOf("fence") < Host.events.indexOf("drop"))
}

private fun cancellationRaces() {
    Host.reset(); val empty = TestSession(); empty.session.close(); Handler.drain()
    check(empty.session.cleanupComplete && empty.cleaned == 1 && Host.events.isEmpty())
    Host.reset(); val encoding = TestSession(); Host.encodingHook = { encoding.session.cancel() }
    encoding.start(); Handler.drain(); check(Host.events.isEmpty())
    check(encoding.session.cleanupComplete && encoding.cleaned == 1)
    Host.reset(); val duringStart = TestSession(); Host.startHook = { duringStart.session.cancel() }
    duringStart.start(); Handler.drain(); duringStart.finish()
    check(duringStart.reports.isEmpty())
    Host.reset(); val stale = TestSession(); stale.start(); stale.current = false; Handler.drain()
    check(stale.session.cleanupComplete && Host.events.isEmpty())
}

private fun installationFailures() {
    Host.reset(); KavaReflector.wrongDescriptor = true
    val descriptor = TestSession(); descriptor.start(); Handler.drain()
    check(descriptor.errors.size == 1 && descriptor.session.cleanupComplete && Hooks.count() == 0)
    Host.reset(); Hooks.failRegistration = 4
    val installation = TestSession(); installation.start(); Handler.drain()
    check(installation.errors.size == 1 && installation.session.cleanupComplete && Hooks.count() == 0)
    Host.reset(); Host.constructorAfterLifecycle = true
    val partial = TestSession(); partial.start(); Handler.drain()
    check(!partial.session.cleanupComplete && partial.errors.size == 1)
    check(partial.errors.single().cause?.message == "constructor after lifecycle") { "constructor root cause preserved" }
    partial.finish(); check(Host.events.none { it == "start-text" })
    for (registration in 1..7) {
        Host.reset(); Hooks.failRegistration = registration
        val failed = TestSession(); failed.start(); Handler.drain()
        check(failed.errors.size == 1 && failed.session.cleanupComplete && Hooks.count() == 0) {
            "partial hook install $registration releases all prior handles"
        }
    }
}

private fun reportFailure() {
    Host.reset(); val test = TestSession(); test.start(); Handler.drain()
    Host.emit(1, "sid", 7, 0, "conflicting-trace"); Handler.drain()
    check(test.errors.size == 1); test.finish()
    check(test.reports.size == 1)
    Host.reset(); val early = TestSession(); Host.sidReady = false; early.start(); Handler.drain()
    repeat(8) { Host.emit(1, "foreign-$it", 8 + it.toLong(), 0, "t") }
    Handler.drain(); check(early.errors.size == 1)
    Host.sidReady = true; early.finish()
}

private fun pictureFlow() {
    check(b2::class.java.declaredMethods.none { it.name == "toByteArray" }) { "serializer must be inherited" }
    Host.reset(); val picture = TestSession(); picture.start(true); Handler.drain()
    check(picture.errors.isEmpty() && Host.originalLaunch == 0 && Host.originalLifecycle == 0)
    check(Host.events.filter { it in listOf("start-picture", "claim", "bind-picture", "submit-picture") } ==
        listOf("start-picture", "claim", "bind-picture", "submit-picture"))
    picture.finish(); check(Host.destroyedReuse == "fixture-image-md5")
    check(Host.events.containsAll(listOf("construct-observer", "attach", "detach", "fence")))
    Host.reset(); Host.claimSid = "wrong"; val claim = TestSession(); claim.start(true); Handler.drain()
    check(claim.errors.size == 1 && "bind-picture" !in Host.events && "submit-picture" !in Host.events)
    claim.finish()
    Host.reset(); Host.changeRevision = true; val changed = TestSession(); changed.start(true); Handler.drain()
    check(changed.errors.size == 1 && "bind-picture" in Host.events && "submit-picture" !in Host.events)
    changed.finish()
    Host.reset(); Host.imageBusy = true; val busy = TestSession(); busy.start(true); Handler.drain()
    check(busy.errors.size == 1 && "start-picture" !in Host.events); busy.finish()
    Host.reset(); Host.pictureReport = true
    val imageText = TestSession(); imageText.start(true); Handler.drain()
    check(imageText.reports == listOf(XiaoweiReport(7, 55, "trace"))) { "image-to-text uses owned SID reports" }
    imageText.session.presentation(true); Handler.drain()
    check(Host.presentations.isEmpty()) { "picture launch submit already completes presentation stage" }
    Host.emit(3, "foreign", 99, 123, "other"); Handler.drain(); check(imageText.reports.size == 1)
    imageText.finish(); check(Host.cancelled == 0L) { "picture has no headless round to cancel" }
}

private fun strictIdentityReports() {
    Host.reset(); val complete = TestSession(); complete.start(); Handler.drain()
    Host.emit(3, "sid", 7, 55, "trace"); Handler.drain()
    Host.emit(3, "sid", 7, 56, "trace"); Handler.drain()
    check(complete.errors.size == 1 && complete.reports.last().answerId == 55L)
    complete.finish()
    Host.reset(); Host.sidReady = false
    val early = TestSession(); early.start(); Handler.drain()
    Host.emit(3, "sid", 7, 55, "trace"); Host.emit(3, "sid", 7, 56, "trace")
    Host.sidReady = true; Handler.advance(50)
    check(early.errors.size == 1 && early.reports.isEmpty()) { "early final IDs never overwrite conflicts" }
    early.finish()
    Host.reset(); val malformed = TestSession(); malformed.start(); Handler.drain()
    Host.reportStub!!.ZIDL_A(1, "sid".toByteArray(), 7, 0, 0, 0, byteArrayOf(0xc3.toByte(), 0x28))
    Handler.drain(); check(malformed.errors.size == 1)
    malformed.finish()
    Host.reset(); val foreign = TestSession(); foreign.start(); Handler.drain()
    val prefix = Host.originalLaunch
    Host.launch.ZIDL_A(byteArrayOf(0xc3.toByte(), 0x28), 2, 0, ByteArray(0))
    Handler.drain(); check(Host.originalLaunch == prefix + 1 && foreign.errors.isEmpty())
    foreign.finish()
}

private fun textCompletionSignals() {
    fun bind(test: TestSession) {
        test.coordinator.update(XiaoweiStoreUpdate(77, "trace", "readable full snapshot", 55, null, true))
        check(test.coordinator.snapshot().let { it.newText && !it.textEnded }) {
            "readable, marker-bound text without a report is not host-final"
        }
    }
    Host.reset(); Host.emitEarly = false
    val pending = TestSession(); bind(pending); pending.start(); Handler.drain()
    Host.emit(1, "sid", 7, 0, "trace"); Handler.drain()
    Host.emit(2, "sid", 7, 55, "trace"); Handler.drain()
    Host.emit(3, "sid", 7, 0, "trace"); Host.emit(3, "sid", 7, -1, "trace"); Handler.drain()
    check(pending.reports == listOf(XiaoweiReport(7, 0, "trace")))
    check(!pending.coordinator.snapshot().textEnded) { "query-ready, first token or invalid answer is not final" }
    Host.emit(3, "foreign-sid", 7, 55, "trace"); Handler.drain()
    check(!pending.coordinator.snapshot().textEnded)
    // The full merged report retains the owned type1 trace when type3 omits it.
    val callback = Thread { Host.emit(3, "sid", 7, 55, "") }; callback.start(); callback.join()
    Host.emit(1, "sid", 7, 0, "trace"); Handler.drain()
    check(pending.coordinator.snapshot().let { it.newText && it.textEnded && it.text == "readable full snapshot" })
    check(!pending.coordinator.snapshot().newText) { "unchanged final transition delivered exactly once" }
    pending.finish()

    Host.reset(); Host.emitEarly = false
    val untraced = TestSession(); bind(untraced); untraced.start(); Handler.drain()
    Host.emit(3, "sid", 7, 55, ""); Handler.drain()
    check(untraced.reports.isEmpty() && !untraced.coordinator.snapshot().textEnded)
    Host.emit(1, "sid", 7, 0, "trace"); Handler.drain()
    check(untraced.coordinator.snapshot().textEnded) { "later trace reconciles a valid early answer" }
    untraced.finish()

    Host.reset(); Host.emitEarly = false; Host.sidReady = false
    val early = TestSession(); bind(early); early.start(); Handler.drain()
    Host.emit(1, "sid", 7, 0, "trace"); Host.emit(3, "sid", 7, 55, ""); Handler.drain()
    check(early.reports.isEmpty() && !early.coordinator.snapshot().textEnded)
    Host.sidReady = true; Handler.advance(1000)
    check(early.coordinator.snapshot().textEnded) { "early completion waits for dual SID ownership and scheduled identity retry" }
    early.finish()

    Host.reset(); Host.emitEarly = false
    val picture = TestSession(); bind(picture); picture.start(true); Handler.drain()
    check(picture.reports.isEmpty() && !picture.coordinator.snapshot().textEnded) {
        "picture launch plus readable text must not invent a headless final"
    }
    picture.finish()
}

private fun foreignObserverConstruction() {
    Host.reset(); Host.constructForeign = true
    val test = TestSession(); test.start(); Handler.drain()
    check(test.errors.isEmpty() && Host.foreignObserver != null)
    check(Host.references.size == 2 && Host.originalLifecycle == 1) {
        "foreign same-thread c3 keeps its original lifecycle"
    }
    check(Host.attached !== Host.foreignObserver)
    val globalRef = Host.references[0]
    test.finish()
    check(Host.detached !== Host.foreignObserver && !globalRef.isEnqueued && globalRef.get() === Host.foreignObserver) {
        "never detach, clear or enqueue the host-global observer"
    }
}

private fun concurrentForeignObserverConstruction() {
    Host.reset(); Host.concurrentForeign = true
    val test = TestSession(); test.start(); Handler.drain()
    check(test.errors.isEmpty() && Host.foreignObserver != null)
    check(Host.references.size == 2 && Host.originalLifecycle == 1) {
        "concurrent foreign c3 keeps its original lifecycle"
    }
    check(Host.attached !== Host.foreignObserver)
    val globalRef = Host.references.first { it.get() === Host.foreignObserver }
    test.finish()
    check(Host.detached !== Host.foreignObserver && !globalRef.isEnqueued &&
        globalRef.get() === Host.foreignObserver) {
        "never detach, clear or enqueue the concurrent host-global observer"
    }
}

private fun uncertainCleanup() {
    Host.reset(); Host.synchronousFence = true
    val fence = TestSession(); fence.start(); Handler.drain(); fence.session.close(); Handler.drain()
    check(!fence.session.cleanupComplete && fence.errors.size == 1 && Host.references.none { it.isEnqueued })
    Host.synchronousFence = false; Host.fenceComplete(); Handler.drain(); Host.drop(); Handler.drain()
    check(fence.session.cleanupComplete && fence.cleaned == 1)
    Host.reset(); Host.constructorBeforeLifecycle = true
    val unknown = TestSession(); unknown.start(); Handler.drain()
    check(!unknown.session.cleanupComplete && unknown.errors.size == 1)
    check(unknown.errors.single().cause?.message == "constructor before lifecycle")
    check("detach" !in Host.events && "destroy" !in Host.events) { "unknown native ownership stays pinned" }
    Host.reset(); Host.emitLaunch = false
    val missing = TestSession(); missing.start(); Handler.drain()
    repeat(8) { Handler.advance(6400) }
    check(missing.errors.isEmpty() && missing.reports.isEmpty() && !missing.session.cleanupComplete)
    check("destroy" !in Host.events) { "never destroy an unowned instance" }
    Host.launch.ZIDL_A(Host.key.toByteArray(), 1, 0, ByteArray(0)); Handler.drain()
    check(missing.reports == listOf(XiaoweiReport(7, 0, "trace"))) { "late OnFinish launch can bind after 50 seconds" }
    missing.finish()
    Host.reset(); Host.sidReady = false
    val delayedSid = TestSession(); delayedSid.start(); Handler.drain()
    repeat(12) { Handler.advance(6400) }
    check(delayedSid.errors.isEmpty() && delayedSid.reports.isEmpty())
    Host.sidReady = true; Handler.advance(1000)
    check(delayedSid.reports.size == 1); delayedSid.finish()
    Host.reset(); Host.roundSid = "wrong-sid"
    val mismatch = TestSession(); mismatch.start(); Handler.drain()
    check(mismatch.errors.size == 1 && mismatch.reports.isEmpty())
    mismatch.finish(); check(Host.cancelled == 0L) { "mismatched SID never cancels an unverified round" }
}

private fun lazyServiceRegistration() {
    for (image in listOf(false, true)) {
        Host.reset()
        check(n8.a == null)
        val cold = TestSession(); cold.start(image); Handler.drain()
        check(cold.errors.isEmpty() && n8.a === h00.v.a)
        check(Host.events.first() == "service-lookup" && Host.events.count { it == "service-lookup" } == 1)
        check(Host.events.indexOf("service-lookup") < Host.events.indexOf("construct-observer"))
        cold.finish()
        Host.reset(); n8.a = h00.v.a; Host.serviceRegisters = false
        val warm = TestSession(); warm.start(image); Handler.drain()
        check(warm.errors.isEmpty() && n8.a === h00.v.a && Host.events.first() == "service-lookup")
        warm.finish()
    }
    for (mode in 0..2) {
        Host.reset()
        when (mode) {
            0 -> Host.serviceMissing = true
            1 -> Host.serviceRegisters = false
            2 -> n8.a = object : com.tencent.wechat.zidl2.ZidlStubCreator {}
        }
        val failed = TestSession(); failed.start(true); Handler.drain()
        check(failed.errors.single() is XiaoweiFailure)
        check((failed.errors.single() as XiaoweiFailure).stage == XiaoweiFailureStage.SESSION)
        check(Host.events == listOf("service-lookup") && failed.session.cleanupComplete && Hooks.count() == 0)
        check(n8.a !== h00.v.a) { "module must not replace missing/foreign registration" }
    }
}

private fun sessionDiagnostic(test: TestSession, code: String, original: Throwable? = null) {
    val failure = test.errors.single() as XiaoweiFailure
    check(failure.stage == XiaoweiFailureStage.SESSION && failure.panelMessage.contains("XW-S1-$code")) {
        "exact initialization step missing: ${failure.panelMessage}"
    }
    check(failure.panelMessage.length <= 120 && listOf("secret", "private", "raw-sid", "http").none {
        failure.panelMessage.contains(it)
    }) { "initialization diagnostics must contain only fixed local labels" }
    var root: Throwable = failure
    repeat(12) { root.cause?.takeIf { it !== root }?.let { root = it } }
    if (original != null) check(root === original && HLog.errors.single() === original) {
        "original initialization Throwable must survive logging and panel wrapping"
    }
    check(test.session.cleanupComplete && test.cleaned == 1 && Hooks.count() == 0)
    check(Host.references.isEmpty() && Host.attached == null && Host.request.isEmpty() &&
        Host.cancelled == 0L && Host.destroyedReuse.isEmpty()) { "S1 failure must not submit or claim host state" }
}

private fun sessionDiagnostics() {
    Host.reset(); KavaReflector.wrongDescriptor = true
    val abi = TestSession(); abi.start(); Handler.drain(); sessionDiagnostic(abi, "A1")
    check(Host.events.isEmpty())
    Host.reset()
    val blocked = object : ClassLoader(Context::class.java.classLoader) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name.startsWith("com.tencent.wechat.")) throw ClassNotFoundException("private ABI")
            return super.loadClass(name, resolve)
        }
    }
    val missingAbi = TestSession(blocked); missingAbi.start(); Handler.drain(); sessionDiagnostic(missingAbi, "A1")
    check(Host.events.isEmpty())
    for (original in listOf(java.io.IOException("private secret raw-sid http://fixture"),
        UnsatisfiedLinkError("private secret"), IllegalStateException("private secret"))) {
        Host.reset(); Host.serviceFailure = original
        val service = TestSession(); service.start(); Handler.drain(); sessionDiagnostic(service, "A2", original)
        check(Host.events == listOf("service-lookup"))
    }
    Host.reset(); Host.serviceMissing = true
    val service = TestSession(); service.start(); Handler.drain(); sessionDiagnostic(service, "A2")
    for (foreign in listOf(false, true)) {
        Host.reset(); Host.serviceRegisters = false
        if (foreign) n8.a = object : com.tencent.wechat.zidl2.ZidlStubCreator {}
        val registration = TestSession(); registration.start(); Handler.drain(); sessionDiagnostic(registration, "A3")
        check(n8.a !== h00.v.a)
    }
    for (name in listOf("j3", "l2", "t0")) {
        Host.reset(); Host.missingSingleton = name
        val singleton = TestSession(); singleton.start(); Handler.drain(); sessionDiagnostic(singleton, "A4")
    }
    Host.reset(); Host.zeroHandle = true
    val handle = TestSession(); handle.start(); Handler.drain(); sessionDiagnostic(handle, "A4")
    for (registration in 1..7) {
        Host.reset(); Hooks.failRegistration = registration
        val hook = TestSession(); hook.start(); Handler.drain(); sessionDiagnostic(hook, "A5", Hooks.failure)
    }
}

fun main() {
    val tests = listOf(::sessionDiagnostics, ::textIdentity, ::cancellationRaces, ::installationFailures,
        ::reportFailure, ::pictureFlow, ::strictIdentityReports, ::foreignObserverConstruction,
        ::concurrentForeignObserverConstruction, ::uncertainCleanup, ::lazyServiceRegistration,
        ::textCompletionSignals)
    for (test in tests) { test(); println("PASS ${test.name}") }
    println("PASS ${tests.size} production-session groups; fake JNI/Handler/Xposed ABI only")
}
