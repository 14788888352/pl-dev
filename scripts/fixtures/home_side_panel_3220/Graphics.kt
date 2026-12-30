package android.graphics
object Color { const val BLACK = 0xff000000.toInt(); const val WHITE = -1; fun rgb(r: Int, g: Int, b: Int) = BLACK or (r shl 16) or (g shl 8) or b }
class Outline { fun setRoundRect(l: Int, t: Int, r: Int, b: Int, radius: Float) {} }
class Rect
class Typeface { companion object { const val NORMAL = 0; fun create(name: String, style: Int) = Typeface() } }
class Bitmap {
    val isRecycled = false
    enum class CompressFormat { PNG }
    fun compress(format: CompressFormat, quality: Int, stream: java.io.OutputStream) = true
}
object BitmapFactory { fun decodeFile(path: String): Bitmap? = null; fun decodeStream(input: java.io.InputStream): Bitmap? = null }
class Paint { fun measureText(text: String) = text.length * 8f }
