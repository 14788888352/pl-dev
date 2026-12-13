package t.mma.hooks.items.mentionretaliation

import t.mma.event.Events
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.PreferenceRuntimeOwner
import t.mma.preferences.HchatStorage

class MentionRetaliationFeature : BaseFeature() {
    override fun featureId() = ID
    override fun name() = "恶意艾特反击"

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(MentionRetaliationSettingsProvider()) {
            HchatStorage.preferences(context.hostContext(), MentionRetaliationSettings.PREFS)
                .getBoolean(MentionRetaliationSettings.ENABLE, false)
        }
    }

    override fun onFeatureInstall(context: FeatureContext) {
        if (context.loadPackageParam().processName != context.loadPackageParam().packageName) return
        val prefs = HchatStorage.preferences(context.hostContext(), MentionRetaliationSettings.PREFS)
        var schedule: (() -> Unit)? = null
        val owner = PreferenceRuntimeOwner(prefs, setOf(MentionRetaliationSettings.ENABLE),
            enabled = { prefs.getBoolean(MentionRetaliationSettings.ENABLE, false) },
            create = { resources ->
                val runtime = MentionRetaliationRuntime(context.hostContext(), resources)
                val ticket = DexInstallScheduler.installation(ID, name(), DexInstallScheduler.Stage.WARMUP)
                val install = { ticket.schedule { runtime.install() } }
                schedule = install
                resources.register { if (schedule === install) schedule = null }
                resources.register { ticket.close() }
                install()
            }, onError = { logError("反艾特启停失败", it) })
        trackResource { owner.close() }
        subscribe(Events.DexReady::class.java) { schedule?.invoke() }
        owner.start()
    }

    companion object { const val ID = "mention_retaliation" }
}
