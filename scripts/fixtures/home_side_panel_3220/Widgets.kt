package android.widget
import android.content.Context
import android.view.ViewGroup
open class FrameLayout(context: Context) : ViewGroup(context) {
    class LayoutParams(width: Int, height: Int, var gravity: Int = 0) : ViewGroup.LayoutParams(width, height)
}
open class RelativeLayout(context: Context) : ViewGroup(context) {
    class LayoutParams(width: Int, height: Int) : ViewGroup.LayoutParams(width, height) {
        var marginStart = 0
        fun addRule(value: Int) {}; fun removeRule(value: Int) {}
    }
    companion object { const val ALIGN_PARENT_START = 20; const val CENTER_VERTICAL = 15; const val CENTER_IN_PARENT = 13 }
}
class LinearLayout(context: Context) : ViewGroup(context) {
    var orientation = 0; var gravity = 0
    class LayoutParams(width: Int, height: Int, val weight: Float = 0f) : ViewGroup.LayoutParams(width, height) { var gravity = 0 }
    companion object { const val HORIZONTAL = 0; const val VERTICAL = 1 }
}
class ImageView(context: Context) : android.view.View(context) {
    enum class ScaleType { CENTER_CROP }
    var scaleType = ScaleType.CENTER_CROP
    var drawable: android.graphics.drawable.Drawable? = null
    fun setImageBitmap(bitmap: android.graphics.Bitmap) { drawable = android.graphics.drawable.BitmapDrawable(bitmap) }
}
class TextView(context: Context) : android.view.View(context) {
    var text: CharSequence = ""; var textSize = 0f; var typeface: android.graphics.Typeface? = null
    var maxLines = 0; var ellipsize: Any? = null; val paint = android.graphics.Paint()
    fun setTextColor(color: Int) {}
}
