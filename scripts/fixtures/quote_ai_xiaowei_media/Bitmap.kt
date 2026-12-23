package android.graphics

class Bitmap

/** Header-only JVM double: tests assert production size/pixel gates, not the Android decoder. */
object BitmapFactory {
    class Options {
        var inJustDecodeBounds = false
        var outWidth = -1
        var outHeight = -1
    }
    @JvmStatic fun decodeFile(path: String, options: Options): Bitmap? {
        check(options.inJustDecodeBounds)
        val bytes = java.io.FileInputStream(path).use { it.readNBytes(24) }
        if (bytes.size >= 24 && bytes.copyOfRange(0, 8).contentEquals(byteArrayOf(-119,80,78,71,13,10,26,10)) &&
            String(bytes, 12, 4, Charsets.US_ASCII) == "IHDR") {
            val buffer = java.nio.ByteBuffer.wrap(bytes)
            options.outWidth = buffer.getInt(16)
            options.outHeight = buffer.getInt(20)
        }
        return null
    }
}
