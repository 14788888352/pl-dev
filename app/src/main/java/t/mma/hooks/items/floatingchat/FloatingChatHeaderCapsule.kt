package t.mma.hooks.items.floatingchat

import android.content.Context
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.*
import android.widget.*
import t.mma.hooks.api.core.WeChatApis
import t.mma.utils.HLog
import java.util.WeakHashMap

internal enum class FloatingChatHostProfile(
    val versionName: String,
    val versionCode: Long,
    val backIdName: String,
    val titleIdName: String,
    val suffixIdName: String,
    val menuIdName: String,
    val menuIconIdName: String,
    val settingsStringName: String,
    val settingsRawName: String,
    val iconTagIdName: String,
    val chatroomMoreRawName: String,
) {
    WX_8078("8.0.78", 3180L, "actionbar_up_indicator", "obn", "obr", "coy", "fq", "cm",
        "actionbar_setting_icon", "nwr", "actionbar_icon_dark_more"),
    WX_8080("8.0.80", 3220L, "actionbar_up_indicator", "obn", "obr", "coy", "fq", "cm",
        "actionbar_setting_icon", "nwr", "actionbar_icon_dark_more"),
    ;

    companion object {
        fun from(versionName: String, versionCode: Long): FloatingChatHostProfile? =
            entries.firstOrNull { it.versionName == versionName && it.versionCode == versionCode }
    }
}

/** Presentation only: native children keep parents, IDs and click listeners. */
internal class FloatingChatHeaderCapsule {
    private data class ChildState(val alpha: Float, val accessibility: Int)
    private class State(val row: LinearLayout, val title: TextView,
                        val back: Icon, val more: Icon, val center: LinearLayout,
                        val background: Drawable?, val baseHeight: Int, val originalHeight: Int) {
        val hidden = WeakHashMap<View, ChildState>()
        var backTarget: View? = null
        var moreTarget: View? = null
        var titleTarget: View? = null
        var backRoot: View? = null
        var moreRoot: View? = null
        var titleRoot: View? = null
        val surfaces = arrayOf<View>(back, center, more)
    }
    private val states = WeakHashMap<ViewGroup, State>()
    private val resourceIds = WeakHashMap<android.content.res.Resources, MutableMap<Triple<String, String, String>, Int>>()
    private fun resourceId(view: View, name: String, type: String): Int {
        val key = Triple(view.context.packageName, type, name)
        return resourceIds.getOrPut(view.resources) { HashMap() }.getOrPut(key) {
            view.resources.getIdentifier(name, type, key.first)
        }
    }
    // APK versionName is stable for this host process. Avoid rebuilding the full
    // runtime/patch fingerprint on every layout. Retry unavailable startup values.
    private var hostProfile: FloatingChatHostProfile? = null
    private fun hostProfile(): FloatingChatHostProfile? {
        hostProfile?.let { return it }
        val version = WeChatApis.version() ?: return null
        return FloatingChatHostProfile.from(version.versionName(), version.versionCode())?.also {
            hostProfile = it
        }
    }
    @Volatile private var closed = false

    // Capability is independent of transient native title/menu readiness.
    fun supportsHost(): Boolean = hostProfile() != null

    /** The exact 8.0.78/8.0.80 resource profile, when the host is verified. */
    fun verifiedProfile(): FloatingChatHostProfile? = hostProfile()

    // An unresolved version must wait, never install a legacy surface first.
    fun usesLegacyPresentation(): Boolean {
        val version = WeChatApis.version() ?: return false
        return FloatingChatHostProfile.from(version.versionName(), version.versionCode()) == null &&
            version.versionName().isNotBlank()
    }

