package t.mma.ui.miuix

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import t.mma.hooks.items.chatinputmenu.ChatInputAction
import t.mma.hooks.items.chatinputmenu.ChatInputMenuSettings
import t.mma.preferences.HchatStorage
import t.mma.ui.FeatureSettingsProvider
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ChatInputMenuIcon(action: ChatInputAction) {
    val tint = MiuixTheme.colorScheme.primary
    Canvas(Modifier.size(26.dp)) {
        val unit = size.width / 24f
        fun point(x: Int, y: Int) = Offset(x * unit, y * unit)
        when (action) {
            ChatInputAction.CARD -> {
                drawRoundRect(tint, point(2, 4), Size(20 * unit, 16 * unit), CornerRadius(3 * unit), Stroke(2 * unit))
                drawLine(tint, point(3, 9), point(21, 9), 2 * unit)
                drawLine(tint, point(6, 15), point(12, 15), 2 * unit, StrokeCap.Round)
            }
            ChatInputAction.VOICE -> {
                listOf(3, 6, 9, 5, 2).forEachIndexed { i, h ->
                    val x = 4 + 4 * i
                    drawLine(tint, point(x, 12 - h), point(x, 12 + h), 2.5f * unit, StrokeCap.Round)
                }
            }
            ChatInputAction.MUSIC -> {
                drawOval(tint, point(3, 14), Size(7 * unit, 6 * unit))
                drawLine(tint, point(9, 15), point(9, 4), 2 * unit, StrokeCap.Round)
                drawLine(tint, point(9, 4), point(17, 6), 2 * unit, StrokeCap.Round)
                drawLine(tint, point(17, 6), point(17, 14), 2 * unit, StrokeCap.Round)
                drawOval(tint, point(11, 13), Size(7 * unit, 6 * unit))
                drawArc(tint, -70f, 140f, false, point(18, 3), Size(5 * unit, 7 * unit), style = Stroke(2 * unit))
            }
        }
    }
}

