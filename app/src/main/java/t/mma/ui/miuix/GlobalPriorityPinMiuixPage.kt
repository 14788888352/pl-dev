package t.mma.ui.miuix

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.items.conversationgroup.ConversationGroup
import t.mma.hooks.items.conversationgroup.ConversationGroupStore
import t.mma.hooks.items.globalprioritypin.GlobalPriorityPinSettings
import t.mma.ui.FeatureSettingsProvider
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun GlobalPriorityPinMiuixPage(
    context: Context,
    provider: FeatureSettingsProvider,
    onBack: () -> Unit
) {
    var accountKey by remember { mutableStateOf(GlobalPriorityPinSettings.currentAccountKey()) }
    var priorityIds by remember(accountKey) {
        mutableStateOf(GlobalPriorityPinSettings.load(context, accountKey))
    }
    var managing by remember { mutableStateOf(false) }
    var displayNames by remember { mutableStateOf(emptyMap<String, String>()) }
    val pickerGroup = remember(accountKey, priorityIds) {
        ConversationGroup(
            id = PICKER_GROUP_ID,
            name = "全局置顶",
            conversationIds = priorityIds
        )
    }
    val pickerGroups = remember(accountKey, pickerGroup) {
        ConversationGroupStore.loadForAccount(context, accountKey)
    } + pickerGroup

    SideEffect {
        val current = GlobalPriorityPinSettings.currentAccountKey()
        if (current != accountKey) {
            accountKey = current
            managing = false
        }
    }

    LaunchedEffect(accountKey, priorityIds) {
        displayNames = if (priorityIds.isEmpty()) {
            emptyMap()
        } else {
            withContext(Dispatchers.IO) {
                priorityIds.associateWith { id ->
                    runCatching { WeChatApis.conversations()?.getConversationTitle(id) }
                        .getOrNull().orEmpty().ifBlank { id }
                }
            }
        }
    }

    if (managing) {
        ConversationGroupSettingsUi.ConversationGroupConversationPickerPage(
            context = context,
            group = pickerGroup,
            groups = pickerGroups,
            onBack = { managing = false },
            onConfirm = { selected ->
                val normalized = selected.distinct()
                val current = GlobalPriorityPinSettings.currentAccountKey()
                if (current != accountKey) {
                    accountKey = current
                    managing = false
                    Toast.makeText(context, "微信账号已切换，请重新选择置顶会话", Toast.LENGTH_SHORT).show()
                } else if (GlobalPriorityPinSettings.save(context, normalized, accountKey)) {
                    priorityIds = normalized
                    managing = false
                } else {
                    Toast.makeText(context, "当前微信账号不可用，清单未保存", Toast.LENGTH_SHORT).show()
                }
            }
        )
        return
    }

    val scrollBehavior = MiuixScrollBehavior()
    PageScaffold(
        title = provider.title(),
        largeTitle = provider.title(),
        scrollBehavior = scrollBehavior,
        onBack = onBack,
        bottomBar = { BottomActionBar(primaryText = "返回", onPrimaryClick = onBack) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 12.dp
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            item {
                SettingsCard {
                    ActionRow(
                        title = "管理置顶会话",
                        summary = "${priorityIds.size} 项 · 选择会话并调整优先顺序"
                    ) { managing = true }
                }
            }
            item {
                SmallTitle(text = "置顶顺序")
            }
            if (priorityIds.isEmpty()) {
                item {
                    SettingsCard { EmptyText("还没有置顶会话，点上方管理入口添加") }
                }
            } else {
                itemsIndexed(priorityIds, key = { _, id -> id }) { index, id ->
                    SettingsCard {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = displayNames[id] ?: "会话名称暂不可用",
                                    color = MiuixTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "优先级 ${index + 1}",
                                    fontSize = 12.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(text = "上移", onClick = {
                                        if (index > 0) {
                                            priorityIds = priorityIds.toMutableList().apply {
                                                add(index - 1, removeAt(index))
                                            }.let { persistPriorityIds(context, accountKey, it) }
                                        }
                                    })
                                    Spacer(Modifier.width(4.dp))
                                    TextButton(text = "下移", onClick = {
                                        if (index < priorityIds.lastIndex) {
                                            priorityIds = priorityIds.toMutableList().apply {
                                                add(index + 1, removeAt(index))
                                            }.let { persistPriorityIds(context, accountKey, it) }
                                        }
                                    })
                                }
                                TextButton(text = "移除", onClick = {
                                    priorityIds = priorityIds.filterNot { it == id }
                                        .let { persistPriorityIds(context, accountKey, it) }
                                })
                            }
                        }
                    }
                }
            }
            item {
                SmallTitle(
                    text = "会话优先顺序在首页和已支持的聊天分组列表中保持一致；未置顶会话沿用微信当前顺序。"
                )
            }
        }
    }
}

private const val PICKER_GROUP_ID = "hchat_global_priority_pin_picker"

private fun persistPriorityIds(context: Context, accountKey: String, ids: List<String>): List<String> =
    ids.takeIf { GlobalPriorityPinSettings.save(context, it, accountKey) }
        ?: GlobalPriorityPinSettings.load(context)
