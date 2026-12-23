package com.tencent.mm.vfs

import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class Source(val bytes: ByteArray, val blockRead: Boolean = false) {
    val entered = CountDownLatch(1)
    val release = CountDownLatch(if (blockRead) 1 else 0)
    val closed = CountDownLatch(1)
    var width = 12
    var height = 9
    var converted: ByteArray? = null
    var conversionStatus = 0
}

class z6 {
    companion object {
        @JvmField val sources = ConcurrentHashMap<String, Source>()
        @JvmField val opens = AtomicInteger()
        @JvmStatic fun E(path: String): InputStream {
            opens.incrementAndGet()
            val source = sources[path] ?: throw FileNotFoundException("fixture")
            return object : ByteArrayInputStream(source.bytes) {
                override fun read(buffer: ByteArray, offset: Int, count: Int): Int {
                    source.entered.countDown()
                    while (true) {
                        try { source.release.await(); break } catch (_: InterruptedException) { /* test late I/O */ }
                    }
                    return super.read(buffer, offset, count)
                }
                override fun close() { super.close(); source.closed.countDown() }
            }
        }
        @JvmStatic fun k(path: String): Long = checkNotNull(sources[path]).bytes.size.toLong()
    }
}
