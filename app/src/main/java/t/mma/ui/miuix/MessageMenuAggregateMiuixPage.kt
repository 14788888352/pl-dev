package t.mma.ui.miuix

import android.content.Context
import android.widget.Toast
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
import t.mma.hooks.items.messagemenuaggregate.MessageMenuAggregateSettings
import t.mma.ui.FeatureSettingsProvider
import t.mma.utils.HLog
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior

@Composable
internal fun MessageMenuAggregateMiuixPage(
    context: Context,
    provider: FeatureSettingsProvider,
    onBack: () -> Unit
) {
    val prefs = remember { MessageMenuAggregateSettings.preferences(context) }
    val savesImmediately = remember(context) { MessageMenuAggregateSettings.savesImmediately(context) }
    var enabled by remember {
        mutableStateOf(prefs.getBoolean(MessageMenuAggregateSettings.KEY_ENABLE, MessageMenuAggregateSettings.DEFAULT_ENABLE))
    }
    val listState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior()

    fun saveEnabled(checked: Boolean): Boolean = try {
        MessageMenuAggregateSettings.setEnabled(context, checked).also { saved ->
            if (!saved) HLog.e("[Hchat:MessageMenuAggregate] 保存菜单聚合开关失败")
        }
    } catch (error: Throwable) {
        HLog.e("[Hchat:MessageMenuAggregate] 保存菜单聚合开关失败", error)
        false
    }

    PageScaffold(
        title = provider.title(),
        largeTitle = provider.title(),
        scrollBehavior = scrollBehavior,
        onBack = onBack.takeIf { savesImmediately },
        bottomBar = {
            if (!savesImmediately) BottomActionBar(
                "保存设置",
                {
                    val saved = saveEnabled(enabled)
                    Toast.makeText(context, if (saved) "设置已保存" else "保存失败，请重试", Toast.LENGTH_SHORT).show()
                },
                "返回",
                onBack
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
            item {
                SwitchRow(
                    enabled,
                    "合并展示 Hchat 菜单项",
                    (if (savesImmediately) "开关立即保存，下次长按消息时生效。" else "修改后点击底部保存设置。") +
                        "长按消息后，点“${t.mma.hooks.api.message.SingleMessageMenuAggregateApi.GROUP_TITLE}”即可在弹窗中选择操作。微信原有菜单项保持原样，关闭后模块操作也会直接显示。",
                    onCheckedChange = { checked ->
                        if (!savesImmediately || saveEnabled(checked)) {
                            enabled = checked
                        } else {
                            Toast.makeText(context, "保存失败，请重试", Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            }
        }
    }
}
