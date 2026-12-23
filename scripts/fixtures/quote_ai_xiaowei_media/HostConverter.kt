package r72

import com.tencent.mm.vfs.z6
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class z : fi5.m {
    companion object { @JvmField val calls = AtomicInteger() }
    fun Rj(source: String, destination: String, mode: Int): Int {
        check(mode == 1)
        calls.incrementAndGet()
        val value = checkNotNull(z6.sources[source])
        value.converted?.let { File(destination).writeBytes(it) }
        return value.conversionStatus
    }
}
