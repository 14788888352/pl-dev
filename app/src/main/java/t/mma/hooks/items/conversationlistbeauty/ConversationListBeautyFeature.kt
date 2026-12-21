/*
 * Adapted from Ujhhgtg/WeKit features/items/beautify/BeautifyConversationList.kt,
 * e09e52aabbfbf8370c1b149371821c76258c6c5d. GPL-3.0; see
 * docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
 */
package t.mma.hooks.items.conversationlistbeauty

import android.content.ComponentCallbacks
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import java.lang.reflect.Field
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.ui.WeChatLifecycleApi
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.items.conversationlistbeauty.ConversationListBeautySettings as Settings
import t.mma.hooks.items.groupbar.ConversationGrouping
import t.mma.hooks.items.monetengine.MonetSurfaces
import t.mma.hooks.items.monetengine.SurfaceColors
import t.mma.preferences.HchatStorage
import t.mma.utils.HLog
import t.mma.utils.KavaReflector as Reflect

class ConversationListBeautyFeature : BaseFeature() {
    override fun featureId() = Settings.ID
    override fun name() = "美化对话列表"
    override fun isEnabled(context: FeatureContext) = true

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(ConversationListBeautySettingsProvider())
    }

    override fun onFeatureInstall(context: FeatureContext) {
        val version = WeChatApis.version()?.current()
        val name = version?.versionName.orEmpty()
        val code = version?.versionCode ?: 0L
        val profile = ConversationListBeautyHostProfile.from(name, code, context.hostClassLoader())
        if (profile == null) {
            HLog.w("$TAG $name/$code 未核验的会话列表，保留微信原生样式")
            return
        }
        val runtime = ConversationListBeautyRuntime(context.hostContext(), "$name/$code")
        trackResource { runtime.close() }
        runtime.start(profile)
    }
}

private const val TAG = "[Hchat:ConversationListBeauty]"

private class ConversationListBeautyRuntime(host: Context, private val version: String) : ComponentCallbacks {
    private val app = host.applicationContext ?: host
    private val prefs = HchatStorage.preferences(host, Settings.PREFS_NAME)
    private val main = Handler(Looper.getMainLooper())
    private val failures = ConcurrentHashMap.newKeySet<String>()
    private val appearance = ConversationListAppearance(Settings.read(prefs), ::report, ::emptyFooters)
    private val bindings = ConversationListBindings(main, appearance, ::report)
    private val palette = SnapshotStateObserver { notify -> main.post { if (!closed) notify() } }
    private val paletteChanged: (Any) -> Unit = { requestRefresh() }
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> requestRefresh() }
    private var lifecycle: WeChatLifecycleApi.Subscription? = null
    @Volatile private var closed = false

    private fun report(stage: String, error: Throwable) {
        if (failures.add(stage)) HLog.e("$TAG $version $stage: ${error.message}", error)
    }

    private fun emptyFooters(container: ViewGroup): List<ViewGroup> = bindings.emptyFooters(container)

    fun start(profile: ConversationListBeautyHostProfile) {
        appearance.flagField = runCatching { profile.flag() }
            .onFailure { report("field_flag:J", it) }.getOrNull()
        appearance.unreadField = runCatching { profile.unread() }
            .onFailure { report("field_unReadCount:I", it) }.getOrNull()
        bindings.install(profile)
        prefs.registerOnSharedPreferenceChangeListener(listener)
        app.registerComponentCallbacks(this)
        lifecycle = WeChatApis.lifecycle()?.subscribe { event ->
            if (event.isResume() && appearance.options.enabled) requestRefresh()
        }
        main.post {
            if (!closed) {
                palette.start()
                observePalette()
                if (Settings.read(prefs) != appearance.options) requestRefresh()
            }
        }
    }

    private fun observePalette() {
        // Both day/night colors share one published state. Observe only successful palette swaps.
        palette.observeReads(this, paletteChanged) { MonetSurfaces.current(false) }
    }

    private val refresh = Runnable {
        if (closed) return@Runnable
        runCatching {
            val old = appearance.options
            appearance.options = Settings.read(prefs)
            observePalette()
            if (!old.enabled && !appearance.options.enabled) return@Runnable
            appearance.restoreAll()
            bindings.refresh()
        }.onFailure { report("refresh", it) }
    }

    private fun requestRefresh() {
        if (closed) return
        main.removeCallbacks(refresh)
        main.post(refresh)
    }

    override fun onConfigurationChanged(newConfig: Configuration) = requestRefresh()
    override fun onLowMemory() = Unit

    fun close() {
        if (closed) return
        closed = true
        bindings.close()
        main.removeCallbacksAndMessages(null)
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
        runCatching { lifecycle?.unsubscribe() }.onFailure { report("unsubscribe", it) }
        runCatching { app.unregisterComponentCallbacks(this) }.onFailure { report("configuration", it) }
        fun restore() {
            palette.stop()
            palette.clear()
            appearance.restoreAll()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) restore() else main.post { restore() }
    }
}

