package t.mma.ui.miuix

import android.content.Context
import android.content.res.Resources
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import t.mma.hooks.items.dpioverride.DpiOverrideSettings
import t.mma.ui.FeatureSettingsProvider
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle

@Composable
internal fun DpiOverrideMiuixPage(
    context: Context,
    provider: FeatureSettingsProvider,
    onBack: () -> Unit
) {
    val preferences = remember { DpiOverrideSettings.preferences(context) }
    var enabled by remember {
        mutableStateOf(
            preferences.getBoolean(
                DpiOverrideSettings.KEY_ENABLE,
                DpiOverrideSettings.DEFAULT_ENABLE
            )
        )
    }
    var dpi by remember {
        mutableStateOf(
            DpiOverrideSettings.normalizeDpi(
                preferences.getInt(DpiOverrideSettings.KEY_DPI, DpiOverrideSettings.DEFAULT_DPI)
            )
        )
    }
    val listState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior()
    val systemDpi = Resources.getSystem().displayMetrics.densityDpi
    val options = remember(systemDpi, dpi) {
        buildList {
            add(OptionItem("跟随系统（${systemDpi} DPI）", DpiOverrideSettings.DEFAULT_DPI))
            for (value in DpiOverrideSettings.MIN_DPI..DpiOverrideSettings.MAX_DPI step 20) {
                add(OptionItem("${value} DPI", value))
            }
            if (dpi > 0 && none { it.value == dpi }) add(OptionItem("${dpi} DPI（自定义值）", dpi))
        }
    }

    PageScaffold(
        title = provider.title(),
        largeTitle = provider.title(),
        scrollBehavior = scrollBehavior,
        onBack = onBack,
        bottomBar = {
            BottomActionBar(
                primaryText = "保存",
                onPrimaryClick = {
                    val nextDpi = DpiOverrideSettings.normalizeDpi(dpi)
                    preferences.edit()
                        .putBoolean(DpiOverrideSettings.KEY_ENABLE, enabled)
                        .putInt(DpiOverrideSettings.KEY_DPI, nextDpi)
                        .apply()
                    android.widget.Toast.makeText(context, "微信 DPI 设置已保存，重启微信后完整生效", android.widget.Toast.LENGTH_SHORT).show()
                },
                secondaryText = "重置",
                onSecondaryClick = {
                    enabled = DpiOverrideSettings.DEFAULT_ENABLE
                    dpi = DpiOverrideSettings.DEFAULT_DPI
                    preferences.edit()
                        .putBoolean(DpiOverrideSettings.KEY_ENABLE, DpiOverrideSettings.DEFAULT_ENABLE)
                        .putInt(DpiOverrideSettings.KEY_DPI, DpiOverrideSettings.DEFAULT_DPI)
                        .apply()
                },
                middleText = "取消",
                onMiddleClick = onBack
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
            state = listState,
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 12.dp
            )
        ) {
            item { SmallTitle(text = "显示密度") }
            item {
                SettingsCard {
                    SwitchRow(
                        checked = enabled,
                        title = "启用微信 DPI 修改",
                        summary = "只影响微信进程，不修改系统显示设置",
                        onCheckedChange = { enabled = it }
                    )
                    InsetDivider()
                    PopupOptionRow(
                        title = "目标 DPI",
                        summary = if (dpi == DpiOverrideSettings.DEFAULT_DPI) {
                            "跟随系统（${systemDpi} DPI）"
                        } else {
                            "${dpi} DPI"
                        },
                        options = options,
                        currentValue = dpi,
                        enabled = enabled,
                        onValueChanged = { dpi = it }
                    )
                    InsetDivider()
                    InfoRow(
                        label = "应用方式",
                        value = "微信资源在启用时与新页面创建前应用，重启微信后完整生效"
                    )
                }
            }
        }
    }
}
