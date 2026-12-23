package t.mma.hooks.items.messagemenuaggregate

import t.mma.event.Events
import t.mma.hooks.api.message.SingleMessageMenuAggregateApi
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.FeatureResourceScope
import t.mma.hooks.core.PreferenceRuntimeOwner
import t.mma.hooks.items.hidemenu.HideChatMenuSettings
import t.mma.hooks.items.messagemenuextension.MessageMenuGridBindings
import t.mma.hooks.items.script.ScriptMenuDispatcher
import t.mma.utils.HLog

class MessageMenuAggregateFeature : BaseFeature() {
    override fun featureId() = MessageMenuAggregateSettings.ID
    override fun name() = "消息长按菜单项合并展示"

    // The dedicated preference owns this runtime's switch.
    override fun isEnabled(context: FeatureContext): Boolean = true

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(MessageMenuAggregateSettingsProvider())
    }

    override fun onFeatureInstall(context: FeatureContext) {
        val prefs = MessageMenuAggregateSettings.preferences(context.hostContext())
        var schedule: (() -> Unit)? = null
        val owner = PreferenceRuntimeOwner(
            prefs = prefs,
            keys = setOf(MessageMenuAggregateSettings.KEY_ENABLE),
            enabled = { prefs.getBoolean(MessageMenuAggregateSettings.KEY_ENABLE, MessageMenuAggregateSettings.DEFAULT_ENABLE) },
            create = { resources ->
                val runtime = MessageMenuAggregateRuntime(context, resources)
                val ticket = DexInstallScheduler.installation(featureId(), name())
                val install = {
                    ticket.schedule { if (resources.isClosed()) true else runtime.install() }
                }
                schedule = install
                resources.register { if (schedule === install) schedule = null }
                resources.register { ticket.close() }
                resources.register { runtime.destroy() }
                install()
            },
            onError = { logError("消息长按菜单聚合启停失败", it) }
        )
        trackResource { owner.close() }
        owner.start()
        subscribe(Events.DexReady::class.java) { schedule?.invoke() }
    }
}

private class MessageMenuAggregateRuntime(
    private val context: FeatureContext,
    private val resources: FeatureResourceScope
) {
    private var handle: AutoCloseable? = null
    private var iconBinding: AutoCloseable? = null

    @Synchronized
    fun install(): Boolean {
        if (resources.isClosed()) return true
        if (handle != null) {
            if (iconBinding == null) iconBinding = MessageMenuGridBindings.acquireIcon(context)
            return iconBinding != null
        }
        val logger: (String, Throwable?) -> Unit = { message, error -> HLog.e("[Hchat:MessageMenuAggregate] $message", error) }
        val hidePrefs = HideChatMenuSettings.preferences(context.hostContext())
        val resourceFallback80 = MessageMenuAggregateSettings.savesImmediately(context.hostContext())
        val installed = SingleMessageMenuAggregateApi.install(
            context = context,
            excludedTitles = {
                if (!hidePrefs.getBoolean(HideChatMenuSettings.KEY_ENABLE, HideChatMenuSettings.DEFAULT_ENABLE)) {
                    emptySet()
                } else {
                    HideChatMenuSettings.parseTitles(
                        hidePrefs.getString(HideChatMenuSettings.KEY_TITLES, HideChatMenuSettings.DEFAULT_TITLES)
                    )
                }
            },
            ownsScriptItem = { ScriptMenuDispatcher.ownsMessageMenuItem(it) },
            showDialog = MessageMenuAggregateDialog::show,
            createGroupIcon = {
                val resource = {
                    context.moduleContext().resources.getDrawable(t.mma.R.drawable.hchat_message_menu_plugin, null).mutate()
                }
                if (resourceFallback80) MessageMenuAggregateIcon.load(
                    context.hostContext().resources.displayMetrics.density, resource, logger
                ) else resource()
            },
            logger = logger
        ) ?: return false
        handle = installed
        iconBinding = MessageMenuGridBindings.acquireIcon(context)
        if (iconBinding == null) HLog.e("[Hchat:MessageMenuAggregate] 原生菜单图标绑定未就绪，将由安装重试恢复")
        return iconBinding != null
    }

    @Synchronized
    fun destroy() {
        runCatching { handle?.close() }
            .onFailure { HLog.e("[Hchat:MessageMenuAggregate] 聚合 Hook 释放失败", it) }
        handle = null
        runCatching { iconBinding?.close() }
            .onFailure { HLog.e("[Hchat:MessageMenuAggregate] 原生菜单图标绑定释放失败", it) }
        iconBinding = null
    }
}
