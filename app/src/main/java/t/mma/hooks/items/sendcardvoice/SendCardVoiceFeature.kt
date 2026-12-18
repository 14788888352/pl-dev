package t.mma.hooks.items.sendcardvoice

import t.mma.event.Events
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.FeatureContext

/** Adds the two explicit send actions to the already mounted Hchat chat toolbar. */
class SendCardVoiceFeature : BaseFeature() {
    override fun featureId(): String = SendCardVoiceSettings.ID

    override fun name(): String = "发送名片和语音文件"

    // The dedicated preference and toolbar setting control presentation/actions.
    override fun isEnabled(context: FeatureContext): Boolean = true

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(SendCardVoiceSettingsProvider())
    }

    override fun onFeatureInstall(context: FeatureContext) {
        val preferences = SendCardVoiceSettings.preferences(context.hostContext())
        val runtime = SendCardVoiceRuntime(context, ::logRuntimeError)
        trackResource {
            runCatching {
                preferences.unregisterOnSharedPreferenceChangeListener(runtime.preferenceListener)
            }
            runtime.destroy()
        }
        preferences.registerOnSharedPreferenceChangeListener(runtime.preferenceListener)
        runtime.install()
        subscribe(Events.DexReady::class.java) { runtime.refresh() }
    }

    private fun logRuntimeError(message: String, throwable: Throwable?) {
        logError(message, throwable)
    }
}
