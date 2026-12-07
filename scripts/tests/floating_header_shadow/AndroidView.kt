package android.view

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Outline
import android.graphics.PorterDuff
import android.graphics.drawable.Drawable

abstract class ViewOutlineProvider {
    abstract fun getOutline(view: View, outline: Outline)
}
open class View(val context: Context = Context()) {
    val resources get() = context.resources
    var writes = 0; var invalidations = 0; var layoutRequests = 0; var colorReads = 0
    var width = 48; var height = 48
    var elevation = 0f
        set(value) { field = value; writes++ }
    var outlineProvider: ViewOutlineProvider? = null
        set(value) { field = value; writes++ }
    var clipToOutline = false
        set(value) { field = value; writes++ }
    var outlineAmbientShadowColor = android.graphics.Color.BLACK
        get() { check(android.os.Build.VERSION.SDK_INT >= 28); colorReads++; return field }
        set(value) { check(android.os.Build.VERSION.SDK_INT >= 28); field = value; writes++ }
    var outlineSpotShadowColor = android.graphics.Color.BLACK
        get() { check(android.os.Build.VERSION.SDK_INT >= 28); colorReads++; return field }
        set(value) { check(android.os.Build.VERSION.SDK_INT >= 28); field = value; writes++ }
    var background: Drawable? = null
        set(value) { field = value; writes++ }
    var backgroundTintList: ColorStateList? = null
        set(value) { field = value; writes++ }
    var backgroundTintMode: PorterDuff.Mode? = null
        set(value) { field = value; writes++ }
    fun invalidateOutline() { invalidations++ }
    fun requestLayout() { layoutRequests++ }
}
open class ViewGroup(context: Context = Context()): View(context) {
    var clipChildren = true
        set(value) { field = value; writes++ }
    var clipToPadding = true
        set(value) { field = value; writes++ }
}
