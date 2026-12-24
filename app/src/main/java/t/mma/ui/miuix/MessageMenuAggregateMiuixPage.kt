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
import top.yukonga.miuix.kmp.basic.SmallTitle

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
    val supportsAppearance = remember(context) { MessageMenuAggregateSettings.supportsAppearance(context) }
    var appearance by remember(prefs, supportsAppearance) {
        mutableStateOf(if (supportsAppearance) MessageMenuAggregateSettings.appearance(prefs)
            else MessageMenuAggregateSettings.Appearance())
    }
    var savedAppearance by remember(prefs) { mutableStateOf(appearance) }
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

    fun updateAppearance(next: MessageMenuAggregateSettings.Appearance) {
        // An incomplete manual edit stays a draft without blocking another palette's save.
        fun completed(value: String, previous: String): String =
            if (value.isBlank()) "" else MessageMenuAggregateSettings.normalizeColor(value).ifEmpty { previous }
        val normalized = MessageMenuAggregateSettings.Appearance(
            completed(next.panel, savedAppearance.panel),
            completed(next.moduleCapsule, savedAppearance.moduleCapsule),
            completed(next.pluginCapsule, savedAppearance.pluginCapsule),
            completed(next.foreground, savedAppearance.foreground)
        )
        if (normalized == savedAppearance) {
            appearance = next
            return
        }
        val saved = try {
            MessageMenuAggregateSettings.setAppearance(context, normalized).also {
                if (!it) HLog.e("[Hchat:MessageMenuAggregate] 保存菜单外观失败")
            }
        } catch (error: Throwable) {
            HLog.e("[Hchat:MessageMenuAggregate] 保存菜单外观失败", error)
            false
        }
        if (saved) {
            appearance = next
            savedAppearance = normalized
        } else {
            appearance = savedAppearance
            Toast.makeText(context, "保存失败，请重试", Toast.LENGTH_SHORT).show()
        }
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
            if (enabled && supportsAppearance) {
                item { SmallTitle(text = "菜单外观") }
                item {
                    SettingsCard {
                        InfoRow("双列胶囊与功能分区", "模块功能和插件功能分区显示，各自按双列排列。选择颜色后立即保存，下次打开菜单生效；手动输入完整色值后保存，留空或重置跟随日夜与莫奈。")
                        InsetDivider()
                        ColorPickerRow("菜单面板颜色", "点击打开调色板", appearance.panel,
                            allowGradient = false, onReset = { updateAppearance(appearance.copy(panel = "")) }) {
                            updateAppearance(appearance.copy(panel = it))
                        }
                        InsetDivider()
                        ColorPickerRow("模块胶囊颜色", "模块自带功能的背景", appearance.moduleCapsule,
                            allowGradient = false, onReset = { updateAppearance(appearance.copy(moduleCapsule = "")) }) {
                            updateAppearance(appearance.copy(moduleCapsule = it))
                        }
                        InsetDivider()
                        ColorPickerRow("插件胶囊颜色", "脚本插件功能的背景", appearance.pluginCapsule,
                            allowGradient = false, onReset = { updateAppearance(appearance.copy(pluginCapsule = "")) }) {
                            updateAppearance(appearance.copy(pluginCapsule = it))
                        }
                        InsetDivider()
                        ColorPickerRow("文字与图标颜色", "留空保留原图标颜色", appearance.foreground,
                            allowGradient = false, onReset = { updateAppearance(appearance.copy(foreground = "")) }) {
                            updateAppearance(appearance.copy(foreground = it))
                        }
                    }
                }
            }
        }
    }
}
