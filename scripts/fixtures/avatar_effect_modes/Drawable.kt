package android.graphics.drawable

import android.graphics.Canvas
import android.graphics.ColorFilter

abstract class Drawable {
    interface Callback { fun invalidateDrawable(drawable: Drawable) }
    var callback: Callback? = null
    fun invalidateSelf() { callback?.invalidateDrawable(this) }
    abstract fun draw(canvas: Canvas)
    abstract fun setAlpha(alpha: Int)
    abstract fun setColorFilter(colorFilter: ColorFilter?)
    abstract fun getOpacity(): Int
}
