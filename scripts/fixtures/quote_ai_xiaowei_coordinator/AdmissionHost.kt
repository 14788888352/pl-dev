package com.tencent.wechat.aff.chatbot

object Initialization {
    val initialized = java.util.concurrent.CopyOnWriteArrayList<String>()
    val invoked = java.util.concurrent.CopyOnWriteArrayList<String>()
}
class j3 {
    init { Initialization.invoked += "j3.ctor" }
    fun h(value: ByteArray): ByteArray { Initialization.invoked += "j3.h"; return value }
    fun g(value: Long): String { Initialization.invoked += "j3.g"; return "sid" }
    companion object { init { Initialization.initialized += "j3" } }
}
class l2 {
    init { Initialization.invoked += "l2.ctor" }
    fun j(value: String): String { Initialization.invoked += "l2.j"; return value }
    fun k(value: ByteArray): ByteArray { Initialization.invoked += "l2.k"; return value }
    companion object { init { Initialization.initialized += "l2" } }
}
class ZIDL_E4jAvA0rDGB {
    fun ZIDL_A(type: Int, sid: ByteArray, query: Long, answer: Long, x: Int, y: Long, trace: ByteArray) {}
    companion object { init { Initialization.initialized += "report" } }
}
class ZIDL__nzUsqdwB {
    fun ZIDL_A(key: ByteArray, revision: Long, kind: Int, payload: ByteArray) {}
    // Old wrong shape deliberately present, with the wrong return type.
    fun ZIDL_A(key: ByteArray, revision: Long, payload: ByteArray): Boolean = true
    companion object { init { Initialization.initialized += "launch" } }
}
