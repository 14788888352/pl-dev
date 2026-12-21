// Adapted from WeKit e09e52aa (1970), GPL-3.0.
package t.mma.hooks.items.custombottombar
import android.content.SharedPreferences

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.vector.ImageVector

// WeChat's logical tab indices; MainTabUI, its fragment cache and the native tab tags all use them.
const val TAB_HOME = 0
const val TAB_CONTACTS = 1
const val TAB_DISCOVER = 2
const val TAB_ME = 3

enum class NavBarStyle(val label: String) {
    NATIVE("微信原生"),
    DOCKED("贴底"),
    FLOATING("悬浮"),
    LIQUID_GLASS("液态玻璃"),
    HIDDEN("隐藏");

    val isFloating: Boolean get() = this == FLOATING || this == LIQUID_GLASS

    /** Drawn by WeKit's Compose bar rather than WeChat's own tab views. */
    val usesComposeBar: Boolean get() = isFloating || this == DOCKED
}

enum class NavIconStyle(val label: String) {
    NATIVE("微信原生"),
    MATERIAL("Material Symbols"),
}

enum class NavLabelMode(val label: String) {
    ICON_AND_TEXT("图标+文本"),
    ICON("图标"),
    TEXT("文本");

    val showsIcon: Boolean get() = this != TEXT
    val showsText: Boolean get() = this != ICON
}

data class NavTab(
    val index: Int,
    val outlined: ImageVector,
    val filled: ImageVector,
    val label: String,
) {
    // WeChat never shows a meaningful badge on the Me tab, so it has no badge toggle.
    val supportsBadge: Boolean get() = index != TAB_ME
}

val NAV_TABS = listOf(
    NavTab(TAB_HOME, NavSymbols.Home, NavSymbols.FilledHome, "主页"),
    NavTab(TAB_CONTACTS, NavSymbols.Contacts, NavSymbols.FilledContacts, "通讯录"),
    NavTab(TAB_DISCOVER, NavSymbols.Explore, NavSymbols.FilledExplore, "发现"),
    NavTab(TAB_ME, NavSymbols.Person, NavSymbols.FilledPerson, "我"),
)

fun navTab(index: Int): NavTab = NAV_TABS[index]

@Immutable
data class NavBarConfig(
    val style: NavBarStyle,
    val iconStyle: NavIconStyle,
    val labelMode: NavLabelMode,
    /** All four logical tabs, in display order. */
    val order: List<Int>,
    val enabledTabs: Set<Int>,
    val badgeTabs: Set<Int>,
    val autoHide: Boolean,
    val blurRadius: Int,
    val gravityHighlight: Boolean,
    val scalePercent: Int,
    val animatePageChange: Boolean,
) {
    val visibleTabs: List<Int> get() = order.filter { it in enabledTabs }

    fun showsBadge(tab: Int): Boolean = navTab(tab).supportsBadge && tab in badgeTabs

    fun normalized(): NavBarConfig {
        val validOrder = order.filter { it in NAV_TABS.indices }.distinct().toMutableList()
        NAV_TABS.forEach { if (it.index !in validOrder) validOrder += it.index }
        val validEnabled = enabledTabs.filterTo(linkedSetOf()) { it in NAV_TABS.indices }
        return copy(
            order = validOrder,
            enabledTabs = validEnabled.ifEmpty { NAV_TABS.mapTo(linkedSetOf(), NavTab::index) },
            badgeTabs = badgeTabs.filterTo(linkedSetOf()) { it in NAV_TABS.indices },
            blurRadius = blurRadius.coerceIn(NavBarPrefs.MIN_BLUR_RADIUS, NavBarPrefs.MAX_BLUR_RADIUS),
            scalePercent = scalePercent.coerceIn(NavBarPrefs.MIN_BAR_SCALE, NavBarPrefs.MAX_BAR_SCALE),
        )
    }
}

object NavBarPrefs {

    const val MIN_BLUR_RADIUS = 0
    const val MAX_BLUR_RADIUS = 40
    const val MIN_BAR_SCALE = 50
    const val MAX_BAR_SCALE = 150
    const val BAR_SCALE_STEP = 5

    private const val KEY_STYLE = "nav_bar_style"
    private const val KEY_ICON_STYLE = "nav_bar_icon_style"
    private const val KEY_LABEL_MODE = "nav_bar_label_mode"
    private const val KEY_BADGE_TABS = "nav_bar_badge_tabs"
    private const val KEY_AUTO_HIDE = "nav_bar_auto_hide_on_scroll"
    private const val KEY_BLUR_RADIUS = "nav_bar_blur_radius"
    private const val KEY_GRAVITY_HIGHLIGHT = "nav_bar_dynamic_gravity_highlight"
    private const val KEY_SCALE = "nav_bar_scale"
    private const val KEY_ANIMATE_PAGE_CHANGE = "nav_bar_animate_page_change"
    private const val KEY_TAB_ORDER = "nav_bar_tab_order"
    private const val KEY_ENABLED_TABS = "nav_bar_enabled_tabs"

