package t.mma.hooks.items.voicepreview

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
    private val main = Handler(Looper.getMainLooper())
    private val io = ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(4), { task -> Thread(task, "Hchat-VoiceArtwork").apply { isDaemon = true } })
        .apply { allowCoreThreadTimeOut(true) }

    private fun file(context: Context) = File(HchatStorage.resourceDirectory(context, "voice_floating"), "record.png")
    fun hasImage(context: Context) = file(context).isFile

    fun load(context: Context, callback: (Bitmap?) -> Unit): AutoCloseable {
        val cancelled = java.util.concurrent.atomic.AtomicBoolean()
        val app = context.applicationContext
        runCatching {
            io.execute {
                val image = runCatching { file(app).takeIf { it.isFile }?.let(::decode) }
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
            val bitmap = decode(source)
            try { staged.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
            finally { bitmap.recycle() }
            check(active())
            Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            changed(context)
            return true
        } finally { source.delete(); staged.delete() }
    }
}
