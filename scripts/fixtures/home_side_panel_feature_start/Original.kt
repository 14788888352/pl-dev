package t.mma.hooks.items.homesidepanel.original
import android.content.Context
import t.mma.hooks.items.homesidepanel.Probe
object HomeSidePanelNative8080 {
    fun install(context: t.mma.hooks.core.FeatureContext): AutoCloseable {
        Probe.hit("native")
        Probe.nativeCreates++
        return AutoCloseable { Probe.nativeCloses++; Probe.trace.add("native.close") }
    }
}
object OriginalHomeSidePanelSettings {
    fun supports(context: Context): Boolean {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return context.packageName == "com.tencent.mm" && info.versionName == "8.0.80" && info.versionCode == 3220
    }
}
fun homeSidePanelModuleContext(context: Context) = context
