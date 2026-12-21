/*
 * Adapted from Ujhhgtg/WeKit BeautifyConversationList.kt, e09e52aabbfbf8370c1b149371821c76258c6c5d.
 * GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
 */
package t.mma.hooks.items.conversationlistbeauty

import android.content.SharedPreferences

object ConversationListBeautySettings {
    const val ID = "conversation_list_beauty"
    const val PREFS_NAME = "Hchat_conversation_list_beauty_config"

    const val KEY_ENABLE = "enable"
    const val KEY_ISLAND = "island_layout"
    const val KEY_UNREAD_HIGHLIGHT = "unread_highlight"
    const val KEY_HIDE_DIVIDERS = "hide_dividers"
    private const val LEGACY_SHOW_DIVIDER = "divider"

    const val DEFAULT_ENABLE = false
    const val DEFAULT_ISLAND = true
    const val DEFAULT_UNREAD_HIGHLIGHT = false
    const val DEFAULT_HIDE_DIVIDERS = true

    internal data class Options(
        val enabled: Boolean,
        val layout: Boolean,
        val highlightUnread: Boolean,
        val hideDividers: Boolean,
    ) {
        val islands get() = enabled && layout
        val suppressNativeDividers get() = enabled && (layout || hideDividers)
    }

    // Read-through migration also handles backups imported after the first launch. A missing
    // old preference is not an explicit request to keep showing dividers.
    internal fun read(prefs: SharedPreferences) = Options(
        prefs.getBoolean(KEY_ENABLE, DEFAULT_ENABLE),
        prefs.getBoolean(KEY_ISLAND, DEFAULT_ISLAND),
        prefs.getBoolean(KEY_UNREAD_HIGHLIGHT, DEFAULT_UNREAD_HIGHLIGHT),
        when {
            prefs.contains(KEY_HIDE_DIVIDERS) -> prefs.getBoolean(KEY_HIDE_DIVIDERS, DEFAULT_HIDE_DIVIDERS)
            prefs.contains(LEGACY_SHOW_DIVIDER) -> !prefs.getBoolean(LEGACY_SHOW_DIVIDER, true)
            else -> DEFAULT_HIDE_DIVIDERS
        },
    )

    internal fun save(prefs: SharedPreferences, key: String, value: Boolean) {
        val editor = prefs.edit()
        if (prefs.contains(LEGACY_SHOW_DIVIDER)) {
            if (key != KEY_HIDE_DIVIDERS && !prefs.contains(KEY_HIDE_DIVIDERS)) {
                editor.putBoolean(KEY_HIDE_DIVIDERS, !prefs.getBoolean(LEGACY_SHOW_DIVIDER, true))
            }
            editor.remove(LEGACY_SHOW_DIVIDER)
        }
        editor.putBoolean(key, value).apply()
    }
}
