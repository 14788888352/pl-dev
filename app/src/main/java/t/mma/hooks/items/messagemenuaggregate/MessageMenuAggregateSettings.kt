package t.mma.hooks.items.messagemenuaggregate

import android.content.Context
import android.content.SharedPreferences
import t.mma.preferences.HchatStorage
import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider
import t.mma.utils.HLog
import java.util.Locale

object MessageMenuAggregateSettings {
    const val ID = "message_menu_aggregate"
    const val PREFS_NAME = "Hchat_message_menu_aggregate_config"
    const val KEY_ENABLE = "message_menu_aggregate_enable"
    const val DEFAULT_ENABLE = true
    const val KEY_PANEL_COLOR = "panel_color"
    const val KEY_MODULE_CAPSULE_COLOR = "module_capsule_color"
    const val KEY_PLUGIN_CAPSULE_COLOR = "plugin_capsule_color"
    const val KEY_FOREGROUND_COLOR = "foreground_color"
    private val hexColor = Regex("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?")

    data class Appearance(
        val panel: String = "",
        val moduleCapsule: String = "",
        val pluginCapsule: String = "",
        val foreground: String = ""
    )

    fun preferences(context: Context) = HchatStorage.preferences(context, PREFS_NAME)

    fun normalizeColor(value: String): String {
        val color = value.trim()
        return if (color.matches(hexColor)) {
            color.uppercase(Locale.ROOT)
        } else ""
    }

    fun appearance(preferences: SharedPreferences) = Appearance(
        normalizeColor(preferences.getString(KEY_PANEL_COLOR, "").orEmpty()),
        normalizeColor(preferences.getString(KEY_MODULE_CAPSULE_COLOR, "").orEmpty()),
        normalizeColor(preferences.getString(KEY_PLUGIN_CAPSULE_COLOR, "").orEmpty()),
        normalizeColor(preferences.getString(KEY_FOREGROUND_COLOR, "").orEmpty())
    )

    private data class StoredColor(val key: String, val exists: Boolean, val value: String?)

    fun setAppearance(context: Context, appearance: Appearance): Boolean {
        val prefs = preferences(context)
        // FastKV is its own editor: put/remove change the readable values before commit.
        // Keep raw strings and presence, rather than the normalized appearance defaults.
        val previous = listOf(KEY_PANEL_COLOR, KEY_MODULE_CAPSULE_COLOR, KEY_PLUGIN_CAPSULE_COLOR, KEY_FOREGROUND_COLOR)
            .map { key -> StoredColor(key, prefs.contains(key), prefs.getString(key, null)) }
        return try {
            val saved = prefs.edit()
                .putString(KEY_PANEL_COLOR, normalizeColor(appearance.panel))
                .putString(KEY_MODULE_CAPSULE_COLOR, normalizeColor(appearance.moduleCapsule))
                .putString(KEY_PLUGIN_CAPSULE_COLOR, normalizeColor(appearance.pluginCapsule))
                .putString(KEY_FOREGROUND_COLOR, normalizeColor(appearance.foreground))
                .commit()
            if (!saved) restoreAppearance(prefs, previous)
            saved
        } catch (error: Throwable) {
            restoreAppearance(prefs, previous)
            throw error
        }
    }

    private fun restoreAppearance(prefs: SharedPreferences, previous: List<StoredColor>) {
        try {
            val editor = prefs.edit()
            for (stored in previous) {
                try {
                    if (stored.exists) editor.putString(stored.key, stored.value) else editor.remove(stored.key)
                } catch (error: Throwable) {
                    // A failure restoring one key must not prevent restoring the others.
                    HLog.e("[Hchat:MessageMenuAggregate] 回滚菜单外观配置失败: ${stored.key}", error)
                }
            }
            if (!editor.commit()) HLog.e("[Hchat:MessageMenuAggregate] 回滚菜单外观配置失败: commit 返回 false")
        } catch (error: Throwable) {
            HLog.e("[Hchat:MessageMenuAggregate] 回滚菜单外观配置失败", error)
        }
    }

    fun supportsAppearance(context: Context): Boolean = savesImmediately(context)

    /** UI state is updated only after the synchronous write has succeeded. */
    fun setEnabled(context: Context, enabled: Boolean): Boolean = preferences(context).edit()
        .putBoolean(KEY_ENABLE, enabled).commit()

    /** Keep the previous explicit-save interaction on other host builds. */
    fun savesImmediately(context: Context): Boolean = runCatching {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo("com.tencent.mm", 0)
        @Suppress("DEPRECATION")
        info.versionName == "8.0.80" && info.versionCode == 3220
    }.getOrDefault(false)
}

class MessageMenuAggregateSettingsProvider : SimpleFeatureSettingsProvider(
    MessageMenuAggregateSettings.ID,
    "消息长按菜单项合并展示",
    "长按消息后，点“${t.mma.hooks.api.message.SingleMessageMenuAggregateApi.GROUP_TITLE}”查看这条消息可用的模块操作",
    FeatureSettingsProvider.CATEGORY_ENHANCE,
    true
)
