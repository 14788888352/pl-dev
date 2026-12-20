package t.mma.ui.miuix

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import t.mma.hooks.items.dpioverride.DpiOverrideSettings
import t.mma.ui.FeatureSettingsProvider
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun DpiOverrideMiuixPage(
    context: Context,
    provider: FeatureSettingsProvider,
    onBack: () -> Unit
) {
    val preferences = remember(context) { DpiOverrideSettings.preferences(context) }
    var enabled by remember(preferences) { mutableStateOf(DpiOverrideSettings.isEnabled(context)) }
    var dpi by remember(preferences) {
        val saved = preferences.getInt(DpiOverrideSettings.KEY_DPI, DpiOverrideSettings.DEFAULT_DPI)
        mutableStateOf((saved.takeIf { it > 0 } ?: DpiOverrideSettings.DEFAULT_DPI).toString())
    }
    val listState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior()

    PageScaffold(
        title = provider.title(),
        largeTitle = provider.title(),
        scrollBehavior = scrollBehavior,
        onBack = onBack,
        bottomBar = {
            BottomActionBar(
                primaryText = "保存",
                onPrimaryClick = save@{
                    if (!DpiOverrideSettings.save(preferences, enabled, dpi)) {
                        Toast.makeText(context, "请输入有效的正整数", Toast.LENGTH_SHORT).show()
                        return@save
                    }
                    Toast.makeText(context, "微信 DPI 设置已保存，重启微信后完整生效", Toast.LENGTH_SHORT).show()
                    onBack()
                },
                secondaryText = "重置",
                onSecondaryClick = {
                    enabled = DpiOverrideSettings.DEFAULT_ENABLE
                    dpi = DpiOverrideSettings.DEFAULT_DPI.toString()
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
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                        Text(text = "显示宽度（dp）", color = MiuixTheme.colorScheme.onSurface)
                        BasicTextField(
                            value = dpi,
                            onValueChange = { dpi = it.filter { ch -> ch.isDigit() } },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            textStyle = TextStyle(color = MiuixTheme.colorScheme.onSurface, fontSize = 16.sp),
                            cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MiuixTheme.colorScheme.secondaryVariant)
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                        )
                    }
                    InsetDivider()
                    InfoRow(
                        label = "应用方式",
                        value = "默认 360，关闭后跟随微信原有设置。重启微信后完整生效。"
                    )
                }
            }
        }
    }
}
