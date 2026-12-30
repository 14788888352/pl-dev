package android.graphics.drawable
open class Drawable
class BitmapDrawable(val bitmap: android.graphics.Bitmap) : Drawable()
class GradientDrawable : Drawable() { var shape = 0; fun setColor(color: Int) {}; companion object { const val OVAL = 1 } }
