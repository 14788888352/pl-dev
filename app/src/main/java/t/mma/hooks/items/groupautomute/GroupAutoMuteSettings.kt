package t.mma.hooks.items.groupautomute

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import t.mma.preferences.HchatStorage

/** User configuration and the per-account baseline used by group auto mute. */
object GroupAutoMuteSettings {
    const val PREFS_NAME = "Hchat_group_auto_mute_config"
    const val RUNTIME_PREFS_NAME = "Hchat_group_auto_mute_runtime"
    const val KEY_ENABLE = "enable"
    const val KEY_ACCOUNT = "account"
    const val KEY_BASELINE_GROUPS = "baseline_groups"
    const val KEY_PROCESSED_GROUPS = "processed_groups"
    const val KEY_BASELINE_READY = "baseline_ready"
    private const val KEY_LEGACY_STATE_MIGRATED = "legacy_state_migrated_v1"
    private val stateKeys = listOf(
        KEY_ACCOUNT,
        KEY_BASELINE_GROUPS,
        KEY_PROCESSED_GROUPS,
        KEY_BASELINE_READY
    )

    const val DEFAULT_ENABLE = false

    fun preferences(context: Context): SharedPreferences =
        HchatStorage.preferences(context, PREFS_NAME)

    /** Account-specific baselines are operational state and stay out of user archives. */
    fun statePreferences(context: Context): SharedPreferences {
        val state = HchatStorage.runtimePreferences(context, RUNTIME_PREFS_NAME)
        synchronized(state) {
            val config = preferences(context)
            if (!state.getBoolean(KEY_LEGACY_STATE_MIGRATED, false)) {
                val legacy = config.all
                val editor = state.edit()
                if (!state.contains(KEY_ACCOUNT)) {
                    (legacy[KEY_ACCOUNT] as? String)?.let { editor.putString(KEY_ACCOUNT, it) }
                }
                if (!state.contains(KEY_BASELINE_GROUPS)) {
                    (legacy[KEY_BASELINE_GROUPS] as? String)?.let { editor.putString(KEY_BASELINE_GROUPS, it) }
                }
                if (!state.contains(KEY_PROCESSED_GROUPS)) {
                    (legacy[KEY_PROCESSED_GROUPS] as? String)?.let { editor.putString(KEY_PROCESSED_GROUPS, it) }
                }
                if (!state.contains(KEY_BASELINE_READY)) {
                    (legacy[KEY_BASELINE_READY] as? Boolean)?.let { editor.putBoolean(KEY_BASELINE_READY, it) }
                }
                check(editor.putBoolean(KEY_LEGACY_STATE_MIGRATED, true).commit()) {
                    "群聊自动免打扰运行状态迁移失败"
                }
            }

            // Also clean stores restored from older archives after the one-time migration.
            if (stateKeys.any(config::contains)) {
                val editor = config.edit()
                stateKeys.forEach { key -> editor.remove(key) }
                check(editor.commit()) { "清理旧的群聊自动免打扰运行状态失败" }
            }
        }
        return state
    }

    fun isEnabled(context: Context): Boolean =
        preferences(context).getBoolean(KEY_ENABLE, DEFAULT_ENABLE)

    internal fun isRuntimeStateKey(key: String): Boolean = key in stateKeys

    internal fun loadIds(preferences: SharedPreferences, key: String): LinkedHashSet<String> {
        val raw = preferences.getString(key, null).orEmpty()
        if (raw.isBlank()) return linkedSetOf()
        return runCatching {
            val array = JSONArray(raw)
            LinkedHashSet<String>().apply {
                for (index in 0 until array.length()) {
                    val value = array.optString(index).trim()
                    if (value.isNotEmpty()) add(value)
                }
            }
        }.getOrElse { linkedSetOf() }
    }

    internal fun encodeIds(ids: Set<String>): String {
        val array = JSONArray()
        ids.asSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()
            .sorted()
            .forEach(array::put)
        return array.toString()
    }

    fun clearState(context: Context) {
        val state = statePreferences(context)
        val editor = state.edit()
        stateKeys.forEach { key -> editor.remove(key) }
        editor.apply()
        val config = preferences(context)
        val legacyEditor = config.edit()
        stateKeys.forEach { key -> legacyEditor.remove(key) }
        legacyEditor.apply()
    }
}
