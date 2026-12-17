package t.mma.hooks.items.foldedheader

import android.os.Build
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.FeatureContext

/** A native-page compatibility fix, independent of background/floating/group-bar toggles. */
class FoldedHeaderFeature : BaseFeature() {
    override fun featureId(): String = "native_folded_header_fix"
    override fun name(): String = "原生折叠聊天标题兼容"
    override fun isEnabled(context: FeatureContext): Boolean = true

    override fun onFeatureInstall(context: FeatureContext) {
        if (Build.VERSION.SDK_INT < 30) return
        val host = context.hostContext()
        if (host.packageName != "com.tencent.mm") return
        val info = host.packageManager.getPackageInfo(host.packageName, 0)
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        val profile = FoldedHeaderHostProfile.from(info.versionName.orEmpty(), code) ?: return
        if (profile.homeWriterName == null) return
        val current = FoldedHeaderRuntime(context.hostClassLoader(), profile)
        trackResource { current.close() }
        if (!current.install()) current.close()
    }
}
