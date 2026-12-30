// SPDX-License-Identifier: GPL-3.0-or-later
// Theme parity with WeKit e09e52a (InjectedUiTheme / SeedResolver).
package t.mma.hooks.items.homesidepanel.original

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import t.mma.hooks.items.monetengine.MonetEngineSettings

@Composable
internal fun OriginalHomeSidePanelTheme(context: Context, content: @Composable () -> Unit) {
    // InjectedUiTheme follows the host's system night mode, not the module Settings override.
    val dark = isSystemInDarkTheme()
    val options = remember(context) { MonetEngineSettings.read(MonetEngineSettings.preferences(context)) }
    val scheme = remember(context, dark, options) {
        MonetEngineSettings.materialScheme(
            MonetEngineSettings.customSeed(context, dark, options), dark,
            options.palette, options.effectiveColorSpec,
        )
    }
    MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive(), content = content)
}
