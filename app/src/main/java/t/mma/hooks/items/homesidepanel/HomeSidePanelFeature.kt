package t.mma.hooks.items.homesidepanel

import android.content.SharedPreferences
import t.mma.hooks.core.FeatureResourceScope
import t.mma.utils.KavaReflector
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.FeatureContext
import t.mma.ui.FeatureSettingsProvider
import t.mma.hooks.items.homesidepanel.original.HomeSidePanelNative8080

class HomeSidePanelFeature : BaseFeature() {
    private var runtime: HomeSidePanelRuntime? = null
    private var runningResources: FeatureResourceScope? = null

    override fun featureId(): String = ID

    override fun name(): String = "负一屏"

    // Install the preference owner even while the switch is off, so enabling is immediate.
    override fun isEnabled(context: FeatureContext): Boolean = true

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(
            HomeSidePanelSettingsProvider(context.hostContext())
        )
    }

    override fun onFeatureInstall(context: FeatureContext) {
        val preferences = HomeSidePanelSettings.preferences(context.hostContext())
        var active = true
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == HomeSidePanelSettings.KEY_ENABLE || key == null) {
                synchronized(this) { if (active) updateRuntime(context, preferences) }
            }
        }
        trackResource {
            synchronized(this) {
                active = false
                try {
                    preferences.unregisterOnSharedPreferenceChangeListener(listener)
                } finally {
                    stopRuntime()
                }
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        updateRuntime(context, preferences)
    }
    @Synchronized
    private fun updateRuntime(context: FeatureContext, preferences: SharedPreferences) {
        if (!preferences.getBoolean(HomeSidePanelSettings.KEY_ENABLE, HomeSidePanelSettings.DEFAULT_ENABLE)) {
            stopRuntime()
            return
        }
        if (runningResources != null) return
        val resources = FeatureResourceScope { logError("负一屏运行时释放失败", it) }
        runningResources = resources
        val isolateOptional = t.mma.hooks.items.homesidepanel.original.OriginalHomeSidePanelSettings
            .supports(context.hostContext())
        fun ownsRuntime(): Boolean = runningResources === resources && !resources.isClosed()
        fun optional(stage: String, action: () -> Unit) {
            if (isolateOptional && !ownsRuntime()) return
            try {
                action()
            } catch (error: Throwable) {
                if (!isolateOptional) throw error
                logError("负一屏可选能力启动失败 stage=$stage，保留侧栏", error)
            }
        }
        try {
            // Shared read-marker service has other consumers and is not released with this feature.
            // Legacy hosts retain their original install order and failure contract.
            if (!isolateOptional) t.mma.hooks.items.quickread.QuickMarkReadRuntime.install(context)
            val installed = HomeSidePanelRuntime(context)
            runtime = installed
            resources.register { installed.destroy(); if (runtime === installed) runtime = null }
            if (!installed.install()) {
                if (!isolateOptional || runningResources === resources) stopRuntime() else resources.close()
                return
            }
            if (isolateOptional && !ownsRuntime()) return
            optional("quick-read") {
                if (isolateOptional) t.mma.hooks.items.quickread.QuickMarkReadRuntime.install(context)
            }
            // Exact 3220 ABI owner: released with the feature, shared by its toolbar and drawer sessions.
            optional("native-data") {
                val nativeOwner = HomeSidePanelNative8080.install(context)
                resources.register { nativeOwner.close() }
            }
            optional("lifecycle-subscription") {
                t.mma.hooks.api.core.WeChatApis.lifecycle()?.let { lifecycle ->
                    registerSubscription(resources, lifecycle.subscribe { event -> installed.onActivityEvent(event) })
                }
            }
            optional("chat-subscription") {
                t.mma.hooks.api.core.WeChatApis.chatPage()?.let { chatPage ->
                    registerSubscription(resources, chatPage.subscribe { event -> installed.onChatPageChanged(event) })
                }
            }
            optional("current-activity") {
                t.mma.hooks.api.core.WeChatApis.currentActivity()?.currentActivity()?.let(installed::attach)
            }
        } catch (error: Throwable) {
            if (!isolateOptional || runningResources === resources) stopRuntime() else resources.close()
            logError("负一屏运行时启动失败", error)
        }
    }
    private fun registerSubscription(resources: FeatureResourceScope, subscription: Any?) {
        if (subscription != null) resources.register {
            KavaReflector.invoke(KavaReflector.findMethod(subscription.javaClass, "unsubscribe"), subscription)
        }
    }
    private fun stopRuntime() {
        val resources = runningResources
        runningResources = null
        resources?.close()
    }
    companion object {
        const val ID = "home_side_panel"
    }
}

private class HomeSidePanelSettingsProvider(private val context: android.content.Context) : FeatureSettingsProvider {
    override fun featureId(): String = HomeSidePanelFeature.ID
    override fun title(): String = if (t.mma.hooks.items.homesidepanel.original.OriginalHomeSidePanelSettings.supports(context)) {
        t.mma.hooks.items.homesidepanel.original.homeSidePanelModuleContext(context)
            .getString(t.mma.R.string.feature_home_side_panel_name)
    } else "负一屏"
    override fun subtitle(): String = if (t.mma.hooks.items.homesidepanel.original.OriginalHomeSidePanelSettings.supports(context)) {
        t.mma.hooks.items.homesidepanel.original.homeSidePanelModuleContext(context)
            .getString(t.mma.R.string.feature_home_side_panel_description)
    } else "微信首页右划或点头像，打开可编辑卡片负一屏"
    override fun category(): String = FeatureSettingsProvider.CATEGORY_PRACTICAL
    override fun isNewFeature(): Boolean = true
}