    fun apply(header: ViewGroup, transparency: Int = -1, excluded: View? = null, surfaceColor: Int? = null,
              shadowStrength: Int = FloatingChatHeaderShadow.DEFAULT_STRENGTH): Boolean {
        if (closed) return false
        if (header.width <= 0 || header.height <= 0) return fail(header, shadowStrength, excluded)
        if (!supportsHost()) return fail(header, shadowStrength, excluded)
        val profile = hostProfile() ?: return fail(header, shadowStrength, excluded)
        fun named(name: String): View? {
            val id = resourceId(header, name, "id")
            return if (id == 0) null else header.findViewById<View>(id)
        }
        val nativeBack = named(profile.backIdName) ?: return fail(header, shadowStrength, excluded)
        val nativeTitle = named(profile.titleIdName) as? TextView ?: return fail(header, shadowStrength, excluded)
        val menu = named(profile.menuIdName) as? ViewGroup ?: return fail(header, shadowStrength, excluded)
        val nativeMore = findVerifiedMore(menu, header, profile) ?: return fail(header, shadowStrength, excluded)
        if (!nativeBack.isClickable || nativeBack.visibility != View.VISIBLE) return fail(header, shadowStrength, excluded)
        if (nativeTitle.text.isNullOrBlank()) return fail(header, shadowStrength, excluded)
        val state = states[header] ?: create(header).also { states[header] = it }
        if (!repairPresentation(header, state)) return false
        bindTargets(header, state, nativeBack, nativeMore, nativeTitle)
        val dark = header.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val ink = if (dark) Color.WHITE else 0xFF191D21.toInt()
        state.back.ink = ink; state.more.ink = ink; if (state.title.currentTextColor != ink) state.title.setTextColor(ink)
        val color = FloatingChatOpacity.color(surfaceColor ?: if (dark) 0xE6242424.toInt() else 0xE6F7F7F7.toInt(), transparency)
        for (surface in state.surfaces) {
            val bg = surface.background as GradientDrawable
            if (bg.color?.defaultColor != color) bg.setColor(color)
            if (bg.alpha != 255) bg.alpha = 255
        }
        applyShadows(header, state, shadowStrength)
        val rawTitle = nativeTitle.text.toString()
        // ba.xml stores the trailing count/status text separately in obr.
        val suffix = (named(profile.suffixIdName) as? TextView)?.takeIf { it.visibility == View.VISIBLE }?.text?.toString().orEmpty()
        val title = rawTitle + suffix
        if (state.title.text.toString() != title) state.title.text = title
        hideNativeChildren(header, state, excluded)

        return true
    }
    private fun applyShadows(header: ViewGroup, state: State, strength: Int) {
        FloatingChatHeaderShadow.allowOverflow(header, header, strength)
        FloatingChatHeaderShadow.allowOverflow(header, state.row, strength)
        for (surface in state.surfaces) {
            FloatingChatHeaderShadow.apply(surface, strength, (surface.background as GradientDrawable).cornerRadius)
        }
    }
    // Ownership survives native removeAllViews. Queries never resolve native trees.
    fun hasPresentation(header: ViewGroup): Boolean = !closed && states.containsKey(header)

    fun needsRecovery(header: ViewGroup): Boolean {
        if (closed) return false
        val state = states[header] ?: return false
        return header.background != null || nativeRootNeedsRecovery(state.backRoot, header) ||
            nativeRootNeedsRecovery(state.moreRoot, header) || nativeRootNeedsRecovery(state.titleRoot, header) ||
            state.row.parent !== header || state.row.visibility != View.VISIBLE ||
            state.row.alpha != 1f || state.row.layoutParams?.height != state.baseHeight ||
            (state.row.height <= 0 && !state.row.isLayoutRequested) ||
            (state.backTarget != null && !isNativeTarget(state.backTarget, header)) ||
            (state.moreTarget != null && !isNativeTarget(state.moreTarget, header)) ||
            (state.titleTarget != null && !isNativeTarget(state.titleTarget, header))
    }

