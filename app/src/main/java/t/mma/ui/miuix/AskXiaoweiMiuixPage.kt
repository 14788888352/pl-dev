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
import androidx.compose.ui.unit.sp
import t.mma.hooks.items.askxiaowei.AskXiaoweiSettings
import t.mma.ui.FeatureSettingsProvider
import t.mma.utils.HLog
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun AskXiaoweiMiuixPage(context: Context, provider: FeatureSettingsProvider, onBack: () -> Unit) {
    var enabled by remember(context) { mutableStateOf(AskXiaoweiSettings.isEnabled(context)) }
    val scrollBehavior = MiuixScrollBehavior()
    PageScaffold(
        title = provider.title(),
        largeTitle = provider.title(),
        scrollBehavior = scrollBehavior,
        onBack = onBack,
        bottomBar = { BottomActionBar("返回", onBack) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
            state = rememberLazyListState(),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 12.dp
            )
        ) {
            item {
                SettingsCard {
                    SwitchRow(enabled, provider.title(), "长按文字消息，点“问小微＋”。选“提问”输入问题，或选“生图”描述画面。") { checked ->
                        try {
                            check(AskXiaoweiSettings.setEnabled(context, checked))
                            enabled = AskXiaoweiSettings.isEnabled(context)
                            check(enabled == checked)
                        } catch (error: Exception) {
                            HLog.e("[Hchat:AskXiaowei] 保存开关失败", error)
                            Toast.makeText(context, "开关保存失败，请重试", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            item {
                Text(
                    text = "适用于微信 8.0.78（3180）、8.0.80（3220）。当前账号需已开放小微，且文字消息的长按菜单中已有原生“问小微”。\n" +
                        "回答由微信小微展示，能否生图取决于小微的实际能力。此开关与“引用问 AI”相互独立。",
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp)
                )
            }
        }
    }
}
