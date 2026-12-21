/* Adapted from Ujhhgtg/WeKit SuperConversationPinning.kt, e09e52aabbfbf8370c1b149371821c76258c6c5d (GPL-3.0). */
package t.mma.ui.miuix

import android.app.Activity
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import t.mma.hooks.items.globalprioritypin.GlobalPriorityPinSettings
import t.mma.ui.FeatureSettingsProvider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.extra.WindowDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val SUPER_PIN_HELP = "优先级越高，在同一置顶状态内越靠前。0 为微信默认排序。"

@Composable
internal fun GlobalPriorityPinMiuixPage(
    context: Context,
    provider: FeatureSettingsProvider,
    onBack: () -> Unit
) {
    fun readSwitch() = GlobalPriorityPinSettings.read(context, includePriorities = false)
    var state by remember(context) { mutableStateOf(readSwitch()) }
    SideEffect {
        if (state.account != GlobalPriorityPinSettings.currentAccountKey()) state = readSwitch()
    }
    Reference1970Page(provider.title(), onBack) {
        if (state.account.isBlank()) {
            Text("请先登录微信，再设置对话优先级。", color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        } else {
            Reference1970Card {
                Reference1970Switch(provider.title(), provider.subtitle(), state.enabled) { checked ->
                    if (!GlobalPriorityPinSettings.setEnabled(context, state.account, checked)) {
                        Toast.makeText(context, "保存失败，请检查当前账号", Toast.LENGTH_SHORT).show()
                    }
                    state = readSwitch()
                }
            }
            if (state.enabled) {
                Text(
                    "在微信首页长按对话，选择「设置优先级」。$SUPER_PIN_HELP",
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(horizontal = 12.dp)
                )
            }
        }
    }
}

/** This is the home conversation action, not a second settings window. */
internal fun showSuperPinPriority(
    activity: Activity,
    initial: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit
): VoiceForwardMiuixDialog.DialogHandle = VoiceForwardMiuixDialog.show(activity, onDismiss) { close ->
    var priority by remember { mutableIntStateOf(initial.coerceIn(0, 10)) }
    val colors = MiuixTheme.colorScheme
    WindowDialog(show = true, title = "设置优先级", onDismissRequest = close) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("置顶优先级：$priority", color = colors.onSurface)
            Slider(
                value = priority.toFloat(),
                onValueChange = { priority = it.roundToInt().coerceIn(0, 10) },
                valueRange = 0f..10f,
                steps = 9,
                modifier = Modifier.fillMaxWidth().semantics {
                    contentDescription = "置顶优先级"
                    stateDescription = priority.toString()
                },
                colors = SliderDefaults.colors(
                    thumbColor = colors.primary, activeTrackColor = colors.primary,
                    inactiveTrackColor = colors.primary.copy(alpha = .22f),
                    activeTickColor = colors.onPrimary, inactiveTickColor = colors.primary
                )
            )
            Text(SUPER_PIN_HELP, color = colors.onSurfaceVariantSummary, fontSize = 14.sp)
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(text = "取消", modifier = Modifier.weight(1f), onClick = close)
                TextButton(text = "确定", modifier = Modifier.weight(1f), onClick = {
                    val chosen = priority
                    close()
                    onConfirm(chosen)
                })
            }
        }
    }
}
