package t.mma.ui.miuix

import android.content.Context
import android.graphics.Color as AndroidColor
import android.os.Build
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
import t.mma.hooks.items.monetengine.MonetRuntime
import t.mma.hooks.items.monetengine.engine.MonetBubbleStyle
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
    val runtime = MonetRuntime.status
    val runtimeSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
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
            item { SmallTitle(text = "莫奈引擎") }
            item {
                SettingsCard {
                    SwitchRow(
                        checked = options.enabled,
                        title = "启用莫奈引擎",
                        summary = if (runtimeSupported) "跟随下方主题色，运行时替换微信界面和聊天资源" else "需要 Android 11 或更高版本",
                        enabled = runtimeSupported && !runtime.resolving,
                        onCheckedChange = { MonetRuntime.requestEnabled(context, it) }
                    )
                    InsetDivider()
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
                        summary = when {
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> "微信直接引用系统日夜配色，随壁纸更新"
                            wallpaperSupported -> "使用系统壁纸的强调色生成日夜调色板"
                            else -> "需要 Android 12 或更高版本，当前使用种子颜色"
                        },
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
                        onValueChanged = { prefs.edit().putString(MonetEngineSettings.KEY_PALETTE_STYLE, it).apply() }
                    )
                    InsetDivider()
                    val spec2025 = options.palette.supports2025
                    PopupChoiceRow(
                        title = "颜色规格",
                        summary = if (spec2025) "" else "当前调色板样式仅支持 Material 3 (2021)",
                        options = MonetSpec.entries.filter { spec2025 || it == MonetSpec.SPEC_2021 }
                            .map { PopupChoice(it.label, it.name) },
                        currentValue = options.effectiveColorSpec.name,
                        enabled = spec2025,
                        onValueChanged = { prefs.edit().putString(MonetEngineSettings.KEY_COLOR_SPEC, it).apply() }
                    )
                }
            }
            item { SmallTitle(text = "气泡与圆角", modifier = Modifier.padding(top = 10.dp)) }
            item {
                SettingsCard {
                    PopupChoiceRow(
                        title = "聊天气泡",
                        summary = "与参考包一致的三种气泡样式",
                        options = listOf(
                            PopupChoice("现代圆角气泡", MonetBubbleStyle.MODERN.name),
                            PopupChoice("经典微信气泡", MonetBubbleStyle.CLASSIC.name),
                            PopupChoice("Pro 圆角气泡", MonetBubbleStyle.PRO.name)
                        ),
                        currentValue = options.bubbleStyle.name,
                        onValueChanged = { prefs.edit().putString(MonetEngineSettings.KEY_BUBBLE_STYLE, it).apply() }
                    )
                    InsetDivider()
                    SwitchRow(
                        checked = options.multiSceneCorners,
                        title = "输入栏、引用与支付键盘圆角",
                        summary = "跟随同一套微信资源绑定和日夜主题",
                        onCheckedChange = { prefs.edit().putBoolean(MonetEngineSettings.KEY_MULTI_SCENE_CORNERS, it).apply() }
                    )
                }
            }
            item { SmallTitle(text = "资源绑定", modifier = Modifier.padding(top = 10.dp)) }
            item {
                SettingsCard {
                    val state = when {
                        runtime.resolving -> runtime.progress?.let {
                            "正在分析：${it.detail}" + if (it.completed != null) "（${it.completed}/${it.total}）" else ""
                        } ?: "正在分析…"
                        runtime.failure != null -> runtime.failure
                        runtime.total > 0 -> "当前微信版本已解析 ${runtime.resolved}/${runtime.total} 个角色"
                        else -> "尚未分析，首次开启时会先解析当前微信资源"
                    }
                    Text(state, modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 13.sp)
                    if (options.enabled && !runtime.resolving && runtimeSupported) {
                        InsetDivider()
                        ActionRow(title = "重新分析微信资源", summary = "重新匹配当前微信版本，并重建日夜资源表") {
                            MonetRuntime.reanalyze(context)
                        }
                    }
                }
            }
            item {
                Text("主题配色独立于微信开关；已打开的微信页面可能仍持有旧样式，重启微信以使其生效。",
                    modifier = Modifier.padding(horizontal = 28.dp, vertical = 12.dp),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 12.sp)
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
