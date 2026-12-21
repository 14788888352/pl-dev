package t.mma.hooks.items.messagemenuaggregate

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import t.mma.hooks.api.message.SingleMessageMenuAggregateApi
import t.mma.hooks.api.message.SingleMessageMenuLocator
import t.mma.hooks.items.monetengine.MonetSurfaces
import kotlin.math.roundToInt

/** Same panel geometry as the 1970 settings cards, without a second Compose owner on the chat page. */
internal object MessageMenuAggregateDialog {
    fun show(activity: Activity, actions: List<MenuItem>, onDismiss: (MenuItem?) -> Unit): AutoCloseable {
        val metrics = activity.resources.displayMetrics
        fun dp(value: Int) = (value * metrics.density).roundToInt()
        val decor = activity.window.decorView
        val availableWidth = decor.width.takeIf { it > 0 } ?: metrics.widthPixels
        val availableHeight = decor.height.takeIf { it > 0 } ?: metrics.heightPixels
        val width = (availableWidth * .735f).roundToInt().coerceIn(dp(280), dp(440))
            .coerceAtMost((availableWidth - dp(24)).coerceAtLeast(1))
        val dark = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val monet = MonetSurfaces.current(dark)
        val panel = monet?.surfaceHigh ?: if (dark) 0xff25362b.toInt() else 0xffbbefc2.toInt()
        val card = monet?.surface ?: if (dark) 0xff1b251e.toInt() else 0xffe0ffe1.toInt()
        val accent = monet?.primary ?: if (dark) 0xff99df9f.toInt() else 0xff175921.toInt()
        val ink = if (dark) 0xffeef4ee.toInt() else 0xff162618.toInt()
        fun shape(color: Int, radius: Int) = GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }
        fun feedback(color: Int, radius: Int) = RippleDrawable(
            ColorStateList.valueOf((accent and 0x00ffffff) or 0x28000000), shape(color, radius), shape(Color.WHITE, radius)
        )
        fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val dialog = Dialog(activity).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCanceledOnTouchOutside(true)
        }
        var selected: MenuItem? = null
        var finished = false
        val root = column().apply {
            background = shape(panel, 26)
            setPadding(dp(22), dp(22), dp(22), dp(12))
        }
        root.addView(TextView(activity).apply {
            text = SingleMessageMenuAggregateApi.GROUP_TITLE
            textSize = 21f
            setTextColor(ink)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, 0, 0, dp(14))
        })
        val list = column()
        actions.forEachIndexed { index, item ->
            val row = TextView(activity).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                textSize = 16f
                minHeight = dp(50)
                setPaddingRelative(dp(16), dp(12), dp(16), dp(12))
                setTextColor(ink)
                background = feedback(card, 4)
                if (item.itemId == SingleMessageMenuLocator.HCHAT_REPEAT_MENU_ITEM_ID) {
                    text = "+1    ${item.title}"
                } else {
                    text = item.title
                    // Copy drawables before resizing: the original still belongs to the native menu.
                    val icon = runCatching { item.icon?.constantState?.newDrawable(resources)?.mutate() }.getOrNull()
                    icon?.setBounds(0, 0, dp(22), dp(22))
                    compoundDrawablePadding = dp(12)
                    setCompoundDrawablesRelative(icon, null, null, null)
                }
                isEnabled = item.isEnabled
                alpha = if (isEnabled) 1f else .45f
                setOnClickListener {
                    if (!finished && selected == null && item.isEnabled && item.isVisible) {
                        selected = item
                        dialog.dismiss()
                    }
                }
            }
            list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { if (index > 0) topMargin = dp(2) })
        }
        val scroll = object : ScrollView(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val cap = (availableHeight * .55f).roundToInt()
                val height = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) cap
                    else minOf(cap, MeasureSpec.getSize(heightMeasureSpec))
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST))
            }
        }
        scroll.background = shape(panel, 16)
        scroll.clipToOutline = true
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, -2, 1f))
        root.addView(TextView(activity).apply {
            text = "关闭"
            textSize = 14f
            setTextColor(accent)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPaddingRelative(dp(16), 0, dp(16), 0)
            background = feedback(Color.TRANSPARENT, 24)
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END; topMargin = dp(10) })
        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.CENTER)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.56f)
        }
        dialog.setOnDismissListener {
            if (!finished) {
                finished = true
                onDismiss(selected)
            }
        }
        dialog.show()
        return AutoCloseable {
            // A queued onDismiss can still run after the row has been recycled.
            finished = true
            dialog.setOnDismissListener(null)
            dialog.dismiss()
        }
    }
}
