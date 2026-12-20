package t.mma.ui.miuix

import android.content.Context
import android.graphics.Color as AndroidColor
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import t.mma.hooks.items.monetengine.MonetEngineSettings
import t.mma.hooks.items.monetengine.MonetPalette
import t.mma.hooks.items.monetengine.MonetSpec
import t.mma.hooks.items.monetengine.MonetThemeMode
import t.mma.hooks.items.monetgenerator.MonetModuleGeneratorSettings
import t.mma.ui.FeatureSettingsProvider
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.extra.WindowDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun MonetEngineMiuixPage(
    context: Context,
    provider: FeatureSettingsProvider,
    onBack: () -> Unit
) {
    val prefs = remember(context) { MonetEngineSettings.preferences(context) }
    val options = MonetEngineSettings.observe(context)
    val rroEnabled = MonetModuleGeneratorSettings.isEnabled(context)
    val wallpaperSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val wallpaper = wallpaperSupported && options.dynamicWallpaper
    var showPicker by remember { mutableStateOf(false) }
    val scrollBehavior = MiuixScrollBehavior()
    PageScaffold(provider.title(), provider.title(), scrollBehavior, onBack) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 12.dp
            )
        ) {
            item { SmallTitle(text = "模块界面") }
            item {
                SettingsCard {
                    PopupChoiceRow(
                        title = "主题模式",
                        summary = "仅影响 Hchat 设置界面",
                        options = MonetThemeMode.entries.map { PopupChoice(it.label, it.name) },
                        currentValue = options.mode.name,
                        onValueChanged = { prefs.edit().putString(MonetEngineSettings.KEY_THEME_MODE, it).apply() }
                    )
                }
            }
            item { SmallTitle(text = "调色板", modifier = Modifier.padding(top = 10.dp)) }
            item {
                SettingsCard {
                    SwitchRow(
                        checked = wallpaper,
                        title = "动态壁纸取色",
                        summary = if (wallpaperSupported) "使用系统壁纸的强调色作为种子" else "需要 Android 12 或更高版本，当前使用种子颜色",
                        enabled = wallpaperSupported,
                        onCheckedChange = { prefs.edit().putBoolean(MonetEngineSettings.KEY_DYNAMIC_WALLPAPER, it).apply() }
                    )
                    if (!wallpaper) {
                        InsetDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { showPicker = true }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("种子颜色", color = MiuixTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)
                                Text(seedHex(options.seedColor), color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 12.sp)
                            }
                            Box(Modifier.size(26.dp).clip(CircleShape).background(Color(options.seedColor)))
                        }
                    }
                    InsetDivider()
                    PopupChoiceRow(
                        title = "调色板样式",
                        summary = "",
                        options = MonetPalette.entries.map { PopupChoice(it.label, it.name) },
                        currentValue = options.palette.name,
                        onValueChanged = { MonetEngineSettings.setPalette(prefs, MonetPalette.valueOf(it)) }
                    )
                    InsetDivider()
                    val spec2025 = options.palette.supports2025
                    PopupChoiceRow(
                        title = "颜色规格",
                        summary = if (spec2025) "" else "当前调色板样式仅支持 Material 3 (2021)",
                        options = MonetSpec.entries.filter { spec2025 || it == MonetSpec.SPEC_2021 }
                            .map { PopupChoice(it.label, it.name) },
                        currentValue = options.spec.name,
                        enabled = spec2025,
                        onValueChanged = { prefs.edit().putString(MonetEngineSettings.KEY_COLOR_SPEC, it).apply() }
                    )
                }
            }
            item { SmallTitle(text = "微信原生控件", modifier = Modifier.padding(top = 10.dp)) }
            item {
                SettingsCard {
                    SwitchRow(
                        checked = options.applyToWechat,
                        title = "同时对微信生效",
                        summary = if (rroEnabled) {
                            "当前由 RRO 模块着色。此开关的选择会保留，关闭 RRO 并重启微信后生效。"
                        } else "替换微信的品牌绿，使用微信自身的深浅模式。调整配色后需重启微信。",
                        onCheckedChange = {
                            prefs.edit().putBoolean(MonetEngineSettings.KEY_APPLY_TO_WECHAT, it).apply()
                            val message = if (rroEnabled) "已保存，当前由 RRO 模块着色" else "重启微信后生效"
                            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                        }
                    )
                }
            }
        }
    }
    if (showPicker) {
        SeedColorDialog(options.seedColor, onDismiss = { showPicker = false }) {
            prefs.edit().putInt(MonetEngineSettings.KEY_SEED_COLOR, it).apply()
            showPicker = false
        }
    }
}

private fun seedHex(color: Int): String = "#%06X".format(color and 0xFFFFFF)

@Composable
private fun SeedColorDialog(initialColor: Int, onDismiss: () -> Unit, onConfirm: (Int) -> Unit) {
    val initial = remember { FloatArray(3).also { AndroidColor.colorToHSV(initialColor, it) } }
    var hue by remember { mutableFloatStateOf(initial[0]) }
    var saturation by remember { mutableFloatStateOf(initial[1] * 100f) }
    var value by remember { mutableFloatStateOf(initial[2] * 100f) }
    val selected = AndroidColor.HSVToColor(floatArrayOf(hue, saturation / 100f, value / 100f))
    WindowDialog(show = true, title = "种子颜色", onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            Box(modifier = Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(12.dp)).background(Color(selected)))
            Text(seedHex(selected), modifier = Modifier.padding(vertical = 8.dp), color = MiuixTheme.colorScheme.onSurface)
            SeedSlider("色相", hue, 360f) { hue = it }
            SeedSlider("饱和度", saturation, 100f) { saturation = it }
            SeedSlider("明度", value, 100f) { value = it }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(text = "重置", modifier = Modifier.weight(1f), onClick = {
                    val reset = FloatArray(3)
                    AndroidColor.colorToHSV(MonetEngineSettings.DEFAULT_SEED_COLOR, reset)
                    hue = reset[0]
                    saturation = reset[1] * 100f
                    value = reset[2] * 100f
                })
                TextButton(text = "取消", modifier = Modifier.weight(1f), onClick = onDismiss)
                TextButton(
                    text = "确认",
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = { onConfirm(selected) }
                )
            }
        }
    }
}

@Composable
private fun SeedSlider(label: String, value: Float, max: Float, onChange: (Float) -> Unit) {
    val unit = if (max == 360f) "°" else "%"
    Text("$label  ${value.toInt()}$unit", color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 13.sp)
    Slider(value = value, onValueChange = onChange, valueRange = 0f..max, modifier = Modifier.fillMaxWidth())
}
