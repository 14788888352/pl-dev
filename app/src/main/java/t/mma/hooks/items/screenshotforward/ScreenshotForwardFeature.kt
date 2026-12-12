package t.mma.hooks.items.screenshotforward

import t.mma.event.Events
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext

/** Owns only the native screenshot-forward shortcut hook, never screenshot capture. */
class ScreenshotForwardFeature : BaseFeature() {
    override fun featureId(): String = ID
    override fun name(): String = "去掉转发截图"

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(ScreenshotForwardSettingsProvider())
    }

    override fun onFeatureInstall(context: FeatureContext) {
        val runtime = ScreenshotForwardRuntime(context, ::logFeatureError)
        val ticket = DexInstallScheduler.installation(ID, name())
        trackResource { runtime.destroy() }
        trackResource { ticket.close() }
        if (!runtime.install(allowDexSearch = false)) {
            ticket.schedule { runtime.install(allowDexSearch = true) }
        }
        subscribe(Events.DexReady::class.java) {
            ticket.schedule { runtime.install(allowDexSearch = true) }
        }
    }

    private fun logFeatureError(message: String, error: Throwable?) = logError(message, error)

    companion object {
        const val ID = "hide_screenshot_forward"
    }
}
