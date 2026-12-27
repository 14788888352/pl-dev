package t.mma.ui.miuix

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Small UI portraits only; source ordering and host avatar lookup stay with the caller. */
internal object AvatarImageLoader {
    private const val MAX_DIMENSION = 512
    // Fixed stripes retain neither source keys nor jobs. Waiting rows cancel with their UI scope.
    private val sourceLocks = Array(32) { Mutex() }
    private val decodePermits = Semaphore(2)

    suspend fun load(sources: List<String>): ImageBitmap? = withContext(Dispatchers.IO) {
        if (sources.isEmpty()) return@withContext null
        val cacheKey = sources.joinToString("|")
        val lock = sourceLocks[(cacheKey.hashCode() and Int.MAX_VALUE) % sourceLocks.size]
        lock.withLock {
            val cached = AvatarMemoryCache.cached(cacheKey)
            if (cached.first) return@withLock cached.second
            decodePermits.withPermit {
                currentCoroutineContext().ensureActive()
                var image: ImageBitmap? = null
                for (source in sources) {
                    currentCoroutineContext().ensureActive()
                    image = runInterruptible { loadSource(source)?.asImageBitmap() }
                    if (image != null) break
                }
                // No late cache write or UI result when a recycled row cancelled its load.
                currentCoroutineContext().ensureActive()
                image?.also { AvatarMemoryCache.put(cacheKey, it) }
            }
        }
    }

    /** Blocking compatibility entry; shared UI callers use load() on the IO dispatcher. */
    fun loadSource(value: String): Bitmap? {
        return try {
            checkInterrupted()
            if (value.startsWith("http://") || value.startsWith("https://")) loadRemote(value)
            else File(value).takeIf { it.isFile }?.let(::decodeFile)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (interrupted: InterruptedException) {
            throw interrupted
        } catch (_: Throwable) {
            // A failed primary still falls through to the existing backup/local sources.
            null
        }
    }

    private fun decodeFile(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val options = sampledOptions(bounds) ?: return null
        return BitmapFactory.decodeFile(file.absolutePath, options).also { checkInterrupted() }
    }

    private fun sampledOptions(bounds: BitmapFactory.Options): BitmapFactory.Options? {
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        while ((longest - 1) / sample + 1 > MAX_DIMENSION) sample *= 2
        checkInterrupted()
        return BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
    }

    private fun loadRemote(value: String): Bitmap? {
        val connection = URL(value).openConnection().apply {
            connectTimeout = 3000
            readTimeout = 3000
        }
        try {
            // One GET, no new encoded-size rejection or temporary-directory dependency.
            // Encoded bodies are transient (at most two shared loads), not retained in the cache.
            val data = connection.getInputStream().use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    checkInterrupted()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            checkInterrupted()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            val options = sampledOptions(bounds) ?: return null
            return BitmapFactory.decodeByteArray(data, 0, data.size, options).also { checkInterrupted() }
        } finally {
            (connection as? HttpURLConnection)?.disconnect()
        }
    }

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw InterruptedException("头像读取已结束")
    }
}
