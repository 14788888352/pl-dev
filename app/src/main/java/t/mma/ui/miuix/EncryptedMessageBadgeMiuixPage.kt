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
import androidx.compose.foundation.layout.padding
import t.mma.hooks.items.encryptedbadge.EncryptedMessageBadgeSettings
import t.mma.preferences.HchatStorage
import t.mma.ui.FeatureSettingsProvider
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle

@Composable
internal fun EncryptedMessageBadgeMiuixPage(
    context: Context,
    provider: FeatureSettingsProvider,
    onBack: () -> Unit
) {
    val prefs = remember { HchatStorage.preferences(context, EncryptedMessageBadgeSettings.PREFS_NAME) }
    var enabled by remember {
        mutableStateOf(prefs.getBoolean(EncryptedMessageBadgeSettings.KEY_ENABLE, EncryptedMessageBadgeSettings.DEFAULT_ENABLE))
    }
    var color by remember {
        mutableStateOf(prefs.getString(EncryptedMessageBadgeSettings.KEY_COLOR, EncryptedMessageBadgeSettings.DEFAULT_COLOR)
            ?: EncryptedMessageBadgeSettings.DEFAULT_COLOR)
    }
    val listState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior()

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
            item { SmallTitle(text = "标记显示") }
            item {
                SettingsCard {
                    SwitchRow(
                        checked = enabled,
                        title = "加密消息标记",
                        summary = "加密消息和引用中的加密内容显示小锁：收到的在右上角，发出的在左上角",
                        onCheckedChange = {
                            enabled = it
                            prefs.edit().putBoolean(EncryptedMessageBadgeSettings.KEY_ENABLE, it).apply()
                        }
                    )
                }
            }
            if (enabled) {
                item { SmallTitle(modifier = Modifier.padding(top = 10.dp), text = "外观") }
                item {
                    SettingsCard {
                        ColorPickerRow(
                            title = "锁标记颜色",
                            summary = "选择小锁的圆形底色",
                            value = color,
                            allowGradient = false,
                            onReset = {
                                color = EncryptedMessageBadgeSettings.DEFAULT_COLOR
                                prefs.edit().putString(EncryptedMessageBadgeSettings.KEY_COLOR, color).apply()
                            }
                        ) {
                            color = it
                            prefs.edit().putString(EncryptedMessageBadgeSettings.KEY_COLOR, it).apply()
                        }
                    }
                }
            }
        }
    }
}
