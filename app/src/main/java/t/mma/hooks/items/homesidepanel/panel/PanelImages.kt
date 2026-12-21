package t.mma.hooks.items.homesidepanel.panel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import t.mma.preferences.HchatStorage
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.UUID

/** IO-only. Imports have fresh IDs; only the layout owner may retire an unreferenced ID. */
internal class PanelImages(private val context: Context) {
    private companion object {
        const val MAX_BYTES = 50L * 1024 * 1024
        const val MAX_EDGE = 2048
        const val MAX_PIXELS = 2_097_152L
    }

    private fun directory(create: Boolean): Path {
        val storage = HchatStorage.storageDir(context).toPath()
        val parent = storage.resolve("side_panel")
        val directory = parent.resolve("panel_1970")
        for (path in listOf(storage, parent, directory)) {
            check(!Files.isSymbolicLink(path)) { "无效的图片目录" }
            if (create && !Files.isDirectory(path, NOFOLLOW_LINKS)) Files.createDirectories(path)
        }
        return directory
    }

    private fun existing(id: String): Path? {
        if (!validPanelAssetId(id)) return null
        return directory(false).resolve(id).takeIf { Files.isRegularFile(it, NOFOLLOW_LINKS) }
    }

    private fun copy(uri: Uri, partial: Path) {
        val stream = context.contentResolver.openInputStream(uri) ?: throw IOException("无法读取图片")
        stream.use { input ->
            Files.newOutputStream(partial, NOFOLLOW_LINKS).use { output ->
                var size = 0L
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                    val count = input.read(buffer)
                    if (count < 0) break
                    size += count
                    require(count > 0 && size <= MAX_BYTES) { "图片无效或超过 50 MiB" }
                    output.write(buffer, 0, count)
                }
            }
        }
    }

    private class Info(val width: Int, val height: Int, val orientation: Int) {
        val swap = orientation in ExifInterface.ORIENTATION_TRANSPOSE..ExifInterface.ORIENTATION_ROTATE_270

        fun sample(edge: Int): Int {
            var factor = 1
            while (true) {
                val w = (width + factor - 1) / factor
                val h = (height + factor - 1) / factor
                if (maxOf(w, h) <= edge && w.toLong() * h <= MAX_PIXELS) return factor
                factor *= 2
            }
        }
    }

    private fun info(path: Path): Info {
        require(Files.size(path) in 1..MAX_BYTES) { "图片无效或超过 50 MiB" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        Files.newInputStream(path, NOFOLLOW_LINKS).use { BitmapFactory.decodeStream(it, null, bounds) }
        checkPanelImageSize(bounds.outWidth, bounds.outHeight)
        val orientation = try {
            Files.newInputStream(path, NOFOLLOW_LINKS).use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        } catch (_: IOException) {
            ExifInterface.ORIENTATION_NORMAL
        }
        return Info(bounds.outWidth, bounds.outHeight, orientation)
    }

    private fun sampled(path: Path, sample: Int): Bitmap {
        val options = BitmapFactory.Options().apply { inSampleSize = sample; inScaled = false }
        val bitmap = Files.newInputStream(path, NOFOLLOW_LINKS).use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IOException("无法解码图片")
        if (maxOf(bitmap.width, bitmap.height) > MAX_EDGE || bitmap.width.toLong() * bitmap.height > MAX_PIXELS) {
            bitmap.recycle()
            throw IOException("图片解码尺寸过大")
        }
        return bitmap
    }

    fun importImage(uri: Uri, card: PanelCard): PanelCard {
        require(card.type == PanelCardType.IMAGE)
        val dir = directory(true)
        val id = UUID.randomUUID().toString()
        val partial = Files.createTempFile(dir, ".$id-", ".part")
        try {
            copy(uri, partial)
            val info = info(partial)
            // Bounds alone may succeed on a truncated file.
            sampled(partial, info.sample(256)).recycle()
            val result = card.copy(
                imageAssetId = id,
                imageWidthPx = if (info.swap) info.height else info.width,
                imageHeightPx = if (info.swap) info.width else info.height,
            )
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            Files.move(partial, dir.resolve(id), ATOMIC_MOVE)
            return result
        } finally {
            Files.deleteIfExists(partial)
        }
    }

    fun decode(card: PanelCard): Bitmap? {
        if (card.type != PanelCardType.IMAGE) return null
        return try {
            val path = existing(card.imageAssetId ?: return null) ?: return null
            // Never trust the dimensions in an imported layout when allocating a bitmap.
            val info = info(path)
            val source = sampled(path, info.sample(MAX_EDGE))
            val matrix = Matrix()
            when (info.orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
                else -> return source
            }
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true).also {
                if (it !== source) source.recycle()
            }
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    fun delete(id: String) {
        existing(id)?.let { Files.deleteIfExists(it) }
    }
}
