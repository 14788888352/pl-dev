package t.mma.ui.miuix

import android.app.Activity
import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import t.mma.hooks.items.conversationgroup.ConversationGroup
import t.mma.hooks.items.groupbar.ChatGroup
import t.mma.hooks.items.groupbar.GroupBarStore
import t.mma.hooks.items.groupbar.GroupType
import t.mma.hooks.items.groupbar.ALL_TAB_ID
import t.mma.ui.FeatureSettingsProvider

@Composable
internal fun GroupBarMiuixPage(context: Context, provider: FeatureSettingsProvider, onBack: () -> Unit) {
    val prefs = remember { GroupBarStore.prefs(context) }
    var enabled by remember { mutableStateOf(prefs.getBoolean(GroupBarStore.ENABLE, false)) }
    var style by remember { mutableStateOf(prefs.getInt(GroupBarStore.STYLE, 0)) }
    var groups by remember { mutableStateOf(GroupBarStore.load(context)) }
    var managing by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf<ChatGroup?>(null) }
    val activity = context as? Activity
    val current = picker

    if (current != null) {
        ConversationGroupSettingsUi.ConversationGroupConversationPickerPage(
            context,
            ConversationGroup(current.id, current.name, conversationIds = current.members.toList()),
            listOf(ConversationGroup(current.id, current.name, conversationIds = current.members.toList())),
            onBack = { picker = null },
            onConfirm = { ids ->
                GroupBarStore.upsert(context, current.copy(members = ids.toList()))
                groups = GroupBarStore.load(context)
                picker = null
            },
        )
        return
    }

    val back = { if (managing) managing = false else onBack() }
    Reference1970Page(
        title = if (managing) "管理对话分组" else provider.title(),
        onBack = back,
    ) {
        if (!managing) {
            Reference1970Section("首页分组横栏")
            Reference1970Card {
                Reference1970Switch(
                    "启用对话分组",
                    "在微信首页会话列表上方显示分组；与聊天分组互斥并保留两边配置",
                    enabled,
                ) { value ->
                    enabled = value
                    prefs.edit().putBoolean(GroupBarStore.ENABLE, value).apply()
                }
                if (enabled) {
                    Reference1970Choice("标准横栏", "标签占用标题栏下方整行", style == 0) {
                        style = 0
                        prefs.edit().putInt(GroupBarStore.STYLE, style).apply()
                    }
                    Reference1970Choice("浮动岛", "半透明圆角标签悬浮在会话列表上方", style == 1) {
                        style = 1
                        prefs.edit().putInt(GroupBarStore.STYLE, style).apply()
                    }
                    Reference1970Switch("固定分组标签", "保留全部、未读、群聊、好友和公众号快捷分组",
                        prefs.getBoolean(GroupBarStore.PIN, true)) {
                        prefs.edit().putBoolean(GroupBarStore.PIN, it).apply()
                    }
                    Reference1970Switch("接管横向滑动", "左右滑动会话列表时切换相邻分组",
                        prefs.getBoolean(GroupBarStore.SWIPE, true)) {
                        prefs.edit().putBoolean(GroupBarStore.SWIPE, it).apply()
                    }
                    Reference1970Switch("记忆列表位置", "再次进入分组时恢复上次浏览位置",
                        prefs.getBoolean(GroupBarStore.REMEMBER, false)) {
                        prefs.edit().putBoolean(GroupBarStore.REMEMBER, it).apply()
                    }
                    Reference1970Switch("显示未读数", "按当前分组会话汇总未读消息",
                        prefs.getBoolean(GroupBarStore.UNREAD, true)) {
                        prefs.edit().putBoolean(GroupBarStore.UNREAD, it).apply()
                    }
                    Reference1970Switch("统计公众号未读", "把公众号及服务号计入未读分组",
                        prefs.getBoolean(GroupBarStore.OFFICIAL, false)) {
                        prefs.edit().putBoolean(GroupBarStore.OFFICIAL, it).apply()
                    }
                }
            }
            Reference1970Section("分组")
            Reference1970Card {
                Reference1970Action("管理分组", "固定分组与自定义分组成员，共 ${groups.size}/10 项") {
                    groups = GroupBarStore.load(context)
                    managing = true
                }
            }
            Reference1970Action("浮动岛建议", "使用圆角浮岛样式并保留列表背景透出效果", {
                style = 1
                prefs.edit().putInt(GroupBarStore.STYLE, 1).apply()
            })
        } else {
            Reference1970Section("固定分组与自定义分组")
            groups.forEach { group ->
                val all = group.id == ALL_TAB_ID
                val manual = group.type == GroupType.MANUAL && !all
                Reference1970Card {
                    Reference1970Action(
                        group.displayName,
                        when {
                            all -> "显示全部会话"
                            manual -> "自定义分组 · ${group.members.size} 个成员，点击选择成员"
                            else -> "系统分组 · ${group.type.label}"
                        },
                        trailing = {},
                    ) {
                        if (manual) picker = group
                    }
                    if (!all && activity != null) {
                        Reference1970Action("重命名", "修改分组标签显示名称") {
                            VoiceForwardMiuixDialog.showTextInput(
                                activity = activity,
                                title = "重命名分组",
                                summary = "名称最多 20 个字符",
                                initialValue = group.name.ifBlank { group.displayName },
                                placeholder = group.displayName,
                                maxLength = 20,
                                onConfirm = { name ->
                                    GroupBarStore.upsert(context, group.copy(name = name.trim().take(20)))
                                    groups = GroupBarStore.load(context)
                                },
                                onDismiss = {},
                            )
                        }
                    }
                    if (manual) {
                        Reference1970Action("移除分组", "只移除这一组及其成员配置") {
                            GroupBarStore.delete(context, group.id)
                            groups = GroupBarStore.load(context)
                        }
                    }
                }
            }
            Reference1970Card {
                Reference1970Action("添加自定义分组", "最多保存 10 个分组") {
                    val created = GroupBarStore.create(context, "")
                    if (created == null) Toast.makeText(context, "最多10个分组", Toast.LENGTH_SHORT).show()
                    else {
                        groups = GroupBarStore.load(context)
                        picker = created
                    }
                }
            }
        }
    }
}
