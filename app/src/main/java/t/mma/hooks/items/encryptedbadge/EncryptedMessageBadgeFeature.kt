package t.mma.hooks.items.encryptedbadge

import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext

class EncryptedMessageBadgeFeature : BaseFeature() {
    private var renderer: EncryptedMessageBadgeRenderer? = null

    override fun featureId(): String = ID
    override fun name(): String = "加密消息标记"

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(EncryptedMessageBadgeProvider(), enabledCheck = {
            t.mma.preferences.HchatStorage.preferences(
                context.hostContext(), EncryptedMessageBadgeSettings.PREFS_NAME
            ).getBoolean(EncryptedMessageBadgeSettings.KEY_ENABLE, EncryptedMessageBadgeSettings.DEFAULT_ENABLE)
        })
    }

    override fun onFeatureInstall(context: FeatureContext) {
        renderer = EncryptedMessageBadgeRenderer(context)
        DexInstallScheduler.schedule(ID, name()) { renderer?.install() == true }
    }

    override fun onFeatureDestroy(context: FeatureContext) {
        renderer?.close()
        renderer = null
    }

    companion object {
        const val ID = "encrypted_message_badge"
    }
}
