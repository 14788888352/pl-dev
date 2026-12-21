// Adapted from Ujhhgtg/WeKit commit e09e52aabbfbf8370c1b149371821c76258c6c5d.
// Licensed under GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
package t.mma.hooks.items.globalbackground

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import t.mma.preferences.HchatStorage
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object GlobalBackgroundSettings {
    const val PREFS_NAME = "Hchat_global_background_config"
    const val KEY_ENABLE = "enable"
    const val KEY_DIMMING = "disable_chat_background_dimming"
    const val KEY_OPACITY = "global_bg_opacity"
    const val KEY_STATUS = "global_bg_transparent_status_bar"
    const val KEY_IMAGE = "global_bg_uri"
    const val KEY_REVISION = "revision"
    const val FILE_NAME = "global_background.png"
    const val DIRECTORY = "global_background"

    fun preferences(context: Context): SharedPreferences = HchatStorage.preferences(context, PREFS_NAME)
    fun enabled(context: Context): Boolean = preferences(context).getBoolean(KEY_ENABLE, false)
    fun dimmingDisabled(context: Context): Boolean = preferences(context).getBoolean(KEY_DIMMING, false)
    internal fun opacity(prefs: SharedPreferences): Int =
        prefs.getInt(KEY_OPACITY, BackgroundPolicy.DEFAULT_OPACITY).coerceIn(BackgroundPolicy.opacityRange)
    internal fun configured(prefs: SharedPreferences) = prefs.getString(KEY_IMAGE, null) == FILE_NAME
    internal fun revision(prefs: SharedPreferences) = prefs.getInt(KEY_REVISION, 0)
}

/** Only the marker is stored in preferences; neither a persisted grant nor an arbitrary file path is accepted. */
internal object GlobalBackgroundStore {
    private val settings = GlobalBackgroundSettings
    private fun image(context: Context) =
        File(HchatStorage.resourceDirectory(context, settings.DIRECTORY), settings.FILE_NAME)

    fun hasImage(context: Context): Boolean = settings.configured(settings.preferences(context)) &&
        image(context).let { it.isFile && it.length() in 1..BackgroundPolicy.MAX_BYTES }

    fun load(context: Context): Bitmap? = if (hasImage(context)) decode(image(context)) else null

    // Bounds and pixels come from the same open file even if the next revision is committed concurrently.
    private fun decode(file: File): Bitmap? = file.inputStream().use { input ->
        if (input.channel.size() !in 1..BackgroundPolicy.MAX_BYTES) return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFileDescriptor(input.fd, null, options)
        options.inSampleSize = BackgroundPolicy.sampleSize(options.outWidth, options.outHeight) ?: return null
        options.inJustDecodeBounds = false
        options.inPreferredConfig = Bitmap.Config.ARGB_8888
        options.inScaled = false
        input.channel.position(0)
        val bitmap = BitmapFactory.decodeFileDescriptor(input.fd, null, options) ?: return null
        if (bitmap.allocationByteCount > 16 * 1024 * 1024) {
            bitmap.recycle()
            return null
        }
        bitmap
    }

    // SAF bytes can be JPEG/WebP/… even though the fixed name follows the source module's convention.
    fun replace(context: Context, uri: Uri, expectedRevision: Int, checkActive: () -> Unit) {
        require(uri.scheme == "content")
        val file = image(context)
        val dir = requireNotNull(file.parentFile)
        check(dir.isDirectory || dir.mkdirs())
        val temporary = File.createTempFile("global_background_", ".tmp", dir)
        try {
            checkActive()
            requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                FileOutputStream(temporary).use { output ->
                    BackgroundPolicy.copyImage(input, output, checkActive)
                    output.fd.sync()
                }
            }
            checkActive()
            // Only the unpublished validation bitmap is recycled explicitly.
            checkNotNull(decode(temporary)) { "图片无效或尺寸过大" }.recycle()
            synchronized(this) {
                val prefs = settings.preferences(context)
                check(settings.revision(prefs) == expectedRevision)
                checkActive()
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                prefs.edit().putString(settings.KEY_IMAGE, settings.FILE_NAME)
                    .putInt(settings.KEY_REVISION, expectedRevision + 1).apply()
            }
        } finally {
            temporary.delete()
        }
    }

    @Synchronized fun clear(context: Context, expectedRevision: Int, checkActive: () -> Unit) {
        val prefs = settings.preferences(context)
        check(settings.revision(prefs) == expectedRevision)
        val file = image(context)
        checkActive()
        check(!file.exists() || file.delete())
        prefs.edit().remove(settings.KEY_IMAGE).putInt(settings.KEY_REVISION, expectedRevision + 1).apply()
    }
}
