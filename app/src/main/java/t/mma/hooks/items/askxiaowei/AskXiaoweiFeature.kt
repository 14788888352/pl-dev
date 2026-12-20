package t.mma.hooks.items.askxiaowei

import t.mma.event.Events
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.PreferenceRuntimeOwner

class AskXiaoweiFeature : BaseFeature() {
    override fun featureId() = AskXiaoweiSettings.ID
    override fun name() = "长按问小微"

    // Keep the preference listener installed even when the feature starts disabled.
    override fun isEnabled(context: FeatureContext) = true

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(AskXiaoweiSettingsProvider())
    }

    override fun onFeatureInstall(context: FeatureContext) {
        val prefs = AskXiaoweiSettings.preferences(context.hostContext())
        var schedule: (() -> Unit)? = null
        val owner = PreferenceRuntimeOwner(
            prefs = prefs,
            keys = setOf(AskXiaoweiSettings.KEY_ENABLE),
            enabled = { prefs.getBoolean(AskXiaoweiSettings.KEY_ENABLE, AskXiaoweiSettings.DEFAULT_ENABLE) },
            create = { scope ->
                val runtime = AskXiaoweiRuntime(context, scope)
                val ticket = DexInstallScheduler.installation(featureId(), name())
                val install = { ticket.schedule { scope.isClosed() || runtime.install() } }
                schedule = install
                scope.register { if (schedule === install) schedule = null }
                scope.register { ticket.close() }
                scope.register { runtime.close() }
                install()
            },
            onError = { logError("长按问小微启停失败", it) }
        )
        trackResource { owner.close() }
        owner.start()
        subscribe(Events.DexReady::class.java) { schedule?.invoke() }
    }
}
