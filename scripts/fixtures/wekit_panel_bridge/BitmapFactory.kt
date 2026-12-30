package android.graphics

class Bitmap
class BitmapFactory {
    class Options {
        @JvmField var inJustDecodeBounds = false
        @JvmField var outWidth = -1
        @JvmField var outHeight = -1
    }
    companion object {
        @JvmStatic fun decodeFile(path: String, options: Options): Bitmap? {
            javax.imageio.ImageIO.createImageInputStream(java.io.File(path)).use { input ->
                val readers = javax.imageio.ImageIO.getImageReaders(input)
                if (!readers.hasNext()) return null
                val reader = readers.next()
                try {
                    reader.input = input
                    options.outWidth = reader.getWidth(0)
                    options.outHeight = reader.getHeight(0)
                } finally { reader.dispose() }
            }
            return null
        }
    }
}
