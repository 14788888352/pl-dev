package android.graphics
/** Color is an unrelated parser port; preference tests do not evaluate gradient rendering. */
object Color {
    fun parseColor(value: String): Int = java.lang.Long.parseLong(value.removePrefix("#"), 16).toInt()
    fun alpha(value: Int) = value ushr 24 and 255
    fun red(value: Int) = value ushr 16 and 255
    fun green(value: Int) = value ushr 8 and 255
    fun blue(value: Int) = value and 255
    fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b
}
