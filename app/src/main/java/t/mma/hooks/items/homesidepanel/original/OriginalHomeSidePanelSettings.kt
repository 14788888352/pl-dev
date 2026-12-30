// SPDX-License-Identifier: GPL-3.0-or-later
package t.mma.hooks.items.homesidepanel.original

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import t.mma.R
import t.mma.hooks.items.homesidepanel.HomeSidePanelSettings
import t.mma.hooks.items.homesidepanel.original.settings.OriginalSwitchFeatureRow

/**
 * Binds the original switch-only feature row to Hchat's existing preference owner.
 * This is a row, not a new feature settings page or an alternate panel editor.
 * Callers must not wrap it in another clickable row or append an action chevron.
 */
internal object OriginalHomeSidePanelSettings {
    fun handles(context: Context, featureId: String): Boolean =
        featureId == "home_side_panel" && supports(context)

    /** Stable contiguous legacy runs; original rows are isolated without reordering any item. */
    fun <T> segments(items: List<T>, original: (T) -> Boolean): List<List<T>> {
        val result = mutableListOf<List<T>>()
        var pending = mutableListOf<T>()
        items.forEach { item ->
            if (original(item)) {
                if (pending.isNotEmpty()) result.add(pending)
                pending = mutableListOf()
                result.add(listOf(item))
            } else pending.add(item)
        }
        if (pending.isNotEmpty()) result.add(pending)
        return result
    }
    @Suppress("DEPRECATION")
    fun supports(context: Context): Boolean = runCatching {
        if (context.packageName != "com.tencent.mm") return@runCatching false
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.versionName == "8.0.80" && info.versionCode.toLong() == 3220L
    }.getOrDefault(false)

    fun setEnabled(context: Context, enabled: Boolean) {
        if (!supports(context)) return
        HomeSidePanelSettings.preferences(context).edit()
            .putBoolean(HomeSidePanelSettings.KEY_ENABLE, enabled).apply()
    }

    fun toggle(context: Context) {
        if (!supports(context)) return
        setEnabled(context, !HomeSidePanelSettings.enabled(context))
    }

    @Composable
    fun Row(context: Context, focus: Boolean = false) {
        if (!supports(context)) return
        val preferences = remember(context) { HomeSidePanelSettings.preferences(context) }
        var checked by remember(preferences) {
            mutableStateOf(preferences.getBoolean(HomeSidePanelSettings.KEY_ENABLE, HomeSidePanelSettings.DEFAULT_ENABLE))
        }
        DisposableEffect(preferences) {
            fun reload() {
                checked = preferences.getBoolean(HomeSidePanelSettings.KEY_ENABLE, HomeSidePanelSettings.DEFAULT_ENABLE)
            }
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == null || key == HomeSidePanelSettings.KEY_ENABLE) reload()
            }
            preferences.registerOnSharedPreferenceChangeListener(listener)
            reload()
            onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
        }
        val configuration = LocalConfiguration.current
        val localizedContext = remember(context, configuration) { homeSidePanelModuleContext(context) }
        val bringIntoView = remember { BringIntoViewRequester() }
        LaunchedEffect(focus) { if (focus) bringIntoView.bringIntoView() }
        OriginalHomeSidePanelTheme(context) {
            // CategoryDetailScreen's original row wrapper, not an additional widget inset.
            Column(Modifier.padding(horizontal = 16.dp).bringIntoViewRequester(bringIntoView)) {
                OriginalSwitchFeatureRow(
                    localizedName = localizedContext.getString(R.string.feature_home_side_panel_name),
                    localizedDescription = localizedContext.getString(R.string.feature_home_side_panel_description),
                    errorLines = emptyList(),
                    switchEnabled = true,
                    checked = checked,
                    toggle = { setEnabled(context, it) },
                )
            }
        }
    }
}
