package t.mma.hooks.items.quoteai.xiaowei

import android.content.Context
import android.os.Handler
import android.os.Looper
import de.robv.android.xposed.XC_MethodHook
import java.io.IOException
import java.lang.ref.Reference
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.UUID
import t.mma.hooks.core.HookRegistry
import t.mma.utils.HLog
import t.mma.utils.KavaReflector

/** Fixed 8.0.80/3220 ABI. The backend owns the version gate and process-wide request lease. */
internal class XiaoweiHostSession(
    @Suppress("UNUSED_PARAMETER") context: Context,
    private val loader: ClassLoader,
    private val current: () -> Boolean,
    private val listener: Listener
) : AutoCloseable {
    interface Listener {
        fun report(report: XiaoweiReport)
        fun error(error: Throwable)
        fun cleaned() {}
    }

    private data class Signal(
        val sid: String, val query: Long, val answer: Long, val trace: String,
        val conflict: Boolean = false
    )

    private val lock = Any()
    private val main = Handler(Looper.getMainLooper())
    private val hooks = ArrayList<XC_MethodHook.Unhook>()
    private var captureHook: XC_MethodHook.Unhook? = null
    private var constructorHook: XC_MethodHook.Unhook? = null
    private var api: Abi? = null
    private var voice: Any? = null
    private var launch: Any? = null
    private var reddot: Any? = null
    @Volatile private var marker: Any? = null
    private var observer: Any? = null
    private var destructor: Reference<*>? = null
    private var constructing: Thread? = null
    private var constructionUnknown = false
    /**
     * Constructor hooks on API 102 run before a receiver exists, so a
     * constructor callback cannot be used to capture `thisObject`.  Keep a
     * per-thread stack instead: every exact c3(d3) constructor gets a frame,
     * including foreign nested observers, and readyForLifeCycle consumes only
     * the top frame belonging to this request's marker.
     */
    private data class ConstructionFrame(val target: Boolean, val receiver: Any?)
    private val constructionFrames = ThreadLocal<MutableList<ConstructionFrame>>()
    private var observerReleased = false
    private var destructorQueued = false
    private var detachRequested = false
    private var detachReturned = false
    private var fenceRequested = false
    private var fenceDone = false
    private var fenceCaller: Thread? = null
    private var fenceCallback: Any? = null
    private var callbacks = 0
    private var installing = false
    private var busy = false
    private var started = false
    private var startFinished = false
    private var startInvoked = false
    private var startReturned = false
    private var startRejected = false
    private var cancelRequested = false
    private var destroyRequested = false
    private var destroyed = false
    private var notAlive = false
    private var hooksClosed = false
    private var retiringHooks = false
    private var errorReported = false
    private val loggedStages = HashSet<String>()
    @Volatile private var failureStage = XiaoweiFailureStage.SESSION
    @Volatile private var sessionStep = XiaoweiSessionStep.INTERFACE
    private var cleanupNotified = false
    private var picture = false
    private var shown = false
    private var business = ""
    private var reuse = ""
    private var instance = ""
    private var sid = ""
    private var round = 0L
    private var revision = -1L
    private var acknowledged = -1L
    private var verified = false
    private var identityRejected = false
    private var query = 0L
    private var answer = 0L
    private var trace = ""
    private var published: XiaoweiReport? = null
    private val earlyReports = LinkedHashMap<String, Signal>()
    private var identityRetries = 0
    private var cleanupPolls = 0
    private var tickQueued = false
    @Volatile private var closed = false
    private val tick = Runnable {
        synchronized(lock) { tickQueued = false }
        dispatch()
    }

    /** Encoding/file IO runs on the caller's worker; all host JNI is posted to the main looper. */
    fun start(input: XiaoweiInput) {
        synchronized(lock) {
            check(!started && !closed) { "小微会话已启动或已关闭" }
            started = true
            picture = input.image != null
            business = "hchat_quote_${UUID.randomUUID()}"
        }
        try {
            failureStage = XiaoweiFailureStage.INPUT
            val key = input.image?.let(XiaoweiWire::imageMd5) ?: UUID.randomUUID().toString()
            val bytes = if (input.image == null) XiaoweiWire.textRequest(business, key, input)
                else XiaoweiWire.pictureRequest(business, input)
            synchronized(lock) { reuse = key }
            if (!main.post { startOnMain(bytes) }) throw IOException("小微主线程调度已关闭")
        } catch (error: Throwable) {
            synchronized(lock) { startFinished = true }
            fail("encode/start", error)
        }
    }

    fun presentation(visible: Boolean) {
        synchronized(lock) { shown = visible && !closed }
        schedule()
    }

    fun cancel() = close()

    /** Does not wait, call JNI, or destroy host-wide objects on its caller's thread. */
    override fun close() {
        synchronized(lock) {
            closed = true
            shown = false
            if (!started) startFinished = true
        }
        schedule()
    }

    val cleanupComplete: Boolean
        get() {
            val complete = synchronized(lock) {
                (!started && !closed) || (closed && hooksClosed && nativeCompleteLocked())
            }
            if (!complete && closed) schedule()
            return complete
        }

    private fun active(): Boolean {
        if (closed) return false
        if (current()) return !closed
        close()
        return false
    }

    private fun schedule(delay: Long = 0) {
        synchronized(lock) {
            if (hooksClosed) return
            if (tickQueued) {
                if (delay != 0L) return
                main.removeCallbacks(tick)
            }
            tickQueued = true
            if (!main.postDelayed(tick, delay)) {
                tickQueued = false
                HLog.e("[Hchat:QuoteAi/XiaoweiSession] 8.0.80/3220 main dispatch closed",
                    IOException("小微清理调度已关闭"))
            }
        }
    }

    private fun startOnMain(bytes: ByteArray) {
        synchronized(lock) { busy = true; installing = true }
        try {
            if (!active()) return
            failureStage = XiaoweiFailureStage.SESSION
            sessionStep = XiaoweiSessionStep.INTERFACE
            val a = Abi(loader)
            api = a
            // uy.e3.onCreate installs n8.a. Resolve the normal host service first:
            // checking registration before this lazy lookup rejects a cold start.
            sessionStep = XiaoweiSessionStep.SERVICE
            a.initializeService()
            sessionStep = XiaoweiSessionStep.REGISTRATION
            a.requireLaunchRegistration()
            sessionStep = XiaoweiSessionStep.HANDLERS
            voice = a.read(a.voiceSingleton, null) ?: throw IOException("小微文字服务尚未就绪")
            launch = a.read(a.launchSingleton, null) ?: throw IOException("小微会话服务尚未就绪")
            reddot = a.read(a.reddotSingleton, null) ?: throw IOException("小微派发服务尚未就绪")
            check(a.handler(voice) != 0L && a.handler(launch) != 0L) { "小微宿主句柄为空" }
            sessionStep = XiaoweiSessionStep.HOOKS
            installHooks(a)
            synchronized(lock) { installing = false }
            if (!active()) return
            failureStage = XiaoweiFailureStage.OBSERVER
            createObserver(a)
            if (!active()) return
            if (picture) startPicture(a, bytes) else startText(a, bytes)
        } catch (error: Throwable) {
            fail("start", error)
        } finally {
            synchronized(lock) {
                busy = false
                installing = false
                startFinished = true
                constructing = null
            }
            releaseCapture()
            schedule()
        }
    }

    private fun createObserver(a: Abi) {
        // The real Java bridge hard-casts d3 to ia3.y5. Only r0 completion uses a Proxy.
        marker = a.create(a.markerConstructor,
            a.read(a.markerOwner, null) ?: throw IOException("小微报告所有者尚未就绪"))
        synchronized(lock) { constructing = Thread.currentThread(); constructionUnknown = true }
        val created = try {
            a.create(a.observerConstructor, marker)
        } finally {
            synchronized(lock) { constructing = null }
            constructionFrames.remove()
        }
        synchronized(lock) {
            check(observer === created && destructor != null && !constructionUnknown) {
                "小微专属观察器生命周期尚未建立"
            }
        }
        releaseCapture()
        if (!active()) return
        // Detach targets this observer even when an attach invocation fails after side effects.
        a.call(a.attach, voice, created)
    }

    private fun startText(a: Abi, bytes: ByteArray) {
        if (!active()) return
        failureStage = XiaoweiFailureStage.TEXT_START
        synchronized(lock) { startInvoked = true }
        val result = XiaoweiWire.readStart(a.byteResult(a.call(a.start, voice, bytes)))
        synchronized(lock) {
            startReturned = true
            round = result.roundId
            startRejected = result.roundId == 0L && result.error == 1L
        }
        if (result.error != 0L || result.roundId <= 0L) throw IOException("微信未接受本次后台文字请求")
    }

    private fun startPicture(a: Abi, bytes: ByteArray) {
        failureStage = XiaoweiFailureStage.PICTURE_CONTEXT
        val config = a.pictureConfig(bytes)
        if (!active()) return
        val native = a.read(a.launchNative, launch) ?: throw IOException("小微图片服务尚未就绪")
        val handler = a.handler(launch)
        failureStage = XiaoweiFailureStage.PICTURE_START
        synchronized(lock) { startInvoked = true }
        val receipt = XiaoweiWire.readReceipt(a.byteResult(a.call(a.pictureStart, launch, config)), false)
        synchronized(lock) {
            if (!ownsLocked(receipt.key, true) || receipt.revision <= 0 || receipt.error != 0L ||
                (revision >= 0 && revision != receipt.revision)) throw IOException("小微图片启动回执不匹配")
            revision = receipt.revision
            startReturned = true
        }
        if (!active()) return
        val session = a.scalar(a.call(a.keySid, launch, receipt.key), 512)
        if (session.isBlank()) throw IOException("微信尚未为本次图片建立后台会话")
        synchronized(lock) { sid = session }
        if (!active()) return
        failureStage = XiaoweiFailureStage.PICTURE_CLAIM
        val keyBytes = receipt.key.toByteArray(Charsets.UTF_8)
        val claim = XiaoweiWire.readReceipt(a.byteResult(a.call(a.claim, native, handler, keyBytes)), true)
        if (!claim.pending || claim.revision != receipt.revision || claim.key != session ||
            a.call(a.keySid, launch, receipt.key) != session) throw IOException("小微图片认领回执不匹配")
        if (!active()) return
        a.call(a.bindPicture, native, handler, keyBytes, session.toByteArray(Charsets.UTF_8))
        synchronized(lock) {
            if (destroyed || revision != receipt.revision) throw IOException("小微图片轮次已变化")
        }
        if (!active()) return
        failureStage = XiaoweiFailureStage.PICTURE_SUBMIT
        val submitted = XiaoweiWire.readReceipt(a.byteResult(a.call(a.submitPicture, native,
            handler, keyBytes, receipt.revision, ByteArray(0))), false)
        if (submitted.revision != receipt.revision || submitted.error != 0L ||
            (submitted.key.isNotEmpty() && submitted.key != receipt.key)) {
            throw IOException("微信未接受本次后台图片请求")
        }
        synchronized(lock) {
            if (destroyed || revision != receipt.revision) throw IOException("小微图片轮次已变化")
            verified = true
            earlyReports[session]?.let(::acceptLocked)
            earlyReports.clear()
        }
    }

    private fun installHooks(a: Abi) {
        hook(a.launchAction) { param ->
            val key = bytes(param.args[0], 160) ?: return@hook
            val own = synchronized(lock) { ownsLocked(key, true) }
            if (own) ownedCallback {
                param.result = null
                val action = param.args[2] as Int
                val rev = param.args[1] as Long
                if (action !in 0..3) throw IOException("小微启动动作不受支持")
                synchronized(lock) { if (action != 3 && rev >= 0 && rev > revision) revision = rev }
                schedule()
            }
        }
        hook(a.launchDismiss) { param ->
            val key = bytes(param.args[0], 160) ?: return@hook
            if (synchronized(lock) { ownsLocked(key, false) }) {
                ownedCallback { param.result = null }
            }
        }
        hook(a.launchDestroyed) { param ->
            val key = bytes(param.args[0], 160) ?: return@hook
            if (synchronized(lock) { ownsLocked(key, startInvoked) }) {
                ownedCallback {
                    param.result = null
                    synchronized(lock) { destroyed = true }
                    if (!closed) fail("unexpected destroy", IOException("本次小微后台会话已结束"))
                }
            }
        }
        hook(a.report) { param ->
            if (marker != null && a.read(a.reportStub, param.thisObject) === marker) {
                ownedCallback {
                    param.result = null
                    if (!closed) receiveReport(param.args)
                }
            }
        }
        val dropKey = "hchat.xiaowei.drop.${System.identityHashCode(this)}"
        hooks += HookRegistry.get().hook(a.drop, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                synchronized(lock) {
                    if (destructor != null && param.args[0] === destructor) {
                        callbacks++
                        param.setObjectExtra(dropKey, true)
                    }
                }
            }
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.getObjectExtra(dropKey) != true) return
                try {
                    if (param.hasThrowable()) throw checkNotNull(param.throwable)
                    synchronized(lock) { observerReleased = true; observer = null }
                } catch (error: Throwable) {
                    fail("observer destructor drop", error)
                } finally {
                    synchronized(lock) { callbacks-- }
                    schedule()
                }
            }
        })
        // Constructor callbacks have no reliable receiver on API 102.  Track the
        // exact constructor argument on a per-thread stack so nested/foreign
        // observers cannot steal this request's lifecycle callback.
        constructorHook = HookRegistry.get().hook(a.observerConstructor, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                synchronized(lock) {
                    if (constructing !== Thread.currentThread() || marker == null) return
                    val argument = param.args.firstOrNull()
                    val stack = constructionFrames.get()
                        ?: ArrayList<ConstructionFrame>().also { constructionFrames.set(it) }
                    // Record every exact c3 constructor on our construction
                    // thread; a foreign nested c3 must occupy the top frame.
                    stack += ConstructionFrame(argument === marker, param.thisObject)
                }
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                val stack = constructionFrames.get() ?: return
                if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
                if (stack.isEmpty()) constructionFrames.remove()
            }
        })
        captureHook = HookRegistry.get().hook(a.lifecycle, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val capture = synchronized(lock) {
                    val frame = constructionFrames.get()?.lastOrNull()
                    val receiverMatches = frame != null &&
                        (frame.receiver == null || frame.receiver === param.thisObject)
                    constructing === Thread.currentThread() && frame?.target == true &&
                        receiverMatches && observer == null &&
                        param.thisObject?.javaClass === a.observerClass
                }
                if (!capture) return
                ownedCallback {
                    param.result = null
                    synchronized(lock) { observer = param.thisObject }
                    val handle = a.handler(param.thisObject)
                    check(handle != 0L) { "小微观察器句柄为空" }
                    val ref = a.create(a.destructorConstructor, param.thisObject, handle) as Reference<*>
                    synchronized(lock) { destructor = ref }
                    a.write(a.destructorHandler, ref, handle)
                    a.write(a.destructorIdentity, ref, a.read(a.observerIdentity, param.thisObject))
                    a.write(a.destructorServer, ref, a.read(a.observerServer, param.thisObject))
                    synchronized(lock) { constructionUnknown = false }
                }
            }
        })
    }

    private fun hook(method: Method, action: (XC_MethodHook.MethodHookParam) -> Unit) {
        hooks += HookRegistry.get().hook(method, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                try { action(param) } catch (error: Throwable) { fail("hook $method", error) }
            }
        })
    }

    private inline fun ownedCallback(action: () -> Unit) {
        synchronized(lock) { if (hooksClosed || retiringHooks) return; callbacks++ }
        try { action() } catch (error: Throwable) { fail("owned callback", error) }
        finally { synchronized(lock) { callbacks-- }; schedule() }
    }

    private fun receiveReport(args: Array<Any?>) {
        val type = args[0] as Int
        if (type != 1 && type != 3) return
        val session = bytes(args[1], 512) ?: throw IOException("小微报告 SID 编码或长度异常")
        val q = args[2] as Long
        val ans = if (type == 3) args[3] as Long else 0L
        if (session.isEmpty() || q <= 0 || (type == 3 && ans <= 0)) return
        val report = Signal(session, q, ans,
            bytes(args[6], 256) ?: throw IOException("小微报告 trace 编码或长度异常"))
        synchronized(lock) {
            if (closed || !startInvoked || startRejected) return
            if (verified) {
                if (session == sid) acceptLocked(report)
            } else {
                val old = earlyReports[session]
                if (old == null) {
                    if (earlyReports.size >= 8) throw IOException("小微早到报告容量超限")
                    earlyReports[session] = report
                } else {
                    earlyReports[session] = report.copy(query = old.query,
                        answer = if (ans > 0) ans else old.answer,
                        trace = report.trace.ifEmpty { old.trace },
                        conflict = old.conflict || old.query != q ||
                            (old.answer > 0 && ans > 0 && old.answer != ans) ||
                            (old.trace.isNotEmpty() && report.trace.isNotEmpty() && old.trace != report.trace))
                }
            }
        }
        schedule()
    }

    private fun acceptLocked(report: Signal) {
        if (report.conflict || (query > 0 && query != report.query) ||
            (answer > 0 && report.answer > 0 && answer != report.answer) ||
            (trace.isNotEmpty() && report.trace.isNotEmpty() && trace != report.trace)) {
            throw IOException("小微报告身份发生变化")
        }
        query = report.query
        if (report.answer > 0) answer = report.answer
        if (report.trace.isNotEmpty()) trace = report.trace
    }

    private fun ownsLocked(key: String, claim: Boolean): Boolean {
        if (instance.isNotEmpty()) return instance == key
        if (!claim || !startInvoked || !ownedKey(business, key)) return false
        instance = key
        return true
    }

    private fun verifyIdentity(a: Abi): Boolean {
        val values = synchronized(lock) {
            if (verified) return true
            if (picture || !startReturned || startRejected || round <= 0 || instance.isEmpty()) return false
            round to instance
        }
        val fromRound = a.scalar(a.call(a.roundSid, voice, values.first), 512)
        val fromKey = a.scalar(a.call(a.keySid, launch, values.second), 512)
        if (fromRound.isBlank() || fromKey.isBlank()) return false
        if (fromRound != fromKey) {
            synchronized(lock) { identityRejected = true }
            throw IOException("小微 round 与 instance 会话标识不一致")
        }
        synchronized(lock) {
            sid = fromRound
            verified = true
            earlyReports[fromRound]?.let(::acceptLocked)
            earlyReports.clear()
        }
        return true
    }

    private fun dispatch() {
        if (synchronized(lock) { installing || busy || !startFinished }) return
        val a = api
        try {
            if (a != null) {
                if (!closed && !active()) return
                if (!closed) {
                    if (!picture) verifyIdentity(a)
                    publish()
                    val show = synchronized(lock) {
                        if (!picture && verified && shown && revision >= 0 && revision > acknowledged) {
                            acknowledged = revision
                            instance to revision
                        } else null
                    }
                    if (show != null && active()) a.call(a.presented, launch, show.first, show.second)
                    if (!picture && !verified && startInvoked && !startRejected) {
                        val delay = synchronized(lock) {
                            // OnFinish launch can legitimately arrive well after the short
                            // initial backoff. The backend owns the overall request deadline.
                            if (instance.isEmpty()) 1000L
                            else if (identityRetries < IDENTITY_DELAYS.size) IDENTITY_DELAYS[identityRetries++]
                            else 1000L
                        }
                        schedule(delay)
                    }
                }
            }
        } catch (error: Throwable) {
            fail("identity/presentation", error)
        }
        if (closed) cleanup(a)
    }

    private fun publish() {
        if (!active()) return
        val value = synchronized(lock) {
            if (!verified || query <= 0 || trace.isEmpty()) null
            else XiaoweiReport(query, answer, trace).takeIf { it != published }?.also { published = it }
        }
        if (value != null && active()) listener.report(value)
    }

    private fun cleanup(a: Abi?) {
        if (synchronized(lock) { busy || installing || callbacks != 0 || !startFinished }) return
        try {
            releaseCapture()
            if (a != null) {
                if (!picture && !verified && !identityRejected) {
                    try { verifyIdentity(a) } catch (error: Throwable) {
                        // Identity failure must not prevent request-owned detach/destroy.
                        fail("cleanup identity", error, reschedule = false)
                    }
                }
                val ownObserver = synchronized(lock) {
                    observer.takeIf { it != null && !constructionUnknown && !detachRequested }
                        ?.also { detachRequested = true }
                }
                if (ownObserver != null) {
                    a.call(a.detach, a.read(a.voiceNative, voice), a.handler(voice),
                        a.call(a.holder, null, ownObserver))
                    synchronized(lock) { detachReturned = true }
                }
                val fence = synchronized(lock) {
                    if (detachReturned && !fenceRequested) {
                        fenceRequested = true
                        fenceCaller = Thread.currentThread()
                        true
                    } else false
                }
                if (fence) {
                    val callback = Proxy.newProxyInstance(loader, arrayOf(a.completionClass)) { self, method, args ->
                        when {
                            method.name == "complete" && method.returnType == Void.TYPE &&
                                method.parameterTypes.contentEquals(arrayOf(Boolean::class.javaPrimitiveType)) -> {
                                ownedCallback {
                                    if (Thread.currentThread() === fenceCaller) {
                                        throw IOException("小微 observer fence 未进入 SDK 派发线程")
                                    }
                                    synchronized(lock) { if (fenceRequested) fenceDone = true }
                                }
                                null
                            }
                            method.name == "toString" && method.parameterTypes.isEmpty() -> "HchatXiaoweiFence"
                            method.name == "hashCode" && method.parameterTypes.isEmpty() -> System.identityHashCode(self)
                            method.name == "equals" && method.parameterTypes.size == 1 -> self === args?.get(0)
                            else -> throw UnsupportedOperationException("Unsupported Xiaowei completion: $method")
                        }
                    }
                    synchronized(lock) { fenceCallback = callback }
                    a.call(a.fence, reddot, callback)
                }
                val enqueue = synchronized(lock) {
                    destructor.takeIf { it != null && fenceDone && !destructorQueued }
                        ?.also { destructorQueued = true }
                }
                if (enqueue != null && !enqueue.enqueue()) throw IOException("小微专属析构引用已入队")

                // A unique business/reuse and an owned instance suffice to destroy this launch only.
                // A voice cancellation additionally requires the verified round/SID relationship.
                val cancelRound = synchronized(lock) {
                    if (verified && round > 0 && !cancelRequested) {
                        cancelRequested = true; round
                    } else 0L
                }
                if (cancelRound > 0) a.call(a.cancel, voice, cancelRound, 1)
                val doDestroy = synchronized(lock) {
                    if (startInvoked && instance.isNotEmpty() && !destroyed && !destroyRequested) {
                        destroyRequested = true; true
                    } else false
                }
                if (doDestroy) {
                    if (sid.isEmpty()) {
                        val keySid = a.scalar(a.call(a.keySid, launch, instance), 512)
                        synchronized(lock) { if (sid.isEmpty()) sid = keySid }
                    }
                    a.call(a.destroy, launch, business, reuse, a.create(a.destroyCompletion, business, reuse))
                }
                val session = synchronized(lock) { sid.takeIf { destroyed && !notAlive && it.isNotEmpty() } }
                if (session != null && a.call(a.alive, a.read(a.voiceNative, voice), a.handler(voice),
                        session.toByteArray(Charsets.UTF_8)) == false) {
                    synchronized(lock) { notAlive = true }
                }
            }
            val done = synchronized(lock) {
                nativeCompleteLocked().also { if (it) retiringHooks = true }
            }
            if (done) {
                // Do not unhook while an owned callback is still on the stack.
                val handles = synchronized(lock) { hooks.toList().asReversed() }
                for (handle in handles) {
                    HookRegistry.get().unhook(handle)
                    synchronized(lock) { hooks.remove(handle) }
                }
                synchronized(lock) {
                    if (captureHook == null && constructorHook == null && hooks.isEmpty() && callbacks == 0) {
                        hooksClosed = true
                        earlyReports.clear()
                        marker = null
                        fenceCallback = null
                        main.removeCallbacks(tick)
                        tickQueued = false
                    }
                }
                val notify = synchronized(lock) {
                    if (hooksClosed && !cleanupNotified) {
                        cleanupNotified = true; true
                    } else false
                }
                if (notify) listener.cleaned()
            } else if (synchronized(lock) { ++cleanupPolls <= 60 }) schedule(250)
        } catch (error: Throwable) {
            fail("cleanup", error, reschedule = false)
            if (synchronized(lock) { ++cleanupPolls <= 60 }) schedule(250)
        }
    }

    private fun nativeCompleteLocked(): Boolean {
        if (!closed || !startFinished || busy || installing || callbacks != 0 || constructionUnknown ||
            constructing != null || captureHook != null || constructorHook != null) return false
        if (destructor != null && (!detachReturned || !fenceDone || !observerReleased)) return false
        if (observer != null && !observerReleased) return false
        if (!startInvoked || (startRejected && instance.isEmpty())) return true
        // An uncertain JNI start is never certified by a timeout or an empty instance string.
        return instance.isNotEmpty() && destroyed && (sid.isEmpty() || notAlive)
    }

    private fun releaseCapture() {
        val handles = synchronized(lock) {
            if ((!startFinished && constructing != null) || callbacks != 0) emptyList()
            else listOfNotNull(captureHook, constructorHook)
        }
        for (handle in handles) {
            HookRegistry.get().unhook(handle)
            synchronized(lock) {
                if (captureHook === handle) captureHook = null
                if (constructorHook === handle) constructorHook = null
            }
        }
    }

    private fun fail(stage: String, error: Throwable, reschedule: Boolean = true) {
        val cause = if (error is InvocationTargetException) error.targetException ?: error else error
        val (notify, log) = synchronized(lock) {
            closed = true
            shown = false
            val notify = !errorReported
            errorReported = true
            notify to (loggedStages.size < 16 && loggedStages.add(stage))
        }
        if (log) HLog.e("[Hchat:QuoteAi/XiaoweiSession] wechat=8.0.80/3220 stage=$stage", cause)
        val category = when {
            stage == "cleanup" || stage.startsWith("cleanup ") || stage.startsWith("observer destructor") -> XiaoweiFailureStage.CLEANUP
            stage == "identity/presentation" -> XiaoweiFailureStage.IDENTITY
            stage == "owned callback" -> XiaoweiFailureStage.REPORT
            else -> failureStage
        }
        val detail = if (category == XiaoweiFailureStage.SESSION && cause !is XiaoweiSessionFailure) {
            XiaoweiSessionFailure(sessionStep, cause)
        } else cause
        val failure = if (cause is XiaoweiFailure) cause else XiaoweiFailure(category, detail)
        if (notify) {
            main.post {
                try { listener.error(failure) } catch (callback: Throwable) {
                    HLog.e("[Hchat:QuoteAi/XiaoweiSession] error listener", callback)
                }
            }
        }
        if (reschedule) schedule()
    }

    private class Abi(private val loader: ClassLoader) {
        private fun load(name: String) = KavaReflector.loadClass(name, loader)
            ?: throw ClassNotFoundException("Xiaowei 8.0.80/3220 $name")
        private fun type(name: String) = load("com.tencent.wechat.aff.chatbot.$name")
        private val long = java.lang.Long.TYPE
        private val int = Integer.TYPE
        private val bool = java.lang.Boolean.TYPE
        private val void = Void.TYPE
        private val bytes = ByteArray::class.java
        private val string = String::class.java
        private val voiceClass = type("j3")
        private val launchClass = type("l2")
        private val reddotClass = type("t0")
        val observerClass = type("c3")
        private val stubClass = type("d3")
        private val destructorClass = type("b3")
        val completionClass = type("r0")
        private val voiceNativeClass = type("ZIDL_NvbKk8gPK")
        private val launchNativeClass = type("ZIDL_YYLZF5l5tK")
        private val base = load("com.tencent.wechat.zidl2.ZidlBaseCaller")
        private val holderClass = load("com.tencent.wechat.zidl2.ZidlObjHolder2")
        private val reportClass = type("ZIDL_E4jAvA0rDGB")
        private val nativeHandler = field(base, "nativeHandler", long)
        val observerIdentity = field(base, "zidlIdentity", string)
        val observerServer = field(base, "zidlSvrIdentity", string)
        val voiceSingleton = field(voiceClass, "b", voiceClass, true)
        val launchSingleton = field(launchClass, "b", launchClass, true)
        val reddotSingleton = field(reddotClass, "b", reddotClass, true)
        val voiceNative = field(voiceClass, "a", voiceNativeClass)
        val launchNative = field(launchClass, "a", launchNativeClass)
        val observerConstructor = constructor(observerClass, stubClass)
        val destructorConstructor = constructor(destructorClass, Any::class.java, long)
        val destructorHandler = field(destructorClass, "c", long)
        val destructorIdentity = field(destructorClass, "a", string)
        val destructorServer = field(destructorClass, "b", string)
        val reportStub = field(reportClass, "a", stubClass)
        private val ownerClass = load("ia3.a6")
        private val markerClass = load("ia3.y5")
        val markerOwner = field(ownerClass, "a", ownerClass, true)
        val markerConstructor = constructor(markerClass, ownerClass)
        val holder = method(load("com.tencent.wechat.zidl2.ZidlUtil"), "javaObjToJni2", holderClass, true, base)
        val attach = method(voiceClass, "b", void, false, observerClass)
        val detach = method(voiceNativeClass, "ZIDL_D", void, false, long, holderClass)
        val start = method(voiceClass, "h", bytes, false, bytes)
        val cancel = method(voiceClass, "d", void, false, long, int)
        val roundSid = method(voiceClass, "g", string, false, long)
        val keySid = method(launchClass, "j", string, false, string)
        val alive = method(voiceNativeClass, "ZIDL_K", bool, false, long, bytes)
        val destroy = method(launchClass, "c", void, false, string, string, type("i2"))
        private val destroyCallbackClass = load("h00.g")
        val destroyCompletion = constructor(destroyCallbackClass, string, string)
        val presented = method(launchClass, "h", void, false, string, long)
        val fence = method(reddotClass, "e", void, false, completionClass)
        private val launchCallbacks = type("ZIDL__nzUsqdwB")
        val launchAction = method(launchCallbacks, "ZIDL_A", void, false, bytes, long, int, bytes)
        val launchDismiss = method(launchCallbacks, "ZIDL_B", void, false, bytes, long)
        val launchDestroyed = method(launchCallbacks, "ZIDL_C", void, false, bytes)
        val report = method(reportClass, "ZIDL_A", void, false, int, bytes, long, long, int, long, bytes)
        val lifecycle = method(observerClass, "readyForLifeCycle", void, false)
        val drop = method(load("com.tencent.wechat.zidl2.DestructorThread\$DestructorList"), "drop", void, true,
            load("com.tencent.wechat.zidl2.DestructorThread\$Destructor"))
        private val creatorClass = load("h00.v")
        private val launchRegistration = field(type("n8"), "a", load("com.tencent.wechat.zidl2.ZidlStubCreator"), true)
        private val launchCreator = field(creatorClass, "a", creatorClass, true)
        private var service: Any? = null
        val pictureStart = method(launchClass, "k", bytes, false, bytes)
        val claim = method(launchNativeClass, "ZIDL_IB", bytes, false, long, bytes)
        val bindPicture = method(launchNativeClass, "ZIDL_LB", void, false, long, bytes, bytes)
        val submitPicture = method(launchNativeClass, "ZIDL_KB", bytes, false, long, bytes, long, bytes)

        init {
            check(stubClass.isInterface && KavaReflector.declaredMethods(stubClass).isEmpty()) { "Xiaowei d3 ABI" }
            check(stubClass.isAssignableFrom(markerClass) && completionClass.isInterface &&
                Reference::class.java.isAssignableFrom(destructorClass) && base.isAssignableFrom(observerClass) &&
                type("i2").isAssignableFrom(destroyCallbackClass)) { "Xiaowei callback ABI" }
            method(completionClass, "complete", void, false, bool)
            for (hook in arrayOf(launchAction, launchDismiss, launchDestroyed, report, lifecycle, drop)) {
                check(!KavaReflector.isAbstract(hook)) { "Xiaowei executable hook ABI: $hook" }
            }
        }

        private fun field(owner: Class<*>, name: String, type: Class<*>, static: Boolean = false): Field =
            KavaReflector.findDeclaredField(owner, name)?.takeIf {
                it.type == type && KavaReflector.isStatic(it) == static
            } ?: throw NoSuchFieldException("Xiaowei 8.0.80/3220 ${owner.name}.$name:${type.name} static=$static")

        private fun method(owner: Class<*>, name: String, result: Class<*>, static: Boolean,
            vararg args: Class<*>): Method = KavaReflector.findDeclaredMethod(owner, name, *args)?.takeIf {
                it.returnType == result && KavaReflector.isStatic(it) == static && it.parameterTypes.contentEquals(args)
            } ?: throw NoSuchMethodException("Xiaowei 8.0.80/3220 ${owner.name}.$name(${args.joinToString { it.name }}):${result.name} static=$static")

        private fun constructor(owner: Class<*>, vararg args: Class<*>): Constructor<*> =
            KavaReflector.findConstructor(owner, *args)
                ?: throw NoSuchMethodException("Xiaowei 8.0.80/3220 ${owner.name}(${args.joinToString { it.name }})")

        fun call(method: Method, receiver: Any?, vararg args: Any?): Any? =
            KavaReflector.invokeOrThrow(method, receiver, *args)

        fun read(field: Field, receiver: Any?): Any? = KavaReflector.readFieldOrThrow(field, receiver)

        fun write(field: Field, receiver: Any?, value: Any?) {
            if (!KavaReflector.writeField(field, receiver, value)) throw IOException("Xiaowei ABI write failed: $field")
        }

        fun create(constructor: Constructor<*>, vararg args: Any?): Any =
            KavaReflector.newInstanceOrThrow(constructor, *args)
                ?: throw IOException("Xiaowei ABI construction failed: $constructor")

        fun handler(obj: Any?): Long = (read(nativeHandler, obj) as Long)
        fun scalar(obj: Any?, max: Int): String = (obj as? String)?.takeIf { it.length <= max } ?: ""
        fun byteResult(obj: Any?): ByteArray = obj as? ByteArray ?: throw IOException("小微宿主返回值并非字节数组")

        fun requireLaunchRegistration() {
            val registered = read(launchRegistration, null)
            check(registered != null && registered === read(launchCreator, null)) { "小微原生启动接收器尚未注册" }
        }

        fun initializeService() {
            val value = call(method(load("fi5.n0"), "c", load("fi5.m"), true, Class::class.java), null, load("uy.l8"))
            if (!load("uy.e3").isInstance(value)) throw IOException("小微宿主服务尚未就绪")
            service = value
        }

        fun pictureConfig(bytes: ByteArray): ByteArray {
            val serviceClass = load("uy.e3")
            val currentService = service
            if (!serviceClass.isInstance(currentService) || call(method(serviceClass, "Kj", bool, false), currentService) == true) {
                throw IOException("微信图片助手正忙，请稍后重新引用")
            }
            val managerClass = load("h00.p")
            val companionClass = load("h00.e")
            val companion = read(field(managerClass, "D", companionClass, true), null)
            val manager = call(method(companionClass, "a", managerClass, false), companion)
            val context = call(method(managerClass, "c", type("d2"), false), manager)
                ?: throw IOException("小微图片启动上下文尚未就绪")
            val configClass = type("b2")
            val config = call(method(configClass, "d", configClass, false, this.bytes),
                create(constructor(configClass)), bytes) ?: throw IOException("小微图片配置解析失败")
            val presence = read(field(configClass, "v", BooleanArray::class.java), config) as BooleanArray
            check(presence.size > 13) { "Xiaowei b2 presence ABI" }
            write(field(configClass, "s", type("d2")), config, context)
            presence[13] = true
            // b2 inherits the serializer from com.tencent.mm.protobuf.f.
            val serialize = KavaReflector.findMethodRecursive(configClass, "toByteArray")?.takeIf {
                it.returnType == this.bytes && !KavaReflector.isStatic(it) && it.parameterTypes.isEmpty()
            } ?: throw NoSuchMethodException("Xiaowei 8.0.80/3220 b2.toByteArray():byte[]")
            return byteResult(call(serialize, config))
        }
    }

    companion object {
        private val IDENTITY_DELAYS = longArrayOf(50, 100, 200, 400, 800, 1600, 3200, 6400)
        private fun bytes(obj: Any?, max: Int): String? {
            val data = (obj as? ByteArray)?.takeIf { it.size <= max } ?: return null
            return runCatching {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data)).toString()
            }.getOrNull()
        }

        private fun ownedKey(business: String, key: String): Boolean {
            if (business.isEmpty() || !key.startsWith("${business}_")) return false
            val tail = key.substring(business.length + 1)
            return tail.isNotEmpty() && tail.length <= 20 && tail.all { it in '0'..'9' } &&
                (tail.length < 20 || tail <= "18446744073709551615")
        }
    }
}
