package t.mma.hooks.items.groupautomute

import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.PreferenceRuntimeOwner

class GroupAutoMuteFeature : BaseFeature() {
    override fun featureId(): String = ID

    override fun name(): String = "加入群聊自动免打扰"

    // The dedicated preference below is the runtime switch; always install the
    // preference owner so users can re-enable it after restoring older config.
    override fun isEnabled(context: FeatureContext): Boolean = true

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(GroupAutoMuteSettingsProvider()) {
            GroupAutoMuteSettings.isEnabled(context.hostContext())
        }
        runCatching { GroupAutoMuteSettings.removeLegacyState(context.hostContext()) }
            .onFailure { logError("清理旧版群聊免打扰状态失败", it) }
    }

    override fun onFeatureInstall(context: FeatureContext) {
        val preferences = GroupAutoMuteSettings.preferences(context.hostContext())
        val owner = PreferenceRuntimeOwner(
            prefs = preferences,
            keys = setOf(GroupAutoMuteSettings.KEY_ENABLE),
            enabled = { GroupAutoMuteSettings.isEnabled(context.hostContext()) },
            create = { resources ->
                val runtime = GroupAutoMuteRuntime(context, ::logError)
                resources.register(runtime::destroy)
                val ticket = DexInstallScheduler.installation(ID, name())
                resources.register(ticket::close)
                ticket.schedule(runtime::install)
            },
            onError = { logError("群聊自动免打扰启停失败", it) }
        )
        trackResource { owner.close() }
        owner.start()
    }

    companion object {
        const val ID = "group_auto_mute"
    }
}
