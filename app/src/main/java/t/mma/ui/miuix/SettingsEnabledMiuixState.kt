package t.mma.ui.miuix

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SettingsEnabledLoader

/** A missing snapshot means loading, never “zero enabled features”. Disposal cancels delivery. */
@Composable
internal fun rememberSettingsEnabledProviders(
    refreshKey: Any? = Unit,
    enabled: Boolean = true
): State<List<FeatureSettingsProvider>?> = produceState<List<FeatureSettingsProvider>?>(
    initialValue = null,
    key1 = refreshKey,
    key2 = enabled
) {
    value = null
    if (enabled) value = SettingsEnabledLoader.load()
}
