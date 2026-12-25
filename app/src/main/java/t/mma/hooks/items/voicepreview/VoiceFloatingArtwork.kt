package t.mma.hooks.items.voicepreview

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Movie
import android.net.Uri
import android.os.Handler
import android.os.Looper
import t.mma.preferences.HchatStorage
import t.mma.utils.HLog
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** One managed, bounded picture; source URI grants and temporary files never enter backups. */
internal object VoiceFloatingArtwork {
    private const val LIMIT = 16L * 1024 * 1024
    private const val EDGE = 512
    // Movie cannot subsample GIFs. Bound its canvas before invoking the native decoder.
    private const val GIF_EDGE = 2048
    private const val GIF_PIXELS = 2048L * 2048
    private const val GIF_FRAMES = 256
    private const val GIF_DECODED_PIXELS = 16L * 1024 * 1024
    private val main = Handler(Looper.getMainLooper())
    private val io = ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(4), { task -> Thread(task, "Hchat-VoiceArtwork").apply { isDaemon = true } })
        .apply { allowCoreThreadTimeOut(true) }

    private fun file(context: Context) = File(HchatStorage.resourceDirectory(context, "voice_floating"), "record.png")
    fun hasImage(context: Context) = file(context).isFile

    class Image(val bitmap: Bitmap? = null, val movie: Movie? = null) {
        fun recycle() { bitmap?.recycle() }
    }

    fun load(context: Context, callback: (Image?) -> Unit): AutoCloseable {
        val cancelled = java.util.concurrent.atomic.AtomicBoolean()
        val app = context.applicationContext
        runCatching {
            io.execute {
                val image = runCatching { file(app).takeIf { it.isFile }?.let(::decodeImage) }
                    .onFailure { HLog.e("[Hchat:VoiceFloating] 读取唱片图片失败", it) }.getOrNull()
                main.post { if (cancelled.get()) image?.recycle() else callback(image) }
            }
        }.onFailure { main.post { if (!cancelled.get()) callback(null) } }
        return AutoCloseable { cancelled.set(true) }
    }

    fun save(context: Context, uri: Uri, active: () -> Boolean, callback: (Boolean) -> Unit) {
        val app = context.applicationContext
        runCatching {
            io.execute {
                val success = runCatching { importImage(app, uri, active) }
                    .onFailure { HLog.e("[Hchat:VoiceFloating] 导入唱片图片失败", it) }.getOrDefault(false)
                main.post { callback(success) }
            }
        }.onFailure { callback(false) }
    }

    fun clear(context: Context, callback: (Boolean) -> Unit) {
        val app = context.applicationContext
        runCatching {
            io.execute {
                val success = runCatching {
                    val image = file(app)
                    check(!image.exists() || image.delete())
                    changed(app)
                    true
                }.onFailure { HLog.e("[Hchat:VoiceFloating] 恢复唱片图片失败", it) }.getOrDefault(false)
                main.post { callback(success) }
            }
        }.onFailure { callback(false) }
    }

    private fun changed(context: Context) {
        val prefs = HchatStorage.preferences(context, VoicePreviewSettings.PREFS_NAME)
        prefs.edit().putString(VoicePreviewSettings.KEY_FLOATING_ARTWORK, java.util.UUID.randomUUID().toString()).apply()
    }

    private fun decode(source: File): Bitmap {
        check(source.length() in 1L..LIMIT) { "图片为空或超过 16MB" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, bounds)
        check(bounds.outWidth > 0 && bounds.outHeight > 0) { "图片格式不可用" }
        var sample = 1
        while ((bounds.outWidth.toLong() + sample - 1) / sample > EDGE ||
            (bounds.outHeight.toLong() + sample - 1) / sample > EDGE) sample *= 2
        return BitmapFactory.decodeFile(source.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: error("图片解码失败")
    }

    private fun isGif(source: File): Boolean = source.inputStream().use { input ->
        val header = ByteArray(6)
        var count = 0
        while (count < header.size) {
            val read = input.read(header, count, header.size - count)
            if (read < 0) return@use false
            if (read == 0) continue
            count += read
        }
        header.contentEquals("GIF87a".toByteArray(Charsets.US_ASCII)) ||
            header.contentEquals("GIF89a".toByteArray(Charsets.US_ASCII))
    }

    /** Validate all blocks before Movie allocates native frames; a small file can expand enormously. */
    private fun gifDimensions(source: File): Pair<Int, Int> =
        java.io.DataInputStream(source.inputStream().buffered()).use { input ->
            fun word() = input.readUnsignedByte() or (input.readUnsignedByte() shl 8)
            fun skip(count: Int) {
                var left = count
                while (left > 0) {
                    val skipped = input.skipBytes(left)
                    check(skipped > 0) { "GIF 文件不完整" }
                    left -= skipped
                }
            }
            fun table(packed: Int) { if (packed and 128 != 0) skip(3 * (1 shl ((packed and 7) + 1))) }
            fun blocks() { while (true) { val count = input.readUnsignedByte(); if (count == 0) break; skip(count) } }
            skip(6) // isGif already checked the signature.
            val width = word(); val height = word()
            val pixels = width.toLong() * height
            check(width in 1..GIF_EDGE && height in 1..GIF_EDGE && pixels <= GIF_PIXELS) {
                "GIF 画布超过 2048×2048"
            }
            val packed = input.readUnsignedByte()
            skip(2); table(packed)
            var frames = 0
            while (true) {
                when (input.readUnsignedByte()) {
                    0x21 -> { input.readUnsignedByte(); blocks() }
                    0x2c -> {
                        val left = word(); val top = word(); val frameWidth = word(); val frameHeight = word()
                        check(frameWidth > 0 && frameHeight > 0 && left + frameWidth <= width && top + frameHeight <= height) {
                            "GIF 帧超出画布"
                        }
                        frames++
                        check(frames <= GIF_FRAMES && pixels * frames <= GIF_DECODED_PIXELS) { "GIF 帧数或解码内存过大" }
                        table(input.readUnsignedByte())
                        check(input.readUnsignedByte() in 2..8) { "GIF 压缩数据不可用" }
                        blocks()
                    }
                    0x3b -> { check(frames > 0) { "GIF 没有图像帧" }; break }
                    else -> error("GIF 数据块不可用")
                }
            }
            width to height
        }

    @Suppress("DEPRECATION")
    private fun decodeImage(source: File): Image {
        check(source.length() in 1L..LIMIT) { "图片为空或超过 16MB" }
        if (!isGif(source)) return Image(bitmap = decode(source))
        // Inspect actual bytes, not the extension or provider MIME type.
        val (width, height) = gifDimensions(source)
        val movie = Movie.decodeFile(source.path) ?: error("GIF 解码失败")
        check(movie.width() == width && movie.height() == height) { "GIF 内容不可用" }
        movie.setTime(0) // The Boolean reports a frame change, not decoding success.
        return Image(movie = movie)
    }

    private fun importImage(context: Context, uri: Uri, active: () -> Boolean): Boolean {
        check(active())
        val target = file(context)
        val work = File(context.cacheDir, "hchat_voice_artwork").apply { check(isDirectory || mkdirs()) }
        val source = File.createTempFile("record-", ".import", work)
        val staged = File.createTempFile("record-", ".tmp", work)
        try {
            val input = context.contentResolver.openInputStream(uri) ?: error("图片读取失败")
            input.use { from -> source.outputStream().use { to ->
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    check(active())
                    val count = from.read(buffer)
                    if (count < 0) break
                    if (count == 0) continue
                    total += count
                    check(total <= LIMIT) { "图片超过 16MB" }
                    to.write(buffer, 0, count)
                }
            } }
            val image = decodeImage(source)
            try {
                if (image.movie != null) {
                    // Preserve every GIF frame. The legacy managed filename stays stable
                    // so existing configuration backups continue to round-trip the file.
                    source.inputStream().use { from -> staged.outputStream().use { from.copyTo(it) } }
                } else {
                    staged.outputStream().use { check(image.bitmap!!.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                }
            } finally { image.recycle() }
            check(active())
            Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            changed(context)
            return true
        } finally { source.delete(); staged.delete() }
    }
}
