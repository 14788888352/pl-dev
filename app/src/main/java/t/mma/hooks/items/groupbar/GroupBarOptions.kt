package t.mma.hooks.items.groupbar

import android.content.SharedPreferences

/** One snapshot for the settings page and the live home bar, including restored defaults. */
internal data class GroupBarOptions(
    val enabled: Boolean,
    val floating: Boolean,
    val pinned: Boolean,
    val swipe: Boolean,
    val remember: Boolean,
    val unread: Boolean,
    val official: Boolean,
) {
    companion object {
        fun read(prefs: SharedPreferences) = GroupBarOptions(
            prefs.getBoolean(GroupBarStore.ENABLE, false),
            prefs.getInt(GroupBarStore.STYLE, 0) == 1,
            prefs.getBoolean(GroupBarStore.PIN, true),
            prefs.getBoolean(GroupBarStore.SWIPE, true),
            prefs.getBoolean(GroupBarStore.REMEMBER, false),
            prefs.getBoolean(GroupBarStore.UNREAD, true),
            prefs.getBoolean(GroupBarStore.OFFICIAL, false),
        )
    }
}
