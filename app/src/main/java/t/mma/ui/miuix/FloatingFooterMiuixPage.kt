/* Adapted from Ujhhgtg/WeKit, FloatingChatFooter.kt @ e09e52aabbfbf8370c1b149371821c76258c6c5d.
 * GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt. */
package t.mma.ui.miuix

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import t.mma.hooks.items.floatingfooter.FloatingFooterSettings
import t.mma.hooks.items.floatingfooter.FooterConfig
import t.mma.ui.FeatureSettingsProvider

@Composable
internal fun FloatingFooterMiuixPage(context: Context, provider: FeatureSettingsProvider, onBack: () -> Unit) {
    val prefs = remember(context) { FloatingFooterSettings.preferences(context) }
    var config by remember(prefs) { mutableStateOf(FooterConfig.read(prefs.all)) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> config = FooterConfig.read(prefs.all) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        config = FooterConfig.read(prefs.all)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    // Only write the changed key: a backup import or a second settings surface can refresh the rest.
    fun check(key: String, checked: Boolean) {
        prefs.edit().putBoolean(key, checked).apply()
        config = FooterConfig.read(prefs.all)
    }
    fun number(key: String, value: Int, range: IntRange) {
        prefs.edit().putInt(key, value.coerceIn(range)).apply()
        config = FooterConfig.read(prefs.all)
    }
    Reference1970Page(provider.title(), onBack) {
        Reference1970Card {
            Reference1970Switch("启用悬浮输入框", provider.subtitle(), config.enabled) { check(FooterConfig.ENABLED, it) }
        }
        Reference1970Section("布局")
        Reference1970Card {
            Reference1970Switch(
                "菜单显示在输入框上方", "表情与工具菜单从输入框上沿向上展开，输入框位置不动；关闭则维持微信原样", config.above,
            ) { check(FooterConfig.ABOVE, it) }
            Reference1970Slider("圆角半径", config.radius, FooterConfig.RADIUS_RANGE, "dp") {
                number(FooterConfig.RADIUS, it, FooterConfig.RADIUS_RANGE)
            }
            Reference1970Slider("侧边距", config.side, FooterConfig.SIDE_RANGE, "dp") {
                number(FooterConfig.SIDE, it, FooterConfig.SIDE_RANGE)
            }
            Reference1970Slider("底部间距", config.gap, FooterConfig.GAP_RANGE, "dp") {
                number(FooterConfig.GAP, it, FooterConfig.GAP_RANGE)
            }
            Reference1970Slider("阴影强度", config.elevation, FooterConfig.ELEVATION_RANGE, "dp") {
                number(FooterConfig.ELEVATION, it, FooterConfig.ELEVATION_RANGE)
            }
        }
    }
}
