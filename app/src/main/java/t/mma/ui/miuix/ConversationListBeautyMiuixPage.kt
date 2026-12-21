/*
 * Adapted from Ujhhgtg/WeKit BeautifyConversationList.kt, e09e52aabbfbf8370c1b149371821c76258c6c5d.
 * GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
 */
package t.mma.ui.miuix

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import t.mma.hooks.items.conversationlistbeauty.ConversationListBeautySettings as Settings
import t.mma.hooks.items.groupbar.ConversationGrouping
import t.mma.preferences.HchatStorage
import t.mma.ui.FeatureSettingsProvider

@Composable
internal fun ConversationListBeautyMiuixPage(
    context: Context,
    provider: FeatureSettingsProvider,
    onBack: () -> Unit,
) {
    val prefs = remember(context) { HchatStorage.preferences(context, Settings.PREFS_NAME) }
    var options by remember(prefs) { mutableStateOf(Settings.read(prefs)) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            options = Settings.read(prefs)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    fun update(key: String, checked: Boolean) {
        val hadIslands = options.islands
        Settings.save(prefs, key, checked)
        options = Settings.read(prefs)
        if (!hadIslands && options.islands && !ConversationGrouping.usesFloatingTabs) {
            ConversationGrouping.showFloatingTabsRecommendation(context)
        }
    }
    Reference1970Page(provider.title(), onBack) {
        Reference1970Card {
            Reference1970Switch("美化对话列表", "为会话列表提供岛式布局、未读突出和分隔线设置", options.enabled) {
                update(Settings.KEY_ENABLE, it)
            }
        }
        if (options.enabled) {
            Reference1970Card {
                Reference1970Switch("美化布局", "置顶与非置顶会话分别显示为圆角岛", options.layout) {
                    update(Settings.KEY_ISLAND, it)
                }
                Reference1970Switch("突出未读会话", "", options.highlightUnread) {
                    update(Settings.KEY_UNREAD_HIGHLIGHT, it)
                }
                Reference1970Switch("隐藏分隔线", "", options.hideDividers) {
                    update(Settings.KEY_HIDE_DIVIDERS, it)
                }
            }
        }
    }
}
