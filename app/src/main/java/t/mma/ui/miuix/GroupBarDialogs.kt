package t.mma.ui.miuix

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import t.mma.hooks.items.groupbar.ChatGroup
import t.mma.hooks.items.groupbar.GroupBarStore
import t.mma.hooks.items.groupbar.GroupMembers
import t.mma.hooks.items.messageblock.MessageBlockSettings
import t.mma.utils.HLog

internal sealed interface GroupBarDialog {
    data class Edit(val group: ChatGroup?) : GroupBarDialog
    data class Delete(val group: ChatGroup) : GroupBarDialog
    data class Block(val group: ChatGroup) : GroupBarDialog
}

@Composable
internal fun GroupBarDialogs(context: Context, dialog: GroupBarDialog?, onChange: (GroupBarDialog?) -> Unit) {
    when (dialog) {
        is GroupBarDialog.Edit -> {
            var name by remember(dialog.group) { mutableStateOf(dialog.group?.name.orEmpty()) }
            AlertDialog(
                onDismissRequest = { onChange(null) },
                title = { Text(if (dialog.group == null) "新建分组" else "编辑分组") },
                text = {
                    Column {
                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it.take(20) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("分组名称") },
                        )
                        if (dialog.group?.type == t.mma.hooks.items.groupbar.GroupType.MANUAL) {
                            Text("成员可在设置页的分组管理中调整。")
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val group = dialog.group
                        if (group == null) GroupBarStore.create(context, name)
                        else GroupBarStore.upsert(context, group.copy(name = name.trim().take(20)))
                        onChange(null)
                    }) { Text("保存") }
                },
                dismissButton = { TextButton(onClick = { onChange(null) }) { Text("取消") } },
            )
        }
        is GroupBarDialog.Delete -> AlertDialog(
            onDismissRequest = { onChange(null) },
            title = { Text("删除分组") },
            text = { Text("删除“${dialog.group.displayName}”及其成员设置？") },
            confirmButton = {
                TextButton(onClick = {
                    runCatching { GroupBarStore.delete(context, dialog.group.id) }
                        .onFailure { HLog.e("[Hchat:GroupBar] 删除分组失败", it) }
                    onChange(null)
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { onChange(null) }) { Text("取消") } },
        )
        is GroupBarDialog.Block -> BlockGroupDialog(context, dialog.group, onChange)
        null -> Unit
    }
}

@Composable
private fun BlockGroupDialog(context: Context, group: ChatGroup, onChange: (GroupBarDialog?) -> Unit) {
    val scope = rememberCoroutineScope()
    val settings = remember(context) { MessageBlockSettings(context) }
    var members by remember(group) { mutableStateOf<List<String>?>(null) }
    var working by remember(group) { mutableStateOf(false) }
    var error by remember(group) { mutableStateOf<String?>(null) }
    LaunchedEffect(group) {
        members = withContext(Dispatchers.IO) { GroupMembers.resolve(group) }
    }
    val ids = members.orEmpty()
    val blocked = remember(ids) { settings.quickBlockedTalkers().count { it in ids } }

    fun apply(block: Boolean) {
        if (working || ids.isEmpty()) return
        working = true
        error = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                settings.setQuickBlockedTalkers(ids.associateWith { it }, block)
            }
            working = false
            if (result.success) onChange(null) else error = "保存失败，请重试。"
        }
    }

    AlertDialog(
        onDismissRequest = { if (!working) onChange(null) },
        title = { Text("屏蔽分组消息") },
        text = {
            Column {
                when {
                    members == null -> CircularProgressIndicator()
                    ids.isEmpty() -> Text("这个分组当前没有会话。")
                    else -> Text("${group.displayName} 共 ${ids.size} 个会话，已有 $blocked 个启用屏蔽。")
                }
                error?.let { Text(it) }
            }
        },
        confirmButton = {
            TextButton(enabled = !working && members != null && ids.isNotEmpty(), onClick = { apply(true) }) {
                Text("屏蔽全部")
            }
        },
        dismissButton = {
            androidx.compose.foundation.layout.Row {
                TextButton(enabled = !working && blocked > 0, onClick = { apply(false) }) { Text("取消屏蔽") }
                TextButton(enabled = !working, onClick = { onChange(null) }) { Text("关闭") }
            }
        },
    )
}
