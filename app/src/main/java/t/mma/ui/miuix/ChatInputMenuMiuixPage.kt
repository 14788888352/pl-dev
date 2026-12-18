package t.mma.ui.miuix

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import t.mma.hooks.items.chatinputmenu.ChatInputMenuSettings
import t.mma.ui.FeatureSettingsProvider
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle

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
                        .apply()
                    Toast.makeText(context, "输入栏长按菜单设置已保存", Toast.LENGTH_SHORT).show()
                },
                secondaryText = "重置",
                onSecondaryClick = { enabled = ChatInputMenuSettings.DEFAULT_ENABLE },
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
                        title = "输入栏长按菜单",
                        summary = "长按发送按钮或加号按钮，打开名片与语音发送菜单"
                    ) { enabled = it }
                    InsetDivider()
                    InfoRow(
                        "支持版本",
                        "仅启用已核验的微信 8.0.80（3220）；其他版本不会挂接长按入口"
                    )
                    InsetDivider()
                    InfoRow(
                        "发送按钮脚本",
                        "发送按钮长按时先运行脚本 onLongClickSendBtn；脚本拦截后沿用原有清空输入行为"
                    )
                    InsetDivider()
                    InfoRow(
                        "语音文件",
                        "使用系统音频文件选择器，读取有效时长后发送；原文件保留，临时副本会自动清理"
                    )
                }
            }
        }
    }
}
