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
                        .apply()
                    Toast.makeText(context, "聊天输入栏菜单设置已保存", Toast.LENGTH_SHORT).show()
                },
                secondaryText = "重置",
                onSecondaryClick = {
                    enabled = ChatInputMenuSettings.DEFAULT_ENABLE
                    card = false
                    voice = false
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
                }
            }
        }
    }
}
