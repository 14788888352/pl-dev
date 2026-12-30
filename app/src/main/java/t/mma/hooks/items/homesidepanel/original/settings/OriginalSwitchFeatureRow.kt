// SPDX-License-Identifier: GPL-3.0-or-later
package t.mma.hooks.items.homesidepanel.original.settings

import androidx.compose.runtime.Composable
import t.mma.hooks.items.homesidepanel.original.ui.SwitchWidget

/** Exact SwitchFeature branch of WeKit SettingsActivity.FeatureRow; host binding stays outside. */
@Composable
internal fun OriginalSwitchFeatureRow(
    localizedName: String,
    localizedDescription: String,
    errorLines: List<String>,
    switchEnabled: Boolean,
    checked: Boolean,
    toggle: (Boolean) -> Unit,
) {
    SwitchWidget(
        iconPlaceholder = false,
        title = localizedName,
        description = localizedDescription,
        errorLines = errorLines,
        switchEnabled = switchEnabled,
        checked = checked,
        onCheckedChange = { toggle(it) },
    )
}