    private fun bindTargets(header: ViewGroup, state: State, nativeBack: View,
                            nativeMore: View, nativeTitle: View) {
        state.backRoot = nativeRoot(nativeBack, header)
        state.moreRoot = nativeRoot(nativeMore, header)
        state.titleRoot = nativeRoot(nativeTitle, header)
        if (state.backTarget !== nativeBack) {
            state.backTarget = nativeBack
            state.back.setOnClickListener { if (isNativeTarget(nativeBack, header)) nativeBack.performClick() }
        }
        if (state.moreTarget !== nativeMore) {
            state.moreTarget = nativeMore
            state.more.setOnClickListener { if (isNativeTarget(nativeMore, header)) nativeMore.performClick() }
        }
        val titleAction = clickableAncestor(nativeTitle, header)
        if (state.titleTarget !== titleAction) {
            state.titleTarget = titleAction
            state.center.setOnClickListener { if (isNativeTarget(titleAction, header)) titleAction?.performClick() }
        }
        state.back.isClickable = true
        state.more.isClickable = true
        state.center.isClickable = titleAction != null
    }

    private fun nativeRoot(target: View, header: ViewGroup): View? {
        var current = target
        while (current.parent !== header) current = current.parent as? View ?: return null
        return current
    }

    private fun nativeRootNeedsRecovery(root: View?, header: ViewGroup): Boolean =
        root != null && root.parent === header &&
            (root.alpha != 0f || root.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)

    private fun isNativeTarget(target: View?, header: ViewGroup): Boolean {
        var current = target ?: return false
        if (!current.isEnabled || !current.isClickable || current.visibility != View.VISIBLE) return false
        while (current !== header) {
            current = current.parent as? View ?: return false
        }
        return target !== header
    }

    private fun repairPresentation(header: ViewGroup, state: State): Boolean {
        if (closed || states[header] !== state || state.baseHeight <= 0) return false
        // Move only our own row, never native children or another header's surface.
        if (state.row.parent !== header) {
            (state.row.parent as? ViewGroup)?.removeView(state.row)
            header.addView(state.row, FrameLayout.LayoutParams(-1, state.baseHeight, Gravity.TOP))
        }
        val lp = state.row.layoutParams
        if (lp.height != state.baseHeight) {
            lp.height = state.baseHeight
            state.row.layoutParams = lp
        }
        if (state.row.visibility != View.VISIBLE) state.row.visibility = View.VISIBLE
        if (state.row.alpha != 1f) state.row.alpha = 1f
        // A laid-out zero-height row with correct LP needs one new measure/layout,
        // not another LP write every frame while that pass is pending.
        if (state.row.height <= 0 && !state.row.isLayoutRequested) state.row.requestLayout()
        return true
    }

