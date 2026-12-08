package t.mma.hooks.items.quoteai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import t.mma.utils.HLog
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Two independent slots, at most one original and one selected result in memory. */
internal class QuoteAiPanelBitmaps(private val deliver: (Boolean, Bitmap?) -> Unit) {
    private class Slot {
        var key: String? = null
        var ticket = 0L
        var future: Future<*>? = null
    }

    private val original = Slot()
    private val result = Slot()
    private val main = Handler(Looper.getMainLooper())
    private val pending = LinkedHashSet<Bitmap>()
    private val worker = ThreadPoolExecutor(1, 1, 12, TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(2), { runnable -> Thread(runnable, "Hchat-QuoteAi-Preview").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy()).apply { allowCoreThreadTimeOut(true) }
    @Volatile private var closed = false

    /** Called on the UI thread. A new revision always invalidates an earlier decode. */
    fun load(revision: Long, originalFile: File?, resultFile: File?) {
        loadSlot(original, revision, originalFile, true)
        loadSlot(result, revision, resultFile, false)
    }

    private fun loadSlot(slot: Slot, revision: Long, file: File?, isOriginal: Boolean) {
        if (closed) return
        val key = file?.let { "$revision:${it.absolutePath}:${it.length()}:${it.lastModified()}" }
        if (slot.key == key) return
        slot.key = key
        slot.ticket++
        val ticket = slot.ticket
        slot.future?.cancel(true)
        slot.future = null
        worker.purge()
        deliver(isOriginal, null)
        if (file == null) return
        try {
            slot.future = worker.submit {
                val bitmap = decode(file)
                if (closed || Thread.currentThread().isInterrupted) { recycle(bitmap); return@submit }
                if (bitmap != null) {
                    synchronized(pending) {
                        if (closed) { recycle(bitmap); return@submit }
                        pending += bitmap
                    }
                }
                val posted = main.post {
                    if (bitmap != null) synchronized(pending) { pending.remove(bitmap) }
                    if (closed || slot.ticket != ticket || slot.key != key) recycle(bitmap)
                    else deliver(isOriginal, bitmap)
                }
                if (!posted && bitmap != null) synchronized(pending) { pending.remove(bitmap); recycle(bitmap) }
            }
        } catch (error: RejectedExecutionException) {
            HLog.e("[Hchat:QuoteAi] 预览解码队列已关闭", error)
        }
    }

    private fun decode(file: File): Bitmap? {
        if (!file.isFile || Thread.currentThread().isInterrupted) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || Thread.currentThread().isInterrupted) return null
            var sample = QuoteAiCompareGeometry.sampleSize(bounds.outWidth, bounds.outHeight)
            var bitmap: Bitmap? = null
            // A reduced retry handles unusually tight host heaps without ever decoding full size.
            for (attempt in 0..1) {
                try {
                    bitmap = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    })
                    break
                } catch (error: OutOfMemoryError) {
                    if (attempt == 1) HLog.e("[Hchat:QuoteAi] 图片预览内存不足", error)
                    sample = (sample.toLong() * 2).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                }
            }
            bitmap
        } catch (error: Exception) {
            HLog.e("[Hchat:QuoteAi] 图片预览解码失败", error)
            null
        }
    }

    fun close() {
        if (closed) return
        closed = true
        original.ticket++
        result.ticket++
        original.future?.cancel(true)
        result.future?.cancel(true)
        original.future = null
        result.future = null
        worker.shutdownNow()
        main.removeCallbacksAndMessages(null)
        synchronized(pending) { pending.forEach(::recycle); pending.clear() }
    }

    private fun recycle(bitmap: Bitmap?) { if (bitmap != null && !bitmap.isRecycled) bitmap.recycle() }
}
