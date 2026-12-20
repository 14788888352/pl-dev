@file:Suppress("UNUSED_PARAMETER")

package t.mma.ui.miuix

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.ScrollBehavior

@Composable fun PageScaffold(title: String, largeTitle: String, scrollBehavior: ScrollBehavior,
    onBack: (() -> Unit)?, bottomBar: @Composable (Any) -> Unit, content: @Composable (PaddingValues) -> Unit) {}
@Composable fun BottomActionBar(primaryText: String, onPrimaryClick: () -> Unit, secondaryText: String?,
    onSecondaryClick: (() -> Unit)?, middleText: String?, onMiddleClick: (() -> Unit)?) {}
@Composable fun SettingsCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {}
@Composable fun SwitchRow(checked: Boolean, title: String, summary: String, enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit) {}
@Composable fun InsetDivider(start: Dp = 16.dp) {}
@Composable fun InfoRow(label: String, value: String, onClick: (() -> Unit)? = null) {}
