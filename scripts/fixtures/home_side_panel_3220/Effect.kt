package t.mma.hooks.items.homesidepanel
/** Explicit drawing boundary only. Runtime, preference and geometry production are real. */
class AvatarHeaderEffect(root: android.view.View, content: android.view.View?) : android.graphics.drawable.Drawable() {
    data class Update(val color: String, val period: Int, val width: Float, val electric: Boolean,
                      val scaleLightningWidth: Boolean, val inset: Float?, val mode: String?,
                      val size: Float, val side: Float?)
    var stops = 0
    var last: Update? = null
    fun stop() { stops++ }
    fun update(color: String, speed: Int, width: Float, lightning: Boolean,
               scaleLightningWidth: Boolean = false, avatarInsetDp: Float? = null) {
        last = Update(color, speed, width, lightning, scaleLightningWidth, avatarInsetDp, null, 1f, null)
    }
    fun update(color: String, speed: Int, width: Float, lightning: Boolean,
               scaleLightningWidth: Boolean = false, avatarInsetDp: Float? = null,
               mode: String?, sizeScale: Float = 1f, avatarSidePx: Float? = null) {
        last = Update(color, speed, width, lightning, scaleLightningWidth, avatarInsetDp, mode, sizeScale, avatarSidePx)
    }
}
