package t.mma.hooks.items.messagemenuaggregate

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.TextView
import kotlin.math.pow

/** Binds the Hchat glyph to the current native menu row, never to a previous icon tint. */
object MessageMenuAggregateTint {
    /** Return the exact native-row color selected for a fresh icon instance. */
    fun colorForNativeRow(row: View): Int {
        val tint = tintForNativeRow(row)
        return tint.getColorForState(row.drawableState, tint.defaultColor)
    }

    fun forNativeRow(icon: Drawable, row: View): Drawable {
        val tint = tintForNativeRow(row)
        val instance = icon.constantState?.newDrawable(row.resources)?.mutate() ?: icon.mutate()
        instance.setTintList(tint)
        return instance
    }

    private fun tintForNativeRow(row: View): ColorStateList {
        val background = opaqueBackground(row)
        val foreground = textForeground(row)
        return when {
            background == null -> foreground?.colors ?: ColorStateList.valueOf(contrastFallback(row))
            foreground != null && Color.alpha(foreground.current) == 0xff &&
                contrastRatio(foreground.current, background) >= MIN_CONTRAST -> ColorStateList.valueOf(foreground.current)
            else -> ColorStateList.valueOf(bestContrast(background))
        }
    }

    private data class Foreground(val colors: ColorStateList, val current: Int)

    private fun textForeground(row: View): Foreground? {
        val pending = ArrayDeque<View>()
        pending.add(row)
        var visited = 0
        while (pending.isNotEmpty() && visited++ < 64) {
            val view = pending.removeFirst()
            if (view is TextView && view.visibility == View.VISIBLE && view.text.isNotEmpty()) {
                val colors = view.textColors
                val current = colors.getColorForState(view.drawableState, colors.defaultColor)
                if (Color.alpha(current) == 0xff) return Foreground(colors, current)
            }
            if (view is android.view.ViewGroup) {
                for (index in 0 until view.childCount) pending.addLast(view.getChildAt(index))
            }
        }
        return null
    }

    private fun opaqueBackground(row: View): Int? {
        var view: View? = row
        var visited = 0
        while (view != null && visited++ < 12) {
            val drawable = view.background as? ColorDrawable
            if (drawable != null && Color.alpha(drawable.color) == 0xff) return drawable.color
            view = view.parent as? View
        }
        return null
    }

    private fun contrastFallback(row: View): Int {
        var view: View? = row
        var visited = 0
        while (view != null && visited++ < 12) {
            val color = (view.background as? ColorDrawable)?.color
            if (color != null && Color.alpha(color) == 0xff) return bestContrast(color)
            view = view.parent as? View
        }
        val values = row.context.obtainStyledAttributes(intArrayOf(android.R.attr.colorBackground))
        val background = try { values.getColor(0, Color.WHITE) } finally { values.recycle() }
        return bestContrast(background)
    }

    private fun bestContrast(background: Int): Int =
        if (contrastRatio(Color.WHITE, background) >= contrastRatio(Color.BLACK, background)) Color.WHITE else Color.BLACK

    private fun contrastRatio(foreground: Int, background: Int): Float {
        val a = luminance(foreground)
        val b = luminance(background)
        return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
    }

    private fun luminance(color: Int): Float {
        fun channel(value: Int): Float {
            val s = value / 255f
            return if (s <= 0.04045f) s / 12.92f else ((s + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
        }
        return 0.2126f * channel(Color.red(color)) +
            0.7152f * channel(Color.green(color)) +
            0.0722f * channel(Color.blue(color))
    }

    private const val MIN_CONTRAST = 4.5f

}