@Composable
internal fun ChatInputMenuMiuixPage(
    context: Context,
    provider: FeatureSettingsProvider,
    onBack: () -> Unit
) {
    val preferences = remember { ChatInputMenuSettings.preferences(context) }
    val musicPreferences = remember { HchatStorage.preferences(context, "Hchat_tiantian_music_config") }
    var enabled by remember {
        mutableStateOf(
            preferences.getBoolean(
                ChatInputMenuSettings.KEY_ENABLE,
                ChatInputMenuSettings.DEFAULT_ENABLE
            )
        )
    }
    var card by remember(preferences) { mutableStateOf(ChatInputMenuSettings.itemEnabled(preferences, ChatInputMenuSettings.KEY_CARD)) }
    var voice by remember(preferences) { mutableStateOf(ChatInputMenuSettings.itemEnabled(preferences, ChatInputMenuSettings.KEY_VOICE)) }
    var music by remember(preferences) { mutableStateOf(runCatching { preferences.getBoolean(ChatInputMenuSettings.KEY_MUSIC, false) }.getOrDefault(false)) }
    var musicApiKey by remember(musicPreferences) {
        mutableStateOf(runCatching { musicPreferences.getString("tiantian_legacy_api_key_music", "") }.getOrNull().orEmpty())
    }
    val appearance = remember(preferences) { ChatInputMenuSettings.appearance(preferences) }
    var transparency by remember(preferences) { mutableStateOf(appearance.transparency) }
    var bubbleColor by remember(preferences) { mutableStateOf(appearance.background) }
    var capsuleColor by remember(preferences) { mutableStateOf(appearance.capsule) }
    var foregroundColor by remember(preferences) { mutableStateOf(appearance.foreground) }
    val scrollBehavior = MiuixScrollBehavior()

    PageScaffold(
        title = provider.title(),
        largeTitle = provider.title(),
        scrollBehavior = scrollBehavior,
        onBack = onBack,
        bottomBar = {
            BottomActionBar(
                primaryText = "保存",
                onPrimaryClick = {
                    preferences.edit()
                        .putBoolean(ChatInputMenuSettings.KEY_ENABLE, enabled)
                        .putBoolean(ChatInputMenuSettings.KEY_CARD, card)
                        .putBoolean(ChatInputMenuSettings.KEY_VOICE, voice)
                        .putBoolean(ChatInputMenuSettings.KEY_MUSIC, music)
                        .putInt(ChatInputMenuSettings.KEY_BUBBLE_TRANSPARENCY, transparency.coerceIn(0, 100))
                        .putString(ChatInputMenuSettings.KEY_BUBBLE_BACKGROUND, ChatInputMenuSettings.normalizeColor(bubbleColor))
                        .putString(ChatInputMenuSettings.KEY_BUBBLE_CAPSULE, ChatInputMenuSettings.normalizeColor(capsuleColor))
                        .putString(ChatInputMenuSettings.KEY_BUBBLE_FOREGROUND, ChatInputMenuSettings.normalizeColor(foregroundColor))
                        .apply()
                    musicPreferences.edit()
                        .putString("tiantian_legacy_api_key_music", musicApiKey.trim())
                        .apply()
                    Toast.makeText(context, "聊天输入栏菜单设置已保存", Toast.LENGTH_SHORT).show()
                },
                secondaryText = "重置",
                onSecondaryClick = {
                    enabled = ChatInputMenuSettings.DEFAULT_ENABLE
                    card = false
                    voice = false
                    music = false
                    musicApiKey = ""
                    transparency = ChatInputMenuSettings.DEFAULT_BUBBLE_TRANSPARENCY
                    bubbleColor = ""
                    capsuleColor = ""
                    foregroundColor = ""
                },
                middleText = "取消",
                onMiddleClick = onBack
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 12.dp
            )
        ) {
            item { SmallTitle(text = "聊天输入区") }
            item {
                SettingsCard {
                    SwitchRow(
                        checked = enabled,
                        title = "聊天输入栏菜单",
                        summary = "长按加号或发送按钮打开「聊天功能」；8.0.80 使用按钮上方气泡菜单，短按仍执行微信原操作"
                    ) { enabled = it }
                    InsetDivider()
                    InfoRow(
                        "发送按钮脚本",
                        "发送按钮长按时先运行脚本 onLongClickSendBtn；脚本拦截后沿用原有清空输入行为"
                    )
                }
            }
            item { SmallTitle(text = "聊天功能") }
            item {
                SettingsCard {
                    SwitchRow(
                        checked = card,
                        title = "发送卡片消息",
                        summary = "先在聊天输入框粘贴 AppMsg XML，再选择此项发送。成功后清空原文"
                    ) { card = it }
                    InsetDivider()
                    SwitchRow(
                        checked = voice,
                        title = "发送语音文件",
                        summary = "从系统文件选择器选取音频，确认或修改检测到的毫秒时长后发送"
                    ) { voice = it }
                    InsetDivider()
                    SwitchRow(
                        checked = music,
                        title = "天天动听",
                        summary = "仅微信 8.0.80/3220；打开原音乐工厂完整面板，保留音源搜索、选段、试听、语音包和卡片功能"
                    ) { music = it }
                    if (music) {
                        InsetDivider()
                        InputRow(
                            title = "原插件音乐接口 Key",
                            summary = "默认留空；使用原面板相关音源时填写自己的接口 Key，保存后下次打开面板生效",
                            value = musicApiKey
                        ) { musicApiKey = it }
                    }
                }
            }
            if (enabled) {
                item { SmallTitle(text = "气泡外观（8.0.80/3220）") }
                item {
                    SettingsCard {
                        InfoRow("透明度与调色板", "保存后下次打开菜单生效。0% 完全不透明，100% 背景透明；文字和图标保持清晰。颜色留空跟随日夜，色值中的透明通道由滑杆统一控制。")
                        InsetDivider()
                        Reference1970Slider("背景透明度", transparency, 0..100, "%") { transparency = it }
                        InsetDivider()
                        ColorPickerRow("气泡背景颜色", "点击打开调色板", bubbleColor,
                            allowGradient = false, onReset = { bubbleColor = "" }) { bubbleColor = it }
                        InsetDivider()
                        ColorPickerRow("胶囊条目颜色", "点击打开调色板", capsuleColor,
                            allowGradient = false, onReset = { capsuleColor = "" }) { capsuleColor = it }
                        InsetDivider()
                        ColorPickerRow("文字与图标颜色", "点击打开调色板", foregroundColor,
                            allowGradient = false, onReset = { foregroundColor = "" }) { foregroundColor = it }
                    }
                }
            }
        }
    }
}
