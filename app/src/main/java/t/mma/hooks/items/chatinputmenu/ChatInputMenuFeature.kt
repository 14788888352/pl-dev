package t.mma.hooks.items.chatinputmenu

import android.content.SharedPreferences
import t.mma.event.Events
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.FeatureResourceScope
import t.mma.hooks.items.script.ScriptSendButtonHook

class ChatInputMenuFeature : BaseFeature() {
    private var runtime: ChatInputMenuRuntime? = null
    private var runningResources: FeatureResourceScope? = null

    override fun featureId(): String = ChatInputMenuSettings.ID

    override fun name(): String = "聊天输入栏菜单"

    // The feature-specific preference starts and stops the runtime; always
    // install its preference listener so older global keys cannot block it.
    override fun isEnabled(context: FeatureContext): Boolean = true

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(ChatInputMenuSettingsProvider())
    }

    override fun onFeatureInstall(context: FeatureContext) {
        val preferences = ChatInputMenuSettings.preferences(context.hostContext())
        var active = true
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            synchronized(this) {
                if (active) runCatching {
                    if (key == null || key == ChatInputMenuSettings.KEY_CARD || key == ChatInputMenuSettings.KEY_VOICE ||
                        key == ChatInputMenuSettings.KEY_MUSIC) {
                        runtime?.cancelOpenMenu()
                    }
                    if (key == null || key == ChatInputMenuSettings.KEY_ENABLE) updateRuntime(context, preferences)
                }.onFailure { logError("输入栏长按菜单开关更新失败", it) }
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
        subscribe(Events.DexReady::class.java) {
            synchronized(this) {
                if (active) updateRuntime(context, preferences)
            }
        }
        updateRuntime(context, preferences, propagateFailure = true)
    }

    @Synchronized
    private fun updateRuntime(
        context: FeatureContext,
        preferences: SharedPreferences,
        propagateFailure: Boolean = false
    ) {
        if (!isEnabled(preferences) || !ChatInputMenuRuntime.isSupportedHost()) {
            stopRuntime()
            return
        }
        scheduleSendButtonHook(context)
        if (runningResources != null) return

        val resources = FeatureResourceScope { logError("输入栏长按菜单资源释放失败", it) }
        runningResources = resources
        try {
            val installed = ChatInputMenuRuntime(context.hostContext(), ::logError)
            runtime = installed
            resources.register { installed.destroy(); if (runtime === installed) runtime = null }
            installed.install()
        } catch (error: Throwable) {
            stopRuntime()
            if (propagateFailure) throw error
            logError("输入栏长按菜单启动失败", error)
        }
    }

    private fun isEnabled(preferences: SharedPreferences): Boolean = runCatching {
        preferences.getBoolean(ChatInputMenuSettings.KEY_ENABLE, ChatInputMenuSettings.DEFAULT_ENABLE)
    }.getOrDefault(ChatInputMenuSettings.DEFAULT_ENABLE)

    private fun stopRuntime() {
        val resources = runningResources
        runningResources = null
        resources?.close()
    }

    private fun scheduleSendButtonHook(context: FeatureContext) {
        DexInstallScheduler.schedule(
            "shared:send_button",
            "聊天发送按钮",
            stage = DexInstallScheduler.Stage.WARMUP
        ) {
            ScriptSendButtonHook.install(context)
        }
    }
}
