package t.mma.ui.miuix

import android.content.Context
import android.widget.Toast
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
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.items.groupautomute.GroupAutoMuteRuntime
import t.mma.hooks.items.groupautomute.GroupAutoMuteSettings
import t.mma.ui.FeatureSettingsProvider
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle

@Composable
internal fun GroupAutoMuteMiuixPage(
    context: Context,
    provider: FeatureSettingsProvider,
    onBack: () -> Unit
) {
    val preferences = remember { GroupAutoMuteSettings.preferences(context) }
    var enabled by remember {
        mutableStateOf(
            preferences.getBoolean(
                GroupAutoMuteSettings.KEY_ENABLE,
                GroupAutoMuteSettings.DEFAULT_ENABLE
            )
        )
    }
    val version = remember {
        runCatching { WeChatApis.runtime().version()?.current() }.getOrNull()
    }
    val hostSupported = GroupAutoMuteRuntime.isHostSupported(version)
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
                onPrimaryClick = {
                    preferences.edit()
                        .putBoolean(GroupAutoMuteSettings.KEY_ENABLE, enabled && hostSupported)
                        .apply()
                    Toast.makeText(context, "加入群聊自动免打扰设置已保存", Toast.LENGTH_SHORT).show()
                },
                secondaryText = "重置",
                onSecondaryClick = {
                    enabled = GroupAutoMuteSettings.DEFAULT_ENABLE
                    preferences.edit()
                        .putBoolean(GroupAutoMuteSettings.KEY_ENABLE, GroupAutoMuteSettings.DEFAULT_ENABLE)
                        .apply()
                    GroupAutoMuteSettings.clearState(context)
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
            item { SmallTitle(text = "群聊") }
            item {
                SettingsCard {
                    SwitchRow(
                        checked = enabled,
                        title = "加入群聊自动免打扰",
                        summary = if (hostSupported) {
                            "开启后只处理启用之后新加入的群聊，首次启用仅记录已有群聊"
                        } else {
                            GroupAutoMuteRuntime.hostStatus(version)
                        },
                        enabled = hostSupported,
                        onCheckedChange = { enabled = it }
                    )
                    InsetDivider()
                    InfoRow(
                        label = "宿主兼容",
                        value = GroupAutoMuteRuntime.hostStatus(version)
                    )
                    InsetDivider()
                    InfoRow(
                        label = "状态保存",
                        value = "按微信账号隔离基线，已处理群聊不会重复设置"
                    )
                }
            }
        }
    }
}