    fun enabled(custom: SharedPreferences, floating: SharedPreferences): Boolean =
        custom.getBoolean(CustomBottomBarSettings.KEY_ENABLE, false) ||
            floating.getBoolean(FloatingBottomBarSettings.KEY_ENABLE, false)

    fun load(custom: SharedPreferences, floating: SharedPreferences): NavBarConfig {
        val legacyNative = custom.getBoolean(CustomBottomBarSettings.KEY_ENABLE, false)
        val legacyFloating = floating.getBoolean(FloatingBottomBarSettings.KEY_ENABLE, false)
        val style = when {
            legacyNative && custom.getBoolean(CustomBottomBarSettings.KEY_HIDE_BAR, false) -> NavBarStyle.HIDDEN
            legacyNative -> NavBarStyle.NATIVE
            legacyFloating && !floating.getBoolean(FloatingBottomBarSettings.KEY_GLASS, true) -> NavBarStyle.FLOATING
            else -> NavBarStyle.LIQUID_GLASS
        }
        val hideText = if (legacyNative) custom.getBoolean(CustomBottomBarSettings.KEY_HIDE_TITLES, false)
            else floating.getBoolean(FloatingBottomBarSettings.KEY_HIDE_LABELS, false)
        val badges = if (legacyFloating && !floating.getBoolean(FloatingBottomBarSettings.KEY_SHOW_BADGES, true))
            emptySet() else defaultBadgeTabs()
        val labels = if (hideText) NavLabelMode.ICON else NavLabelMode.ICON_AND_TEXT
        return NavBarConfig(
            style = NavBarStyle.entries.firstOrNull { it.name == custom.getString(KEY_STYLE, null) } ?: style,
            iconStyle = NavIconStyle.entries.firstOrNull { it.name == custom.getString(KEY_ICON_STYLE, null) } ?: NavIconStyle.NATIVE,
            labelMode = NavLabelMode.entries.firstOrNull { it.name == custom.getString(KEY_LABEL_MODE, null) } ?: labels,
            order = custom.getString(KEY_TAB_ORDER, "").orEmpty().split(",").mapNotNull(String::toIntOrNull),
            enabledTabs = (custom.getStringSet(KEY_ENABLED_TABS, null) ?: allTabs()).mapNotNullTo(linkedSetOf(), String::toIntOrNull),
            badgeTabs = (custom.getStringSet(KEY_BADGE_TABS, null) ?: badges).mapNotNullTo(linkedSetOf(), String::toIntOrNull),
            autoHide = custom.getBoolean(KEY_AUTO_HIDE, false),
            blurRadius = custom.getInt(KEY_BLUR_RADIUS, floating.getInt(FloatingBottomBarSettings.KEY_BLUR_RADIUS, 8)),
            gravityHighlight = custom.getBoolean(KEY_GRAVITY_HIGHLIGHT, false),
            scalePercent = custom.getInt(KEY_SCALE, 100),
            animatePageChange = custom.getBoolean(KEY_ANIMATE_PAGE_CHANGE, true),
        ).normalized()
    }

    fun save(custom: SharedPreferences, config: NavBarConfig) {
        custom.edit()
            .putString(KEY_STYLE, config.style.name)
            .putString(KEY_ICON_STYLE, config.iconStyle.name)
            .putString(KEY_LABEL_MODE, config.labelMode.name)
            .putString(KEY_TAB_ORDER, config.order.joinToString(","))
            .putStringSet(KEY_ENABLED_TABS, config.enabledTabs.mapTo(linkedSetOf(), Int::toString))
            .putStringSet(KEY_BADGE_TABS, config.badgeTabs.mapTo(linkedSetOf(), Int::toString))
            .putBoolean(KEY_AUTO_HIDE, config.autoHide)
            .putInt(KEY_BLUR_RADIUS, config.blurRadius)
            .putBoolean(KEY_GRAVITY_HIGHLIGHT, config.gravityHighlight)
            .putInt(KEY_SCALE, config.scalePercent)
            .putBoolean(KEY_ANIMATE_PAGE_CHANGE, config.animatePageChange)
            .apply()
    }

    private fun allTabs(): Set<String> = NAV_TABS.mapTo(linkedSetOf()) { it.index.toString() }

    private fun defaultBadgeTabs(): Set<String> =
        NAV_TABS.filter(NavTab::supportsBadge).mapTo(linkedSetOf()) { it.index.toString() }
}