    private fun hideNativeChildren(header: ViewGroup, state: State, excluded: View?) {
        // A statistics label may have been hidden before it became the exclusion.
        excluded?.let { child ->
            state.hidden.remove(child)?.let { old ->
                child.alpha = old.alpha
                child.importantForAccessibility = old.accessibility
            }
        }
        for (i in 0 until header.childCount) {
            val child = header.getChildAt(i)
            if (child === state.row || child === excluded) continue
            state.hidden.getOrPut(child) { ChildState(child.alpha, child.importantForAccessibility) }
            if (child.alpha != 0f) child.alpha = 0f
            if (child.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) child.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        if (header.background != null) header.background = null
        val last = header.getChildAt(header.childCount - 1)
        if (last !== state.row && last !== excluded) state.row.bringToFront()
    }

    private fun fail(header: ViewGroup, shadowStrength: Int, excluded: View?): Boolean {
        // Missing native anchors are a transient rebuild, not loss of module ownership.
        val state = states[header] ?: return false
        if (!repairPresentation(header, state)) return false
        if ((state.backTarget != null || state.back.isClickable) && !isNativeTarget(state.backTarget, header)) {
            state.backTarget = null
            state.back.setOnClickListener(null)
            state.back.isClickable = false
        }
        if ((state.moreTarget != null || state.more.isClickable) && !isNativeTarget(state.moreTarget, header)) {
            state.moreTarget = null
            state.more.setOnClickListener(null)
            state.more.isClickable = false
        }
        if ((state.titleTarget != null || state.center.isClickable) && !isNativeTarget(state.titleTarget, header)) {
            state.titleTarget = null
            state.center.setOnClickListener(null)
            state.center.isClickable = false
        }
        hideNativeChildren(header, state, excluded)
        applyShadows(header, state, shadowStrength)
        return true
    }
    private fun findVerifiedMore(menu: ViewGroup, header: ViewGroup, profile: FloatingChatHostProfile): View? {
        val candidates = mutableListOf<View>()
        val fqId = resourceId(header, profile.menuIconIdName, "id")
        collectMenuActions(menu, fqId, candidates)
        val settingText = runCatching { header.context.getString(resourceId(header, profile.settingsStringName, "string")) }.getOrNull()
        val settingRaw = resourceId(header, profile.settingsRawName, "raw")
        val settingIcon by lazy(LazyThreadSafetyMode.NONE) {
            runCatching { header.context.resources.getDrawable(settingRaw, header.context.theme) }.getOrNull()
        }
        // MMActivityController writes fb.b (the menu icon resource ID) to id/nwr.
        // Drawable constantState is unreliable after WeChat wraps/tints the icon.
        val iconTagId = resourceId(header, profile.iconTagIdName, "id")
        // fg's chatroom branch registers dark_more, not actionbar_setting_icon.
        val moreRaw = resourceId(header, profile.chatroomMoreRawName, "raw")
        val verified = candidates.filter { view ->
            val title = (view.findViewById<TextView>(android.R.id.text1)?.text ?: view.contentDescription)?.toString()
            val icon = (view as? ImageView)?.drawable
                ?: view.findViewById<ImageView>(android.R.id.icon)?.drawable
            val nativeSettingTag = iconTagId != 0 && fqId != 0 && view.id == fqId &&
                view.javaClass.name == "com.tencent.mm.ui.widget.imageview.WeImageView" &&
                ((settingRaw != 0 && view.getTag(iconTagId) == settingRaw) ||
                    (moreRaw != 0 && view.getTag(iconTagId) == moreRaw))
            nativeSettingTag || (settingText != null && title == settingText) ||
                (settingRaw != 0 && icon != null && settingIcon != null && icon.constantState == settingIcon?.constantState)
        }
        if (verified.size == 1) return verified.single()

        return null
    }
    // Only the first three failed resolutions reach here; no per-frame tree logging.

    private fun create(header: ViewGroup): State {
        val ctx = header.context
        val size = minOf(dp(header, 48), header.height - dp(header, 4)).coerceAtLeast(dp(header, 32))
        fun surface() = GradientDrawable().apply { cornerRadius = size / 2f }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            // Consume gaps so invisible native children cannot receive accidental taps.
            isClickable = true
        }
        val back = Icon(ctx, false).apply { background = surface(); contentDescription = "返回" }
        val more = Icon(ctx, true).apply { background = surface(); contentDescription = "更多" }
        val center = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            background = surface(); setPadding(dp(header, 8), 0, dp(header, 8), 0)
        }
        val title = TextView(ctx).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setSingleLine(true); ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER
        }
        center.addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        row.addView(back, LinearLayout.LayoutParams(size, size))
        row.addView(center, LinearLayout.LayoutParams(0, size, 1f).apply { leftMargin = dp(header, 8); rightMargin = dp(header, 8) })
        row.addView(more, LinearLayout.LayoutParams(size, size))
        val original = header.background
        // Claim before any background setter can be intercepted by immersive mode.
        FloatingChatCardVisuals.ownPresentation(header)
        listOf(row, back, more, center).forEach(FloatingChatCardVisuals::ownPresentation)
        val baseHeight = header.height
        val originalHeight = header.layoutParams.height
        header.addView(row, FrameLayout.LayoutParams(-1, baseHeight, Gravity.TOP))
        return State(row, title, back, more, center, original, baseHeight, originalHeight)
    }
    fun titleAnchor(header: ViewGroup): TextView? = states[header]?.title

    private fun releaseSafely(action: () -> Unit) {
        try { action() } catch (error: Throwable) {
            try { HLog.e("[Hchat:悬浮标题栏] 释放胶囊资源失败", error) } catch (_: Throwable) { }
        }
    }
    fun restore(header: ViewGroup) {
        val state = states.remove(header) ?: return
        state.surfaces.forEach { view -> releaseSafely { FloatingChatHeaderShadow.restore(view) } }
        releaseSafely { FloatingChatHeaderShadow.releaseOverflow(header) }
        listOf(header, state.row, state.back, state.more, state.center).forEach { view ->
            releaseSafely { FloatingChatCardVisuals.releasePresentation(view) }
        }
        releaseSafely { (state.row.parent as? ViewGroup)?.removeView(state.row) }
        releaseSafely {
            val lp = header.layoutParams
            if (lp.height != state.originalHeight) { lp.height = state.originalHeight; header.layoutParams = lp }
        }
        releaseSafely { header.background = state.background }
        state.hidden.toMap().forEach { (view, old) ->
            releaseSafely { view.alpha = old.alpha }
            releaseSafely { view.importantForAccessibility = old.accessibility }
        }
        state.hidden.clear()
        state.backTarget = null; state.moreTarget = null; state.titleTarget = null
        state.backRoot = null; state.moreRoot = null; state.titleRoot = null
        releaseSafely { state.back.setOnClickListener(null) }
        releaseSafely { state.more.setOnClickListener(null) }
        releaseSafely { state.center.setOnClickListener(null) }
    }
    fun destroy() {
        if (closed) return
        closed = true
        states.keys.toList().forEach { header -> releaseSafely { restore(header) } }
        states.clear()
        hostProfile = null
        resourceIds.clear()
    }
    private fun collectMenuActions(view: View, fq: Int, output: MutableList<View>) {
        if (view.visibility != View.VISIBLE || !view.isEnabled) return
        // 8.0.78 has two native option-menu renderers. Runtime uses fq inside coy;
        // MMActivityController stores it in U and binds the option click/description.
        val isNativeIcon = fq != 0 && view.id == fq &&
            view.javaClass.name == "com.tencent.mm.ui.widget.imageview.WeImageView"
        val isActionMenu = view.javaClass.name == "com.tencent.mm.ui.widget.WXActionMenuView"
        if ((isNativeIcon || isActionMenu) && view.isClickable && view.hasOnClickListeners()) {
            output += view
            return
        }
        if (view is ViewGroup) for (i in 0 until view.childCount) collectMenuActions(view.getChildAt(i), fq, output)
    }
    private fun clickableAncestor(view: View, boundary: View): View? {
        var current: View? = view
        while (current != null && current !== boundary) {
            if (current.isClickable) return current
            current = current.parent as? View
        }
        return null
    }
    private fun dp(view: View, value: Int) = (value * view.resources.displayMetrics.density + 0.5f).toInt()
    private class Icon(ctx: Context, private val more: Boolean) : View(ctx) {
        var ink = Color.BLACK
            set(value) { if (field != value) { field = value; invalidate() } }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas); paint.color = ink; paint.strokeCap = Paint.Cap.ROUND
            val d = resources.displayMetrics.density; val cx = width / 2f; val cy = height / 2f
            if (more) {
                paint.style = Paint.Style.FILL
                for (i in -1..1) canvas.drawCircle(cx, cy + i * 6 * d, 1.8f * d, paint)
            } else {
                paint.style = Paint.Style.STROKE; paint.strokeWidth = 2.3f * d
                canvas.drawLine(cx + 7*d, cy, cx - 7*d, cy, paint)
                canvas.drawLine(cx - 7*d, cy, cx, cy - 7*d, paint)
                canvas.drawLine(cx - 7*d, cy, cx, cy + 7*d, paint)
            }
        }
    }
}
