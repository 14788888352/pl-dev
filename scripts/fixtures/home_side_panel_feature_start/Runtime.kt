package t.mma.hooks.items.homesidepanel
import android.app.Activity
import t.mma.hooks.core.FeatureContext

/** Rendering is a boundary in this Feature-only suite, with actual owner counters. */
class HomeSidePanelRuntime(context: FeatureContext) {
    var installs = 0; var destroys = 0; var attached = 0
    var activityEvents = 0; var chatEvents = 0
    init { Probe.runtimes.add(this) }
    fun install(): Boolean {
        if (destroys > 0) return false
        installs++
        val returnFalse = Probe.runtimeFalse
        Probe.hit("runtime")
        return !returnFalse
    }
    fun destroy() { destroys++; Probe.trace.add("runtime.destroy") }
    fun attach(activity: Activity) { if (destroys == 0) { attached++; Probe.trace.add("runtime.attach") } }
    fun onActivityEvent(event: Any) { if (destroys == 0) activityEvents++ }
    fun onChatPageChanged(event: Any) { if (destroys == 0) chatEvents++ }
}
