package t.mma.hooks.items.homesidepanel.original

import android.content.Context
import android.content.SharedPreferences
import java.nio.file.Path
import t.mma.hooks.items.homesidepanel.HomeSidePanelSettings
import t.mma.preferences.HchatStorage

object HomeSidePanelPreferenceKeys {
    const val SHOW_TOOLBAR_PROFILE = HomeSidePanelSettings.KEY_SHOW_PROFILE
    const val HIDE_WECHAT_TITLE = HomeSidePanelSettings.KEY_HIDE_TITLE
    const val LAYOUT = "home_side_panel_layout"
    const val CARD_WEATHER_CACHE_PREFIX = "home_side_panel_card_weather_cache_"
    const val CARD_HITOKOTO_CACHE_PREFIX = "home_side_panel_card_hitokoto_cache_"
}

/** Same backup-managed preference name and image directory as the previous HChat panel. */
object HomeSidePanelPreferences {
    private var boundPreferences: SharedPreferences? = null
    private var boundImageRoot: Path? = null

    @Synchronized
    fun install(context: Context) {
        val app = context.applicationContext ?: context
        boundPreferences = HomeSidePanelSettings.preferences(app)
        boundImageRoot = HchatStorage.storageDir(app).toPath().resolve("side_panel").resolve("panel_1970")
    }

    internal val preferences: SharedPreferences
        get() = checkNotNull(boundPreferences) { "Install the side-panel host before loading its preferences" }

    val imageRoot: Path
        get() = checkNotNull(boundImageRoot) { "Install the side-panel host before loading image assets" }

    var showToolbarProfile: Boolean
        get() = preferences.getBoolean(HomeSidePanelPreferenceKeys.SHOW_TOOLBAR_PROFILE, true)
        set(value) { preferences.edit().putBoolean(HomeSidePanelPreferenceKeys.SHOW_TOOLBAR_PROFILE, value).apply() }

    var hideWeChatTitle: Boolean
        get() = preferences.getBoolean(HomeSidePanelPreferenceKeys.HIDE_WECHAT_TITLE, false)
        set(value) { preferences.edit().putBoolean(HomeSidePanelPreferenceKeys.HIDE_WECHAT_TITLE, value).apply() }

    var layoutRaw: String?
        get() = preferences.getString(HomeSidePanelPreferenceKeys.LAYOUT, null)
        set(value) {
            val previous = preferences.getString(HomeSidePanelPreferenceKeys.LAYOUT, null)
            if (!preferences.edit().putString(HomeSidePanelPreferenceKeys.LAYOUT, value).commit()) {
                // SharedPreferences can update memory before reporting a disk-commit failure.
                preferences.edit().putString(HomeSidePanelPreferenceKeys.LAYOUT, previous).commit()
                error("Failed to persist the side-panel layout")
            }
        }
}
