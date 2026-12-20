package t.mma.hooks.items.groupautomute

import android.content.Context
import android.content.SharedPreferences
import t.mma.preferences.HchatStorage

object GroupAutoMuteSettings {
    const val PREFS_NAME = "Hchat_group_auto_mute_config"
    const val KEY_ENABLE = "enable"
    const val DEFAULT_ENABLE = false

    fun preferences(context: Context): SharedPreferences =
        HchatStorage.preferences(context, PREFS_NAME)

    fun isEnabled(context: Context): Boolean =
        preferences(context).getBoolean(KEY_ENABLE, DEFAULT_ENABLE)

    // Older exports may still contain account-specific lists. Never import them as settings.
    private val legacyKeys = setOf(
        "account", "baseline_groups", "processed_groups", "baseline_ready", "legacy_state_migrated_v1"
    )

    internal fun isRuntimeStateKey(key: String): Boolean = key in legacyKeys

    internal fun removeLegacyState(context: Context) {
        val runtime = HchatStorage.runtimePreferences(context, "Hchat_group_auto_mute_runtime")
        for (store in listOf(preferences(context), runtime)) {
            if (legacyKeys.none(store::contains)) continue
            val editor = store.edit()
            legacyKeys.forEach { editor.remove(it) }
            editor.apply()
        }
    }
}
