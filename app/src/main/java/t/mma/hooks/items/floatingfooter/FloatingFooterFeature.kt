/* Adapted from Ujhhgtg/WeKit, FloatingChatFooter.kt @ e09e52aabbfbf8370c1b149371821c76258c6c5d.
 * GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt. */
package t.mma.hooks.items.floatingfooter

import android.content.Context
import android.content.SharedPreferences
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.FeatureContext
import t.mma.preferences.HchatStorage
import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider

object FloatingFooterSettings {
    const val PREFS_NAME = "Hchat_floating_footer_config"

    internal fun preferences(context: Context): SharedPreferences = HchatStorage.preferences(context, PREFS_NAME)

    fun enabled(context: Context): Boolean = preferences(context).all[FooterConfig.ENABLED] == true
}

class FloatingFooterSettingsProvider : SimpleFeatureSettingsProvider(
    FloatingFooterFeature.ID, "悬浮输入框", "将聊天输入框改为悬浮卡片形式，带有圆角、阴影和侧边距",
    FeatureSettingsProvider.CATEGORY_PRACTICAL,
)

class FloatingFooterFeature : BaseFeature() {
    override fun featureId() = ID
    override fun name() = "悬浮输入框"
    override fun isEnabled(context: FeatureContext) = true // Keep the preferences listener for hot enable.

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(FloatingFooterSettingsProvider()) {
            FloatingFooterSettings.enabled(context.hostContext())
        }
    }

    override fun onFeatureInstall(context: FeatureContext) {
        val process = context.loadPackageParam()
        if (process.processName != process.packageName) return
        val runtime = FooterRuntime(context)
        trackResource { runtime.close() }
        runtime.start()
    }

    companion object {
        const val ID = "floating_footer"
    }
}
