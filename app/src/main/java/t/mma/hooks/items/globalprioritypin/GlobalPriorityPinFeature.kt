package t.mma.hooks.items.globalprioritypin

import t.mma.event.Events
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext

class GlobalPriorityPinFeature : BaseFeature() {
    private var runtime: GlobalPriorityPinRuntime? = null
    private var installation: DexInstallScheduler.Installation? = null

    override fun featureId(): String = GlobalPriorityPinSettings.ID

    override fun name(): String = "超级对话置顶"

    // Keep the entry available for live switching, including the first (empty) account.
    override fun isEnabled(context: FeatureContext): Boolean = true

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(GlobalPriorityPinSettingsProvider())
    }

    override fun onFeatureInstall(context: FeatureContext) {
        val installed = GlobalPriorityPinRuntime(context)
        runtime = installed
        val ticket = DexInstallScheduler.installation(
            GlobalPriorityPinSettings.ID,
            name(),
            stage = DexInstallScheduler.Stage.BRIDGE
        )
        installation = ticket
        trackResource {
            ticket.close()
            installed.destroy()
            if (runtime === installed) runtime = null
            if (installation === ticket) installation = null
        }
        ticket.schedule { runtime?.install() == true }
        subscribe(Events.DexReady::class.java) {
            ticket.schedule { runtime?.install() == true }
        }
    }

    override fun onFeatureDestroy(context: FeatureContext) {
        installation?.close()
        installation = null
        runtime?.destroy()
        runtime = null
    }
}
