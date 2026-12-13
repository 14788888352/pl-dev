package t.mma.ui

import android.content.Context
import t.mma.ui.miuix.MiuixSettingsPage
import t.mma.utils.HLog

object SettingsUI {
    @JvmStatic
    fun show(context: Context) {
        val trace = SettingsOpenTrace.begin()
        try {
            MiuixSettingsPage.showTraced(context, trace)
        } catch (error: Throwable) {
            trace.close()
            HLog.e("[Hchat:SettingsOpen] 设置入口初始化失败", error)
        }
    }

    @JvmStatic
    fun showScriptPluginAgent(context: Context) {
        MiuixSettingsPage.showScriptPluginAgent(context)
    }

    @JvmStatic
    fun showFeature(context: Context, featureId: String): Boolean {
        return MiuixSettingsPage.showFeature(context, featureId)
    }
}
