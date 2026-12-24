package t.mma.hooks.items.messagemenuaggregate

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import t.mma.hooks.api.message.SingleMessageMenuAggregateApi
import t.mma.hooks.api.message.SingleMessageMenuLocator
import t.mma.hooks.items.monetengine.MonetSurfaces
import t.mma.utils.HLog
import kotlin.math.roundToInt

/** Native views keep the chat page on its existing window/lifecycle owner. */
internal object MessageMenuAggregateDialog {
    fun show(activity: Activity, actions: List<MenuItem>, onDismiss: (MenuItem?) -> Unit): AutoCloseable {
        val metrics = activity.resources.displayMetrics
        fun dp(value: Int) = (value * metrics.density).roundToInt()
        val decor = activity.window.decorView
        val availableWidth = decor.width.takeIf { it > 0 } ?: metrics.widthPixels
        val availableHeight = decor.height.takeIf { it > 0 } ?: metrics.heightPixels
        val capsules = MessageMenuAggregateSettings.supportsAppearance(activity)
        val width = (if (capsules) (availableWidth * .9f).roundToInt().coerceIn(dp(280), dp(560))
            else (availableWidth * .735f).roundToInt().coerceIn(dp(280), dp(440)))
            .coerceAtMost((availableWidth - dp(24)).coerceAtLeast(1))
        val dark = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val monet = MonetSurfaces.current(dark)
        val appearance = if (capsules) MessageMenuAggregateSettings.appearance(
            MessageMenuAggregateSettings.preferences(activity)
        ) else MessageMenuAggregateSettings.Appearance()
        fun configured(value: String, fallback: Int): Int =
            if (value.isEmpty()) fallback else runCatching { Color.parseColor(value) }.getOrDefault(fallback)
        val panel = configured(appearance.panel,
            monet?.surfaceHigh ?: if (dark) 0xff25362b.toInt() else 0xffbbefc2.toInt())
        val card = monet?.surface ?: if (dark) 0xff1b251e.toInt() else 0xffe0ffe1.toInt()
        val accent = monet?.primary ?: if (dark) 0xff99df9f.toInt() else 0xff175921.toInt()
        val ink = configured(appearance.foreground, if (dark) 0xffeef4ee.toInt() else 0xff162618.toInt())
        val moduleCard = configured(appearance.moduleCapsule, card)
        val pluginCard = configured(appearance.pluginCapsule,
            monet?.primaryContainer ?: if (dark) 0xff28354e.toInt() else 0xffe5ecff.toInt())
        val divider = monet?.divider ?: if (dark) 0xff536357.toInt() else 0xff83b58c.toInt()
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
            val horizontal = dp(if (capsules) 16 else 22)
            setPadding(horizontal, dp(22), horizontal, dp(12))
        }
        root.addView(TextView(activity).apply {
            text = SingleMessageMenuAggregateApi.GROUP_TITLE
            textSize = 21f
            setTextColor(ink)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, 0, 0, dp(14))
        })
        val list = column()
        fun capsule(item: MenuItem, color: Int): View = object : FrameLayout(activity) {
            // The visible capsule owns the gesture, even if a host styles its label
            // as selectable/clickable. The ancestor ScrollView can still intercept a drag.
            override fun onInterceptTouchEvent(event: MotionEvent) = true
        }.apply {
            minimumHeight = dp(48)
            setPaddingRelative(dp(10), dp(8), dp(10), dp(8))
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            background = feedback(color, 1000)
            isEnabled = item.isEnabled
            isFocusable = item.isEnabled
            alpha = if (isEnabled) 1f else .45f
            contentDescription = item.title
            var hasIcon = false
            if (item.itemId == SingleMessageMenuLocator.HCHAT_REPEAT_MENU_ITEM_ID) {
                hasIcon = true
                addView(TextView(activity).apply {
                    text = "+1"
                    textSize = 17f
                    setTextColor(ink)
                    gravity = Gravity.CENTER
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    isClickable = false
                    isFocusable = false
                }, FrameLayout.LayoutParams(dp(22), dp(24), Gravity.START or Gravity.CENTER_VERTICAL))
            } else {
                // Only an isolated copy is handed to ImageView or receives the configured tint.
                val icon = capsuleIcon(item, resources, dp(22))
                if (icon != null) {
                    hasIcon = true
                    if (appearance.foreground.isNotEmpty()) icon.setTint(ink)
                    addView(ImageView(activity).apply {
                        setImageDrawable(icon)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        isClickable = false
                        isFocusable = false
                    }, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.START or Gravity.CENTER_VERTICAL))
                }
            }
            addView(TextView(activity).apply {
                text = item.title
                textSize = 14f
                setTextColor(ink)
                gravity = Gravity.CENTER
                // Reserve equal space on both sides so the name is centred in
                // the capsule itself, regardless of whether its icon is present.
                val inset = if (hasIcon) dp(30) else 0
                setPaddingRelative(inset, 0, inset, 0)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                isClickable = false
                isFocusable = false
            }, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
            setOnClickListener {
                if (!finished && selected == null && item.isEnabled && item.isVisible) {
                    selected = item
                    dialog.dismiss()
                }
            }
        }
        if (capsules) {
            val (moduleActions, pluginActions) = actions.partition(SingleMessageMenuAggregateApi::isModuleAction)
            val sections = listOf(Triple("模块功能", moduleActions, moduleCard), Triple("插件功能", pluginActions, pluginCard))
                .filter { it.second.isNotEmpty() }
            sections.forEachIndexed { sectionIndex, (title, items, color) ->
                if (sectionIndex > 0) {
                    list.addView(View(activity).apply { setBackgroundColor(divider) },
                        LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(18); bottomMargin = dp(14) })
                }
                list.addView(TextView(activity).apply {
                    text = "$title · ${items.size}"
                    textSize = 13f
                    setTextColor(ink)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setPaddingRelative(dp(4), 0, dp(4), dp(10))
                    if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
                })
                items.chunked(2).forEachIndexed { rowIndex, pair ->
                    val row = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    pair.forEachIndexed { columnIndex, item ->
                        // WRAP_CONTENT avoids MATCH_PARENT + an empty odd-column spacer
                        // collapsing the row during LinearLayout's weighted height pass.
                        row.addView(capsule(item, color), LinearLayout.LayoutParams(0, -2, 1f).apply {
                            if (columnIndex > 0) marginStart = dp(8)
                        })
                    }
                    // An odd final item keeps the same half-width as every other capsule.
                    if (pair.size == 1) row.addView(View(activity), LinearLayout.LayoutParams(0, 0, 1f).apply { marginStart = dp(8) })
                    list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { if (rowIndex > 0) topMargin = dp(8) })
                }
            }
        } else actions.forEachIndexed { index, item ->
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
            setTextColor(if (capsules) ink else accent)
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
        if (capsules) dialog.window?.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT)
        return AutoCloseable {
            // A queued onDismiss can still run after the row has been recycled.
            finished = true
            dialog.setOnDismissListener(null)
            dialog.dismiss()
        }
    }

    private fun capsuleIcon(item: MenuItem, resources: Resources, size: Int): Drawable? {
        var snapshot: Bitmap? = null
        return try {
            val original = item.icon ?: return null
            val cloned = runCatching {
                original.constantState?.newDrawable(resources)
                    ?.takeIf { it !== original }?.mutate()?.takeIf { it !== original }
            }.onFailure { HLog.e("[Hchat:MessageMenuAggregate] 克隆菜单图标失败，尝试绘制快照", it) }.getOrNull()
            if (cloned != null) return cloned

            // Self-drawn module/script icons may have no ConstantState. Rasterize their
            // current appearance without assigning a tint, alpha or callback to the source.
            val previousBounds = Rect(original.bounds)
            val bitmap = Bitmap.createBitmap(size.coerceAtLeast(1), size.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                .also { snapshot = it }
            try {
                original.setBounds(0, 0, bitmap.width, bitmap.height)
                original.draw(Canvas(bitmap))
            } finally {
                original.bounds = previousBounds
            }
            BitmapDrawable(resources, bitmap)
        } catch (error: Throwable) {
            snapshot?.recycle()
            HLog.e("[Hchat:MessageMenuAggregate] 绘制菜单图标快照失败，保留文字操作", error)
            null
        }
    }
}
