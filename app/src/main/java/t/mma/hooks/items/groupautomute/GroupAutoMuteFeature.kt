package t.mma.hooks.items.groupautomute

import java.util.concurrent.atomic.AtomicReference
import t.mma.event.Events
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.ui.WeChatLifecycleApi
import t.mma.hooks.core.BaseFeature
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
            GroupAutoMuteSettings.isEnabled(context.hostContext()) &&
                GroupAutoMuteRuntime.isHostSupported(
                    runCatching { WeChatApis.runtime().version()?.current() }.getOrNull()
                )
        }
        runCatching { GroupAutoMuteSettings.statePreferences(context.hostContext()) }
            .onFailure { logError("迁移群聊自动免打扰运行状态失败", it) }
    }

    override fun onFeatureInstall(context: FeatureContext) {
        val preferences = GroupAutoMuteSettings.preferences(context.hostContext())
        val current = AtomicReference<GroupAutoMuteRuntime?>()
        val owner = PreferenceRuntimeOwner(
            prefs = preferences,
            keys = setOf(GroupAutoMuteSettings.KEY_ENABLE),
            enabled = {
                preferences.getBoolean(
                    GroupAutoMuteSettings.KEY_ENABLE,
                    GroupAutoMuteSettings.DEFAULT_ENABLE
                )
            },
            create = { resources ->
                val runtime = GroupAutoMuteRuntime(context, ::logError)
                current.set(runtime)
                resources.register {
                    try {
                        runtime.destroy()
                    } finally {
                        current.compareAndSet(runtime, null)
                    }
                }
                runtime.install()
            },
            onError = { logError("群聊自动免打扰启停失败", it) },
            restartOnChange = false
        )
        trackResource { owner.close() }
        owner.start()
        val lifecycleSubscription = AtomicReference<WeChatLifecycleApi.Subscription?>()
        fun observeLifecycle() {
            if (lifecycleSubscription.get() != null) return
            val next = WeChatApis.lifecycle()?.subscribe { event ->
                if (event.isResume() &&
                    (event.activityName.endsWith("LauncherUI") || event.isChatting())
                ) {
                    current.get()?.install()
                }
            } ?: return
            if (!lifecycleSubscription.compareAndSet(null, next)) next.unsubscribe()
        }
        observeLifecycle()
        trackResource { lifecycleSubscription.getAndSet(null)?.unsubscribe() }
        subscribe(Events.DexReady::class.java) {
            owner.refresh()
            current.get()?.install()
            observeLifecycle()
        }
    }

    companion object {
        const val ID = "group_auto_mute"
    }
}
