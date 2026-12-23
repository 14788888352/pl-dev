package com.tencent.wechat.aff.chatbot

import com.tencent.wechat.zidl2.DestructorThread
import com.tencent.wechat.zidl2.ZidlBaseCaller
import com.tencent.wechat.zidl2.ZidlObjHolder2
import com.tencent.wechat.zidl2.ZidlStubCreator
import de.robv.android.xposed.Hooks
import t.mma.hooks.items.quoteai.xiaowei.Host

interface d3
interface i2
interface r0 { fun complete(value: Boolean) }
class d2
class n8 { companion object { @JvmField var a: ZidlStubCreator? = h00.v.a } }
class b2 : com.tencent.mm.protobuf.f() {
    @JvmField var v = BooleanArray(20)
    @JvmField var s: d2? = null
    private var bytes = ByteArray(0)
    fun d(bytes: ByteArray): b2 { this.bytes = bytes; return this }
    override fun encode(): ByteArray {
        check(v[13] && s != null) { "launch context presence" }
        Host.configured = true; return bytes
    }
}
class b3(obj: Any, handler: Long) : DestructorThread.Destructor(obj) {
    @JvmField var a = ""
    @JvmField var b = ""
    @JvmField var c = 0L
    init { Host.references.add(this) }
}
class c3(stub: d3) : ZidlBaseCaller() {
    init {
        val constructor = c3::class.java.getDeclaredConstructor(d3::class.java)
        // API 102 constructor interception has no receiver before the
        // constructor returns; the production hook must still associate the
        // following readyForLifeCycle callback with this exact argument.
        Hooks.run(constructor, null, arrayOf(stub)) {
        Host.native("construct-observer")
        if (Host.constructorBeforeLifecycle) throw IllegalStateException("constructor before lifecycle")
        nativeHandler = 77L
        if (Host.constructForeign) {
            Host.constructForeign = false
            Host.foreignObserver = c3(ia3.y5(ia3.a6.a))
        }
        if (Host.concurrentForeign) {
            Host.concurrentForeign = false
            Host.allowOffMain = true
            val thread = Thread { Host.foreignObserver = c3(ia3.y5(ia3.a6.a)) }
            thread.start(); thread.join()
            Host.allowOffMain = false
        }
        Host.reportStub = ZIDL_E4jAvA0rDGB(stub)
        readyForLifeCycle()
        if (Host.constructorAfterLifecycle) throw IllegalStateException("constructor after lifecycle")
        null
        }
    }
    fun readyForLifeCycle() {
        val method = c3::class.java.getDeclaredMethod("readyForLifeCycle")
        Hooks.run(method, this, emptyArray()) {
            Host.originalLifecycle++
            val ref = b3(this, nativeHandler); ref.c = nativeHandler
            ref.a = zidlIdentity; ref.b = zidlSvrIdentity; null
        }
    }
}
class ZIDL_E4jAvA0rDGB(@JvmField val a: d3) {
    fun ZIDL_A(type: Int, sid: ByteArray, query: Long, answer: Long, other: Int, number: Long, trace: ByteArray) {
        val method = javaClass.getDeclaredMethod("ZIDL_A", Integer.TYPE, ByteArray::class.java,
            java.lang.Long.TYPE, java.lang.Long.TYPE, Integer.TYPE, java.lang.Long.TYPE, ByteArray::class.java)
        Hooks.run(method, this, arrayOf(type, sid, query, answer, other, number, trace)) {
            check(a is ia3.y5) { "host hard-cast" }; Host.originalReports++; null
        }
    }
}
class ZIDL__nzUsqdwB {
    fun ZIDL_A(key: ByteArray, rev: Long, action: Int, bytes: ByteArray) {
        val method = javaClass.getDeclaredMethod("ZIDL_A", ByteArray::class.java, java.lang.Long.TYPE,
            Integer.TYPE, ByteArray::class.java)
        Hooks.run(method, this, arrayOf(key, rev, action, bytes)) { Host.originalLaunch++; null }
    }
    fun ZIDL_B(key: ByteArray, rev: Long) {
        val method = javaClass.getDeclaredMethod("ZIDL_B", ByteArray::class.java, java.lang.Long.TYPE)
        Hooks.run(method, this, arrayOf(key, rev)) { Host.originalDismiss++; null }
    }
    fun ZIDL_C(key: ByteArray) {
        val method = javaClass.getDeclaredMethod("ZIDL_C", ByteArray::class.java)
        Hooks.run(method, this, arrayOf(key)) { Host.originalDestroy++; null }
    }
}
class ZIDL_NvbKk8gPK {
    fun ZIDL_D(handler: Long, holder: ZidlObjHolder2) {
        Host.native("detach")
        check(holder.value === Host.attached || Host.attached == null) { "detach only owned observer" }
        Host.detached = holder.value
    }
    fun ZIDL_K(handler: Long, sid: ByteArray): Boolean { Host.native("alive"); return Host.alive }
}
class j3 : ZidlBaseCaller() {
    @JvmField val a = ZIDL_NvbKk8gPK()
    fun b(observer: c3) { Host.native("attach"); Host.attached = observer }
    fun h(bytes: ByteArray): ByteArray {
        Host.native("start-text")
        Host.request = bytes.toString(Charsets.UTF_8)
        Host.key = Host.request.substringBefore('|') + "_1"
        if (Host.emitLaunch) Host.launch.ZIDL_A(Host.key.toByteArray(), 1, 0, ByteArray(0))
        if (Host.emitEarly) Host.emit(1, "sid", 7, 0, "trace")
        Host.startHook?.invoke()
        return "${Host.round},${Host.startError}".toByteArray()
    }
    fun bad(bytes: ByteArray) = "wrong return descriptor"
    fun d(round: Long, reason: Int) { Host.native("cancel"); Host.cancelled = round }
    fun g(round: Long): String { Host.native("round-sid"); return if (Host.sidReady) Host.roundSid else "" }
    companion object { @JvmField val b = j3() }
}
class l2 : ZidlBaseCaller() {
    @JvmField val a = ZIDL_YYLZF5l5tK()
    fun j(key: String): String { Host.native("key-sid"); return if (Host.sidReady) Host.keySid else "" }
    fun h(key: String, revision: Long) { Host.native("present"); Host.presentations.add(key to revision) }
    fun c(business: String, reuse: String, callback: i2) {
        Host.native("destroy"); check(callback is h00.g)
        check(callback.business == business && callback.reuse == reuse)
        check(Host.key.startsWith("${business}_")) { "destroy owned business only" }
        Host.destroyedReuse = reuse; Host.alive = false
        Host.launch.ZIDL_C(Host.key.toByteArray())
    }
    fun k(config: ByteArray): ByteArray {
        Host.native("start-picture"); check(Host.configured)
        Host.request = config.toString(Charsets.UTF_8); Host.key = Host.request.substringBefore('|') + "_1"
        Host.launch.ZIDL_A(Host.key.toByteArray(), Host.pictureRevision, 0, ByteArray(0))
        if (Host.pictureReport) Host.emit(3, "sid", 7, 55, "trace")
        return "${Host.key}|${Host.pictureRevision}|${Host.pictureError}|false".toByteArray()
    }
    companion object { @JvmField val b = l2() }
}
class ZIDL_YYLZF5l5tK {
    fun ZIDL_IB(handler: Long, key: ByteArray): ByteArray {
        Host.native("claim")
        return "${Host.claimSid}|${Host.claimRevision}|0|${Host.claimPending}".toByteArray()
    }
    fun ZIDL_LB(handler: Long, key: ByteArray, sid: ByteArray) {
        Host.native("bind-picture")
        if (Host.changeRevision) Host.launch.ZIDL_A(Host.key.toByteArray(), Host.pictureRevision + 1, 0, ByteArray(0))
    }
    fun ZIDL_KB(handler: Long, key: ByteArray, revision: Long, bytes: ByteArray): ByteArray {
        Host.native("submit-picture")
        return "|${Host.submitRevision}|${Host.submitError}|false".toByteArray()
    }
}
class t0 : ZidlBaseCaller() {
    fun e(callback: r0) {
        Host.native("fence"); Host.fence = callback
        if (Host.synchronousFence) callback.complete(true)
    }
    companion object { @JvmField val b = t0() }
}
