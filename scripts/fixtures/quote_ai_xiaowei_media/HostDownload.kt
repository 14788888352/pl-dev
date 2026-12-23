package com.tencent.wechat.aff.chatbot

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch

// k0 has no functional method in the fixed DEX; the actual bridge casts to uy.b.
interface k0

class DownloadPlan(val autoReply: Boolean = true, val blockEntry: Boolean = false) {
    val entered = CountDownLatch(1)
    val gate = CountDownLatch(if (blockEntry) 1 else 0)
    val returned = CountDownLatch(1)
    @Volatile var callback: k0? = null
    @Volatile var success = true
    @Volatile var path: String? = "/fixture/result.png"
    @Volatile var args = emptyList<Any?>()
    @Volatile var threadName = ""
    fun respond() {
        val value = callback as uy.b
        value.a.set(success)
        value.b[0] = path
        value.c.countDown()
    }
}

class l0 {
    companion object {
        @JvmField val b = l0()
        @JvmField val plans = ConcurrentLinkedQueue<DownloadPlan>()
    }
    fun a(url: String, fileId: String, key: String, fileType: String, offset: Long, callback: k0) {
        val plan = checkNotNull(plans.poll()) { "unexpected download" }
        check(callback.javaClass == uy.b::class.java) { "a Proxy cannot satisfy the fixed native bridge" }
        plan.callback = callback
        plan.args = listOf(url, fileId, key, fileType, offset)
        plan.threadName = Thread.currentThread().name
        plan.entered.countDown()
        try {
            while (true) {
                try { plan.gate.await(); break } catch (_: InterruptedException) { /* simulate stuck host */ }
            }
            if (plan.autoReply) plan.respond()
        } finally { plan.returned.countDown() }
    }
}
