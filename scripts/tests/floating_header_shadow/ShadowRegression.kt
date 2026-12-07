package t.mma.hooks.items.floatingchat

import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PorterDuff
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider

private fun outline(view: View): Outline = Outline().also { view.outlineProvider!!.getOutline(view, it) }
private class Preferences : SharedPreferences {
    val values = linkedMapOf<String, Any>()
    val listeners = linkedSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()
    override fun getInt(key: String, fallback: Int) = values[key] as? Int ?: fallback
    override fun getBoolean(key: String, fallback: Boolean) = values[key] as? Boolean ?: fallback
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) { listeners.add(listener) }
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) { listeners.remove(listener) }
    fun put(key: String, value: Any) { values[key] = value; signal(key) }
    fun signal(key: String?) { listeners.toList().forEach { it.onSharedPreferenceChanged(this, key) } }
}

fun main() {
    val shadow = FloatingChatHeaderShadow
    check(shadow.DEFAULT_STRENGTH == 50)
    for ((value, expected) in listOf(Int.MIN_VALUE to 0, -1 to 0, 0 to 0, 50 to 50, 100 to 100, 101 to 100, Int.MAX_VALUE to 100)) {
        check(shadow.normalize(value) == expected)
    }
    println("PASS: production strength normalization: Int boundaries, 0/50/100 and default 50")

    for (sdk in listOf(21, 27, 28, 37)) {
        Build.VERSION.SDK_INT = sdk
        val view = View()
        val originalProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) { outline.alpha = .25f }
        }
        view.elevation = 3.25f
        view.outlineProvider = originalProvider
        view.clipToOutline = false
        if (sdk >= 28) {
            view.outlineAmbientShadowColor = 0x11223344
            view.outlineSpotShadowColor = 0x55667788
        }
        shadow.apply(view, 50, 24f)
        val cachedProvider = view.outlineProvider
        check(view.elevation == 8f && view.clipToOutline)
        check(outline(view).alpha == .5f && outline(view).radius == 24f)
        check(outline(view).right == 48 && outline(view).bottom == 48)
        if (sdk >= 28) check(view.outlineAmbientShadowColor == Color.BLACK && view.outlineSpotShadowColor == Color.BLACK)
        else check(view.colorReads == 0)
        val writes = view.writes
        val invalidations = view.invalidations
        repeat(1000) { shadow.apply(view, 50, 24f) }
        check(view.outlineProvider === cachedProvider)
        check(view.writes == writes && view.invalidations == invalidations && view.layoutRequests == 0)
        shadow.apply(view, 100, 24f)
        check(view.elevation == 16f && outline(view).alpha == 1f)
        check(view.outlineProvider === cachedProvider)
        shadow.apply(view, 0, 24f)
        check(view.elevation == 0f && outline(view).alpha == 0f)
        shadow.apply(view, -999, 24f, clipToOutline = false)
        check(!view.clipToOutline && view.elevation == 0f)
        view.width = 120; view.height = 0
        val beforeResize = view.invalidations
        shadow.apply(view, 50, 60f)
        check(view.invalidations == beforeResize + 1)
        check(outline(view).right == 120 && outline(view).bottom == 1 && outline(view).radius == 60f)
        shadow.restore(view)
        check(view.elevation == 3.25f && view.outlineProvider === originalProvider && !view.clipToOutline)
        if (sdk >= 28) check(view.outlineAmbientShadowColor == 0x11223344 && view.outlineSpotShadowColor == 0x55667788)
        val restoredWrites = view.writes
        shadow.restore(view)
        check(view.writes == restoredWrites)
    }
    println("PASS: production hardware shadow API21/27/28/37: strength changes, zero, geometry, provider identity, 1000 stable passes, complete restore")

    Build.VERSION.SDK_INT = 37
    val owner = View()
    val row = ViewGroup()
    val header = ViewGroup()
    val externalParent = ViewGroup()
    shadow.allowOverflow(owner, row, 0)
    shadow.allowOverflow(owner, header, 0)
    shadow.allowOverflow(owner, externalParent, 0)
    check(row.writes == 0 && header.writes == 0 && externalParent.writes == 0)
    check(row.clipChildren && row.clipToPadding && header.clipChildren && externalParent.clipChildren)
    shadow.allowOverflow(owner, row, 50)
    shadow.allowOverflow(owner, header, 50)
    shadow.allowOverflow(owner, externalParent, 50)
    val parentWrites = externalParent.writes
    repeat(1000) { shadow.allowOverflow(owner, externalParent, 50) }
    check(externalParent.writes == parentWrites)
    shadow.allowOverflow(owner, externalParent, 0)
    check(row.clipChildren && row.clipToPadding && header.clipChildren && header.clipToPadding)
    check(externalParent.clipChildren && externalParent.clipToPadding)
    val zeroWrites = externalParent.writes
    repeat(1000) { shadow.allowOverflow(owner, externalParent, 0) }
    check(externalParent.writes == zeroWrites)
    println("PASS: strength0 first use leaves external clipping untouched; positive-to-zero releases row/header/parent; stable overflow writes=0")

    val secondOwner = View()
    externalParent.clipChildren = false
    externalParent.clipToPadding = true
    shadow.allowOverflow(owner, externalParent, 50)
    shadow.allowOverflow(secondOwner, externalParent, 100)
    shadow.releaseOverflow(owner)
    check(!externalParent.clipChildren && !externalParent.clipToPadding)
    shadow.releaseOverflow(secondOwner)
    check(!externalParent.clipChildren && externalParent.clipToPadding)
    val beforeSecondRelease = externalParent.writes
    shadow.releaseOverflow(secondOwner)
    check(externalParent.writes == beforeSecondRelease)
    println("PASS: shared parent two-owner clipping restores once after final owner, including originally unclipped parent")

    val card = View()
    card.context.resources.configuration.uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES
    val originalBackground = Drawable()
    val originalTint = android.content.res.ColorStateList(123)
    card.background = originalBackground; card.backgroundTintList = originalTint
    card.backgroundTintMode = PorterDuff.Mode.SRC_IN
    FloatingChatCardVisuals.apply(card, 24)
    val shape = card.background as GradientDrawable
    check(shape.strokeWidth == 2 && shape.strokeColor == 0x24FFFFFF)
    check(card.backgroundTintList == null && card.backgroundTintMode == null)
    // Only legacy header opts into borderless; all other callers retain their original dark outline.
    FloatingChatCardVisuals.apply(card, 24, borderless = true)
    check(card.background === shape && shape.strokeWidth == 0 && shape.strokeColor == 0)
    val shapeWrites = shape.writes; val cardWrites = card.writes
    repeat(1000) { FloatingChatCardVisuals.apply(card, 24, borderless = true) }
    check(shape.writes == shapeWrites && card.writes == cardWrites && card.layoutRequests == 0)
    FloatingChatCardVisuals.apply(card, 24)
    check(shape.strokeWidth == 2)
    card.context.resources.configuration.uiMode = 0
    FloatingChatCardVisuals.apply(card, 24, borderless = true)
    check(shape.strokeWidth == 0)
    FloatingChatCardVisuals.restore(card)
    check(card.background === originalBackground && card.backgroundTintList === originalTint && card.backgroundTintMode == PorterDuff.Mode.SRC_IN)
    check(!FloatingChatCardVisuals.contains(card))
    println("PASS: production CardVisuals preserves other-card dark stroke; legacy-only borderless, theme/flag transitions, 1000 stable passes, background/tint restore")

    val prefs = Preferences()
    val runtime = RuntimeConfigHarness(prefs)
    check(runtime.strength() == 50 && runtime.refreshes == 0 && prefs.listeners.size == 1)
    prefs.put(FloatingChatHeaderShadow.KEY, 101)
    check(runtime.strength() == 50 && runtime.refreshes == 0)
    runtime.drain()
    check(runtime.strength() == 100 && runtime.refreshes == 1)
    prefs.put(FloatingChatHeaderShadow.KEY, -5); runtime.drain()
    check(runtime.strength() == 0 && runtime.refreshes == 2)
    prefs.put("unrelated", 1); runtime.drain()
    check(runtime.refreshes == 2)
    prefs.values.clear(); prefs.signal(null); runtime.drain()
    check(runtime.strength() == 50 && runtime.refreshes == 3)
    prefs.put("floating_chat_header_transparency", 80); runtime.drain()
    check(runtime.transparency() == 80 && runtime.refreshes == 4)
    prefs.put(FloatingChatHeaderShadow.KEY, 75)
    runtime.close(); runtime.drain()
    check(prefs.listeners.isEmpty() && runtime.strength() == 50 && runtime.refreshes == 4)
    prefs.put(FloatingChatHeaderShadow.KEY, 100); runtime.drain()
    check(runtime.refreshes == 4)
    println("PASS: exact production preference listener: default, normalization, main-handler refresh, unrelated keys, backup clear/null event and close cleanup")
}
