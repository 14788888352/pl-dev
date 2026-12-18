package t.mma.ui.miuix

import android.content.Context
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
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
import t.mma.hooks.items.conversationlistbeauty.ConversationListBeautySettings
import t.mma.preferences.HchatStorage
import t.mma.ui.FeatureSettingsProvider
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle

@Composable
internal fun ConversationListBeautyMiuixPage(
    context: Context,
    provider: FeatureSettingsProvider,
    onBack: () -> Unit
) {
    val prefs = remember {
        HchatStorage.preferences(context, ConversationListBeautySettings.PREFS_NAME)
    }
    val listState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior()
    var enabled by remember {
        mutableStateOf(
            prefs.getBoolean(
                ConversationListBeautySettings.KEY_ENABLE,
                ConversationListBeautySettings.DEFAULT_ENABLE
            )
        )
    }
    var island by remember {
        mutableStateOf(
            prefs.getBoolean(
                ConversationListBeautySettings.KEY_ISLAND,
                ConversationListBeautySettings.DEFAULT_ISLAND
            )
        )
    }
    var unread by remember {
        mutableStateOf(
            prefs.getBoolean(
                ConversationListBeautySettings.KEY_UNREAD_HIGHLIGHT,
                ConversationListBeautySettings.DEFAULT_UNREAD_HIGHLIGHT
            )
        )
    }
    var divider by remember {
        mutableStateOf(
            prefs.getBoolean(
                ConversationListBeautySettings.KEY_DIVIDER,
                ConversationListBeautySettings.DEFAULT_DIVIDER
            )
        )
    }

    PageScaffold(
        title = provider.title(),
        largeTitle = provider.title(),
        scrollBehavior = scrollBehavior,
        bottomBar = { BottomActionBar("返回", onBack) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
            state = listState,
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 12.dp
            )
        ) {
            item { SmallTitle(text = "会话列表") }
            item {
                SettingsCard {
                    SwitchRow(
                        checked = enabled,
                        title = "美化对话列表",
                        summary = "仅对已核验的微信 8.0.80/3220 首页会话行生效，默认关闭",
                        onCheckedChange = {
                            enabled = it
                            prefs.edit().putBoolean(ConversationListBeautySettings.KEY_ENABLE, it).apply()
                        }
                    )
                }
            }
            item { SmallTitle(text = "显示样式") }
            item {
                SettingsCard {
                    SwitchRow(
                        checked = island,
                        title = "岛式布局",
                        summary = "为首页会话行增加圆角背景和行间距",
                        enabled = enabled,
                        onCheckedChange = {
                            island = it
                            prefs.edit().putBoolean(ConversationListBeautySettings.KEY_ISLAND, it).apply()
                        }
                    )
                    InsetDivider()
                    SwitchRow(
                        checked = unread,
                        title = "未读突出",
                        summary = "按已核验的会话未读数字加深背景并加粗标题文字",
                        enabled = enabled,
                        onCheckedChange = {
                            unread = it
                            prefs.edit().putBoolean(ConversationListBeautySettings.KEY_UNREAD_HIGHLIGHT, it).apply()
                        }
                    )
                    InsetDivider()
                    SwitchRow(
                        checked = divider,
                        title = "显示分隔线",
                        summary = "在会话行底部显示分隔线，关闭后恢复微信原生前景",
                        enabled = enabled,
                        onCheckedChange = {
                            divider = it
                            prefs.edit().putBoolean(ConversationListBeautySettings.KEY_DIVIDER, it).apply()
                        }
                    )
                }
            }
            item {
                SmallTitle(
                    text = "未知微信版本、版本号不匹配、Holder/绑定入口不唯一或未读字段校验失败时保持微信原样。"
                )
            }
        }
    }
}
