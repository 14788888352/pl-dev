package android.graphics

object Color { const val BLACK: Int = -16777216 }
object PorterDuff { enum class Mode { SRC_IN } }
class Outline {
    var left = 0; var top = 0; var right = 0; var bottom = 0
    var radius = 0f; var alpha = 1f
    fun setRoundRect(l: Int, t: Int, r: Int, b: Int, value: Float) {
        left = l; top = t; right = r; bottom = b; radius = value
    }
}
