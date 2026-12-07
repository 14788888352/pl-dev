package t.mma.hooks.items.floatingchat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import t.mma.hooks.api.core.WeChatApis
import java.io.File
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Future
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/** Dialog-local still preview. It owns every bitmap, but never owns/deletes send input files. */
internal class FriendDirectMediaPreview(context: Context) : LinearLayout(context), AutoCloseable {
    private sealed class Source {
        data class Image(val path: String) : Source()
        data class Video(val path: String) : Source()
        data class Emoji(val md5: String) : Source()
    }
    private val instance = instances.incrementAndGet()
    private val generation = AtomicLong()
    private val closed = AtomicBoolean()
    private val ui = Handler(Looper.getMainLooper())
    private var task: Future<*>? = null
    private var owned: Bitmap? = null
    private val maxPreviewHeight = minOf(dp(240), (resources.displayMetrics.heightPixels * .28f).toInt()).coerceAtLeast(1)
    private val decodeWidth = minOf(1024, resources.displayMetrics.widthPixels.coerceAtLeast(1))
    private val decodeHeight = minOf(1024, maxPreviewHeight.coerceAtLeast(1))
    private val image = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        adjustViewBounds = true
        maxHeight = maxPreviewHeight
        visibility = View.GONE
        contentDescription = "待发送媒体预览"
    }
    private val status = TextView(context).apply {
        textSize = 13f
        setTextColor(0xFF315B36.toInt())
        setPadding(dp(4), dp(6), dp(4), dp(4))
    }
    private val detach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) { close() }
    }

    init {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0x66FFFFFF) }
        addView(image, LinearLayout.LayoutParams(-1, -2))
        addView(status, LinearLayout.LayoutParams(-1, -2))
        addOnAttachStateChangeListener(detach)
    }

    fun showMedia(media: FriendDirectPickerBridge.Media) {
        if (media.kind == FriendDirectPickerBridge.Kind.VIDEO) select(Source.Video(media.path), "视频首帧")
        else select(Source.Image(media.path), "图片")
    }

    fun showEmoji(md5: String) { select(Source.Emoji(md5), "微信表情首帧") }

    fun clearSelection() {
        generation.incrementAndGet()
        cancelTask()
        releaseBitmap()
        status.text = ""
        visibility = View.GONE
    }

    private fun select(source: Source, label: String) {
        if (closed.get()) return
        val ticket = generation.incrementAndGet()
        val owner = instance
        cancelTask()
        releaseBitmap()
        visibility = View.VISIBLE
        status.text = "$label · 正在生成预览"
        val target = WeakReference(this)
        // Capture dimensions and the main handler, not an Activity or an owning dialog.
        val width = decodeWidth
        val height = decodeHeight
        val handler = ui
        try {
            task = worker.submit {
                if (Thread.currentThread().isInterrupted) return@submit
                val bitmap = runCatching { decode(source, width, height) }.getOrNull()
                // Native video/image decoding may ignore interruption. Both generations are
                // checked after decoding and again on the UI thread; stale output is owned here.
                val preview = target.get()
                if (preview == null || preview.closed.get() || preview.instance != owner || preview.generation.get() != ticket) {
                    bitmap?.recycle()
                    return@submit
                }
                if (!handler.post {
                    val view = target.get()
                    if (view == null || view.closed.get() || view.instance != owner || view.generation.get() != ticket) {
                        bitmap?.recycle()
                    } else {
                        view.releaseBitmap()
                        view.owned = bitmap
                        if (bitmap != null) {
                            view.image.setImageBitmap(bitmap)
                            view.image.visibility = View.VISIBLE
                            view.resizeImage(bitmap)
                            view.status.text = "$label · 点击发送后发送"
                        } else {
                            view.status.text = "$label · 预览暂不可用，仍可尝试发送"
                        }
                    }
                }) bitmap?.recycle()
            }
        } catch (error: Throwable) {
            FriendDirectDialogs.report("媒体预览入队", error)
            status.text = "$label · 预览暂不可用，仍可尝试发送"
        }
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        owned?.let(::resizeImage)
    }

    private fun resizeImage(bitmap: Bitmap) {
        val available = (width - paddingLeft - paddingRight).takeIf { it > 0 } ?: decodeWidth
        val desired = (available.toDouble() * bitmap.height / bitmap.width.coerceAtLeast(1))
            .roundToInt().coerceIn(1, maxPreviewHeight)
        if (image.layoutParams.height != desired) {
            image.layoutParams = (image.layoutParams as LinearLayout.LayoutParams).apply { height = desired }
        }
    }

    private fun cancelTask() {
        task?.let { previous ->
            previous.cancel(true)
            (previous as? Runnable)?.let { worker.remove(it) }
        }
        task = null
        worker.purge()
    }

    private fun releaseBitmap() {
        image.setImageDrawable(null)
        image.visibility = View.GONE
        owned?.let { if (!it.isRecycled) it.recycle() }
        owned = null
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        generation.incrementAndGet()
        cancelTask()
        removeOnAttachStateChangeListener(detach)
        releaseBitmap()
        status.text = ""
        visibility = View.GONE
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()

    companion object {
        // Shared across dialog instances: repeated open/close cannot accumulate native decoders.
        private val worker = ThreadPoolExecutor(2, 2, 15, TimeUnit.SECONDS,
            ArrayBlockingQueue<Runnable>(4), { job ->
                Thread(job, "Hchat-FriendMediaPreview").apply { priority = Thread.MIN_PRIORITY }
            }).apply { allowCoreThreadTimeOut(true) }
        private val instances = AtomicLong()
        private const val MAX_EMOJI_BYTES = 16 * 1024 * 1024
        private const val MAX_SOURCE_PIXELS = 120_000_000L

        private fun decode(source: Source, width: Int, height: Int): Bitmap? = when (source) {
            is Source.Image -> {
                val file = File(source.path)
                require(file.isFile && file.length() in 1L..(32L * 1024 * 1024))
                if (Build.VERSION.SDK_INT >= 28) decodeModern(ImageDecoder.createSource(file), width, height)
                else decodeLegacy(source.path, null, width, height)
            }
            is Source.Emoji -> {
                // Existing API handles encrypted/WXAM emoji conversion; never decode an MD5 as a path.
                val bytes = WeChatApis.media()?.emojis()?.decodeData(source.md5)
                if (bytes == null || bytes.isEmpty() || bytes.size > MAX_EMOJI_BYTES) null
                else if (Build.VERSION.SDK_INT >= 28) decodeModern(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), width, height)
                else decodeLegacy(null, bytes, width, height)
            }
            is Source.Video -> videoFrame(source.path, width, height)
        }

        private fun fit(width: Int, height: Int, maxWidth: Int, maxHeight: Int): Pair<Int, Int> {
            require(width > 0 && height > 0 && width.toLong() * height <= MAX_SOURCE_PIXELS)
            val ratio = minOf(1.0, maxWidth.toDouble() / width, maxHeight.toDouble() / height)
            return (width * ratio).roundToInt().coerceAtLeast(1) to (height * ratio).roundToInt().coerceAtLeast(1)
        }

        /** ImageDecoder applies embedded EXIF orientation before returning the bitmap (API28+). */
        private fun decodeModern(source: ImageDecoder.Source, width: Int, height: Int): Bitmap =
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val size = fit(info.size.width, info.size.height, width, height)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize(size.first, size.second)
            }

        private fun decodeLegacy(path: String?, bytes: ByteArray?, width: Int, height: Int): Bitmap? {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            if (path != null) BitmapFactory.decodeFile(path, options)
            else BitmapFactory.decodeByteArray(bytes!!, 0, bytes.size, options)
            val target = fit(options.outWidth, options.outHeight, width, height)
            var sample = 1
            while (options.outWidth / sample > target.first * 2 || options.outHeight / sample > target.second * 2) sample *= 2
            options.inSampleSize = sample
            options.inJustDecodeBounds = false
            val decoded = if (path != null) BitmapFactory.decodeFile(path, options)
                else BitmapFactory.decodeByteArray(bytes!!, 0, bytes.size, options)
            decoded ?: return null
            var result = decoded
            try {
                if (path != null) {
                    val orientation = runCatching {
                        ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
                    val matrix = Matrix()
                    when (orientation) {
                        2 -> matrix.setScale(-1f, 1f)
                        3 -> matrix.setRotate(180f)
                        4 -> matrix.setScale(1f, -1f)
                        5 -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
                        6 -> matrix.setRotate(90f)
                        7 -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
                        8 -> matrix.setRotate(270f)
                    }
                    if (orientation in 2..8) {
                        val rotated = Bitmap.createBitmap(result, 0, 0, result.width, result.height, matrix, true)
                        if (rotated !== result) result.recycle()
                        result = rotated
                    }
                }
                val size = fit(result.width, result.height, width, height)
                if (size.first != result.width || size.second != result.height) {
                    val scaled = Bitmap.createScaledBitmap(result, size.first, size.second, true)
                    if (scaled !== result) result.recycle()
                    result = scaled
                }
                return result
            } catch (error: Throwable) {
                if (!result.isRecycled) result.recycle()
                throw error
            }
        }

        private fun videoFrame(path: String, width: Int, height: Int): Bitmap? {
            val retriever = MediaMetadataRetriever()
            var bitmap: Bitmap? = null
            try {
                retriever.setDataSource(path)
                val rawWidth = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return null
                val rawHeight = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return null
                val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                val size = if (rotation == 90 || rotation == 270) fit(rawHeight, rawWidth, width, height)
                    else fit(rawWidth, rawHeight, width, height)
                bitmap = if (Build.VERSION.SDK_INT >= 27) {
                    retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, size.first, size.second)
                } else {
                    // Legacy API has no scaled extraction. Reject oversized native allocations first.
                    if (rawWidth.toLong() * rawHeight > 4_000_000L) return null
                    retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
                val frame = bitmap ?: return null
                val fitted = fit(frame.width, frame.height, width, height)
                if (frame.width != fitted.first || frame.height != fitted.second) {
                    val scaled = Bitmap.createScaledBitmap(frame, fitted.first, fitted.second, true)
                    if (scaled !== frame) frame.recycle()
                    bitmap = scaled
                }
                return bitmap.also { bitmap = null }
            } finally {
                bitmap?.let { if (!it.isRecycled) it.recycle() }
                runCatching { retriever.release() }
            }
        }
    }
}
