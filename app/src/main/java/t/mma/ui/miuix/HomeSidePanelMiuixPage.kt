package t.mma.ui.miuix

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import t.mma.hooks.items.homesidepanel.HomeSidePanelSettings as Settings
import t.mma.ui.FeatureSettingsProvider
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
private fun preference(sp: SharedPreferences, key: String, default: Boolean): Boolean {
    var value by remember(sp, key) { mutableStateOf(sp.getBoolean(key, default)) }
    DisposableEffect(sp, key) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changed ->
            if (changed == null || changed == key) value = sp.getBoolean(key, default)
        }
        sp.registerOnSharedPreferenceChangeListener(listener)
        value = sp.getBoolean(key, default)
        onDispose { sp.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return value
}

@Composable
internal fun PanelToolbarOptions(context: Context, enabled: Boolean) {
    val sp = remember(context) { Settings.preferences(context) }
    val profile = preference(sp, Settings.KEY_SHOW_PROFILE, true)
    val hideTitle = preference(sp, Settings.KEY_HIDE_TITLE, false)
    SwitchRow(profile, "显示顶栏头像", "点头像或昵称打开负一屏", enabled) {
        sp.edit().putBoolean(Settings.KEY_SHOW_PROFILE, it).apply()
    }
    InsetDivider()
    SwitchRow(hideTitle, "隐藏微信标题", "只在首页显示顶栏头像时生效", enabled && profile) {
        sp.edit().putBoolean(Settings.KEY_HIDE_TITLE, it).apply()
    }
}

@Composable
internal fun HomeSidePanelMiuixPage(context: Context, provider: FeatureSettingsProvider, onBack: () -> Unit) {
    val sp = remember(context) { Settings.preferences(context) }
    val enabled = preference(sp, Settings.KEY_ENABLE, Settings.DEFAULT_ENABLE)
    val scrollBehavior = MiuixScrollBehavior()
    PageScaffold(
        title = provider.title(), largeTitle = provider.title(), scrollBehavior = scrollBehavior,
        bottomBar = { BottomActionBar(primaryText = "返回", onPrimaryClick = onBack) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 12.dp
            )
        ) {
            item { SmallTitle(text = "首页入口") }
            item {
                SettingsCard {
                    SwitchRow(enabled, "启用负一屏", "在微信首页向右滑动打开，设置即时生效") {
                        sp.edit().putBoolean(Settings.KEY_ENABLE, it).apply()
                    }
                    InsetDivider()
                    PanelToolbarOptions(context, enabled)
                }
            }
            item { SmallTitle(text = "编辑卡片") }
            item {
                SettingsCard {
                    Text(
                        text = "在负一屏点「编辑」，可以添加卡片、调整天气城市和图片，或长按拖动卡片和快捷操作。点「保存」后应用布局。",
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
                    )
                }
            }
        }
    }
}
