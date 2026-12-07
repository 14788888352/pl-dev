package android.graphics.drawable

open class Drawable { var alpha: Int = 255 }
class GradientDrawable : Drawable() {
    var writes = 0
    var cornerRadius: Float = 0f
        set(value) { field = value; writes++ }
    var color: android.content.res.ColorStateList? = null
        private set
    var strokeWidth = 0; var strokeColor = 0
    fun setColor(value: Int) { color = android.content.res.ColorStateList(value); writes++ }
    fun setStroke(width: Int, color: Int) { strokeWidth = width; strokeColor = color; writes++ }
}
