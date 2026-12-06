package t.mma.hooks.items.floatingchat

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.View
import android.widget.ImageView
import t.mma.hooks.api.model.WeChatContact
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.util.WeakHashMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Only visible/recycled rows request avatars; at most two decoders and 24 queued reads. */
internal class FriendDirectAvatarLoader : AutoCloseable {
    private val generation = AtomicLong()
    private val bindings = WeakHashMap<ImageView, Any>()
    private val cache = object : android.util.LruCache<String, Bitmap>(2 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private var executor: ThreadPoolExecutor? = null

    fun bind(contact: WeChatContact, image: ImageView, fallback: View?) {
        val binding = Any()
        bindings[image] = binding
        image.setImageDrawable(null)
        fallback?.visibility = View.VISIBLE
        val sources = listOf(contact.avatarUrl, contact.avatarBackupUrl).filter { it.isNotBlank() }.distinct()
        if (sources.isEmpty()) return
        val key = sources.joinToString("|")
        cache.get(key)?.let { bitmap -> image.setImageBitmap(bitmap); fallback?.visibility = View.GONE; return }
        val ticket = generation.get()
        val target = WeakReference(image)
        val placeholder = WeakReference(fallback)
        val worker = executor ?: ThreadPoolExecutor(2, 2, 15, TimeUnit.SECONDS,
            ArrayBlockingQueue<Runnable>(24), { job ->
                Thread(job, "Hchat-FriendAvatar").apply { priority = Thread.MIN_PRIORITY }
            }).apply { allowCoreThreadTimeOut(true) }.also { executor = it }
        FriendDirectDialogs.guard("头像入队") {
            worker.execute {
                val bitmap = FriendDirectDialogs.guard("头像读取") {
                    sources.firstNotNullOfOrNull { source -> runCatching { decode(source) }.getOrNull() }
                } ?: return@execute
                target.get()?.post {
                    FriendDirectDialogs.guard("头像回填") {
                        val view = target.get() ?: return@guard
                        if (ticket != generation.get() || bindings[view] !== binding) return@guard
                        cache.put(key, bitmap)
                        view.setImageBitmap(bitmap)
                        placeholder.get()?.visibility = View.GONE
                    }
                }
            }
        }
    }

    private fun decode(source: String): Bitmap? {
        if (Thread.currentThread().isInterrupted) return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        if (source.startsWith("https://") || source.startsWith("http://")) {
            val connection = URL(source).openConnection() as HttpURLConnection
            connection.connectTimeout = 3000
            connection.readTimeout = 3000
            val bytes = try {
                connection.inputStream.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        if (Thread.currentThread().isInterrupted) return null
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (output.size() + read > 4 * 1024 * 1024) return null
                        output.write(buffer, 0, read)
                    }
                    output.toByteArray()
                }
            } finally { connection.disconnect() }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            if (!prepare(options)) return null
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        }
        val file = File(source)
        if (!file.isFile || file.length() > 4 * 1024 * 1024) return null
        BitmapFactory.decodeFile(source, options)
        if (!prepare(options)) return null
        return BitmapFactory.decodeFile(source, options)
    }

    private fun prepare(options: BitmapFactory.Options): Boolean {
        if (options.outWidth <= 0 || options.outHeight <= 0) return false
        var sample = 1
        while (options.outWidth / sample > 192 || options.outHeight / sample > 192) sample *= 2
        options.inSampleSize = sample
        options.inJustDecodeBounds = false
        return true
    }

    override fun close() {
        generation.incrementAndGet()
        bindings.clear()
        executor?.shutdownNow()
        executor = null
        cache.evictAll()
    }
}
