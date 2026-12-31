// Adapted from Ujhhgtg/WeKit commit e09e52aabbfbf8370c1b149371821c76258c6c5d.
// Licensed under GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
package t.mma.hooks.items.globalbackground

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.Window
import t.mma.hooks.core.OwnedHandler
import t.mma.utils.KavaReflector
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** A window's inset policy belongs to its host. Undo only values still owned by this instance. */
@Suppress("DEPRECATION")
internal class TransparentStatusBar(window: Window, private val main: OwnedHandler) {
    private val owner = WeakReference(window)
    private val flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
    private var originalFlags = 0
    private var originalColor: Int? = null
    private var changedContrast = false
    private var changedFit = false
    private val fitGetter = if (Build.VERSION.SDK_INT >= 30) {
        KavaReflector.findMethodRecursive(window.javaClass, "decorFitsSystemWindows")
            ?: KavaReflector.findMethodRecursive(window.javaClass, "getDecorFitsSystemWindows")
    } else null
    private fun fits(window: Window): Boolean? =
        fitGetter?.let { KavaReflector.invoke(it, window) as? Boolean }

    private class Saved(val before: ColorDrawable, val applied: ColorDrawable)
    private val cleared = WeakHashMap<View, Saved>()
    private var statusMask = WeakReference<View>(null)
    private val delayed = Runnable { (owner.get()?.peekDecorView() as? ViewGroup)?.let(::clearMasks) }

    fun apply() {
        applyState(discoverStatusMask = true)
        main.remove(delayed)
        main.postDelayed(delayed, 80L)
    }

    /** 3220 draw observer: constant window checks plus known masks/top three siblings; no queued frames. */
    fun applyBeforeDraw() = applyState(discoverStatusMask = false)

    fun cancelPending() = main.remove(delayed)

    private fun applyState(discoverStatusMask: Boolean) {
        val window = owner.get() ?: return
        val decor = window.decorView as? ViewGroup ?: return
        if (window.statusBarColor != Color.TRANSPARENT) {
            originalColor = window.statusBarColor
            window.statusBarColor = Color.TRANSPARENT
        }
        if (Build.VERSION.SDK_INT >= 29 && window.isStatusBarContrastEnforced) {
            changedContrast = true
            window.isStatusBarContrastEnforced = false
        }
        // There is no public getter for the API 30+ policy. If unreadable, use only reversible bits.
        val fit = fits(window)
        if (Build.VERSION.SDK_INT >= 30 && fit != null) {
            if (fit) {
                changedFit = true
                window.setDecorFitsSystemWindows(false)
            }
        } else {
            val before = decor.systemUiVisibility
            originalFlags = originalFlags or (flags and before.inv())
            if ((before or flags) != before) decor.systemUiVisibility = before or flags
        }
        clearMasks(decor, discoverStatusMask)
    }

    private fun clearMasks(decor: ViewGroup) = clearMasks(decor, discoverStatusMask = true)

    private fun clearMasks(decor: ViewGroup, discoverStatusMask: Boolean) {
        if (discoverStatusMask) decor.findViewById<View>(android.R.id.statusBarBackground)?.let(::clear)
        else statusMask.get()?.takeIf { it.rootView === decor }?.let(::clear)
        val inset = decor.rootWindowInsets?.systemWindowInsetTop?.takeIf { it > 0 }
            ?: (24 * decor.resources.displayMetrics.density).toInt()
        for (i in maxOf(0, decor.childCount - 3) until decor.childCount) {
            val child = decor.getChildAt(i)
            // OEM fallback: a short top color strip, never a bottom bar, content container or button.
            if (child.id == android.R.id.navigationBarBackground || child is ViewGroup ||
                child.isClickable || child.isFocusable || child.top != 0 || child.height !in 1..inset ||
                child.width <= 0 || child.width < decor.width
            ) continue
            clear(child)
        }
    }

    private fun clear(view: View) {
        if (view.id == android.R.id.statusBarBackground) statusMask = WeakReference(view)
        val before = view.background as? ColorDrawable ?: return
        if (before.color == Color.TRANSPARENT) return
        val blank = ColorDrawable(Color.TRANSPARENT)
        cleared[view] = Saved(before, blank)
        view.background = blank
    }

    fun restore() {
        main.remove(delayed)
        for ((view, saved) in cleared) {
            if (view.background === saved.applied && saved.applied.color == Color.TRANSPARENT) view.background = saved.before
        }
        cleared.clear()
        statusMask.clear()
        val window = owner.get() ?: return
        val decor = window.peekDecorView()
        if (originalFlags != 0 && decor != null) {
            decor.systemUiVisibility = decor.systemUiVisibility and originalFlags.inv()
        }
        if (Build.VERSION.SDK_INT >= 30 && changedFit && fits(window) == false) {
            window.setDecorFitsSystemWindows(true)
        }
        if (Build.VERSION.SDK_INT >= 29 && changedContrast && !window.isStatusBarContrastEnforced) {
            window.isStatusBarContrastEnforced = true
        }
        originalColor?.let { if (window.statusBarColor == Color.TRANSPARENT) window.statusBarColor = it }
    }
}
