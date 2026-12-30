package t.mma.ui.miuix

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import t.mma.hooks.items.homesidepanel.original.OriginalHomeSidePanelSettings
import t.mma.hooks.items.homesidepanel.original.homeSidePanelModuleContext

/** Compose's View accessibility delegate reads its Context resources, outside CompositionLocals. */
internal fun settingsComposeViewContext(activity: Activity): Context =
    if (OriginalHomeSidePanelSettings.supports(activity)) SettingsComposeResourceContext(activity) else activity

/** Keep window/services/storage owned by the host while module resource IDs use their own table. */
private class SettingsComposeResourceContext(private val host: Activity) : ContextWrapper(host) {
    private data class ModuleSnapshot(val configuration: Configuration, val context: Context)

    private fun moduleSnapshot() = ModuleSnapshot(
        Configuration(host.resources.configuration), homeSidePanelModuleContext(host),
    )

    private var snapshot = moduleSnapshot()

    @Synchronized
    private fun currentModuleContext(): Context {
        if (snapshot.configuration != host.resources.configuration) {
            // Publish a complete generation only after module construction and validation succeed.
            snapshot = moduleSnapshot()
        }
        return snapshot.context
    }

    override fun getResources(): Resources = currentModuleContext().resources
    override fun getAssets(): AssetManager = currentModuleContext().assets
    override fun getTheme(): Resources.Theme = currentModuleContext().theme
}