internal class ConversationListAppearance(
    @Volatile var options: Settings.Options,
    private val report: (String, Throwable) -> Unit,
    private val emptyFooters: (ViewGroup) -> List<ViewGroup>,
) {
    var flagField: Field? = null
    var unreadField: Field? = null
    private val decorations = WeakHashMap<View, ConversationDecoration>()
    private val islands = WeakHashMap<View, IslandBackground>()
    private val footers = WeakHashMap<ViewGroup, Int>()
    private val dividers = WeakHashMap<ListView, ConversationListDivider>()

    fun gap(row: View) = decorations[row]?.gap ?: 0

    fun restore(row: View) {
        val decoration = decorations.remove(row) ?: return
        runCatching { decoration.restore() }.onFailure { report("restore ${row.javaClass.name}", it) }
    }

    fun restoreAll() {
        for (row in decorations.keys.toList()) restore(row)
        for ((list, divider) in dividers.toMap()) {
            runCatching { divider.restore(list) }.onFailure { report("restore ListView.divider", it) }
        }
        dividers.clear()
        footers.clear()
        islands.clear()
    }

    fun bind(
        row: View, container: ViewGroup, adapter: Any, raw: Int,
        count: () -> Int, itemAt: (Int) -> Any?,
    ) {
        restore(row)
        val settings = options
        if (!settings.enabled || (!settings.suppressNativeDividers && !settings.highlightUnread)) return
        val snapshot = ConversationGrouping.adapterPositionSnapshot(adapter, raw)
        val flag = flagField
        val shape = if (settings.islands && flag != null) {
            ConversationIsland.resolve(raw, snapshot, count, itemAt) { model ->
                checkNotNull(Reflect.readField(flag, model) as? Long) { "read $flag" }
            } ?: return
        } else null
        val unread = settings.highlightUnread && unreadField != null &&
            isUnread(shape?.conversation ?: itemAt(snapshot?.currentRawPosition ?: raw))
        val suppress = settings.suppressNativeDividers && (shape != null || settings.hideDividers)
        if (shape == null && !suppress && !unread) return
        val state = ConversationDecoration(row, report)
        decorations[row] = state
        try {
            if (suppress) {
                state.hideDivider(row)
                if (container is ListView) {
                    dividers.getOrPut(container) { ConversationListDivider(container) }.hide(container)
                }
            }
            if (shape == null && !unread) return
            val night = row.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES
            val monet = MonetSurfaces.current(night)
            if (shape == null) {
                val accent = monet?.primary?.and(0x00ffffff) ?: 0x3CB371
                val highlight = ColorDrawable(accent or if (night) 0x24000000 else 0x14000000)
                state.paint(row, LayerDrawable(arrayOf(row.background ?: ColorDrawable(), highlight)))
                return
            }
            val island = islands.getOrPut(row) { IslandBackground(row.resources.displayMetrics.density) }
            island.update(night, monet, shape, unread, settings.hideDividers)
            state.paint(row, island.drawable, island.horizontalInset, if (shape.gapBefore) island.gap else 0)
            if (row is ViewGroup) {
                fun clear(child: View?) {
                    if (child?.background != null) state.paint(child, ColorDrawable(Color.TRANSPARENT))
                }
                for (index in 0 until row.childCount) clear(row.getChildAt(index))
                clear((row.getChildAt(1) as? ViewGroup)?.getChildAt(1))
            }
            paintFooters(container, island.page.color)
        } catch (error: Throwable) {
            restore(row)
            throw error
        }
    }

    private fun isUnread(conversation: Any?): Boolean {
        if (conversation == null) return false
        val count = Reflect.readField(unreadField, conversation) as? Int
        if (count == null) report("read field_unReadCount:I", IllegalStateException("$unreadField"))
        return count != null && count > 0
    }

    private fun paintFooters(container: ViewGroup, color: Int) {
        if (footers[container] == color) return
        runCatching {
            val candidates = emptyFooters(container)
            if (candidates.isEmpty()) return
            for (footer in candidates) {
                restore(footer)
                val state = ConversationDecoration(footer, report)
                decorations[footer] = state
                // Wrapping prevents setBackgroundColor from mutating our ColorDrawable in place.
                state.paint(footer, LayerDrawable(arrayOf(ColorDrawable(color))))
                state.paint(footer.getChildAt(0), LayerDrawable(arrayOf(ColorDrawable(color))))
            }
            footers[container] = color
        }.onFailure { report("emptyFooters ${container.javaClass.name}", it) }
    }

    private class IslandBackground(private val density: Float) {
        private fun dp(value: Int) = (value * density).toInt()
        private val surface = GradientDrawable()
        private val mask = GradientDrawable().apply { setColor(Color.WHITE) }
        private val divider = ColorDrawable()
        val page = ColorDrawable()
        private val radius = dp(20).toFloat()
        val horizontalInset = dp(12)
        val gap = dp(8)
        private var hasGap = false
        private val layers = LayerDrawable(arrayOf(surface, divider)).apply {
            setLayerHeight(1, 1)
            setLayerGravity(1, Gravity.BOTTOM or Gravity.FILL_HORIZONTAL)
            setLayerInsetRelative(1, dp(76), 0, 0, 0)
        }
        private val ripple = RippleDrawable(ColorStateList.valueOf(0), layers, mask)
        private fun inset(top: Int) = InsetDrawable(ripple, horizontalInset, top, horizontalInset, 0)
        val drawable = LayerDrawable(arrayOf(page, inset(0)))

        fun update(night: Boolean, monet: SurfaceColors?, shape: ConversationIsland, unread: Boolean, hide: Boolean) {
            if (hasGap != shape.gapBefore) {
                drawable.setDrawable(1, inset(if (shape.gapBefore) gap else 0))
                hasGap = shape.gapBefore
            }
            val top = if (shape.first) radius else 0f
            val bottom = if (shape.last) radius else 0f
            val corners = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)
            surface.cornerRadii = corners
            mask.cornerRadii = corners
            page.color = monet?.page ?: if (night) 0xFF101012.toInt() else 0xFFF0F0F3.toInt()
            surface.setColor(when {
                unread && monet != null -> monet.primaryContainer
                unread && night -> 0xFF20372C.toInt()
                unread -> 0xFFECF6EF.toInt()
                monet != null -> monet.surface
                night -> 0xFF1C1C1E.toInt()
                else -> Color.WHITE
            })
            divider.color = when {
                shape.last || hide -> Color.TRANSPARENT
                monet != null -> monet.divider
                night -> 0xFF303033.toInt()
                else -> 0xFFEDEDEF.toInt()
            }
            ripple.setColor(ColorStateList.valueOf(if (night) 0x20FFFFFF else 0x14000000))
        }
    }
}
