package t.mma.hooks.items.homesidepanel
import android.app.Activity
import android.content.SharedPreferences
import t.mma.hooks.api.core.HostEvents

object Probe {
    var activity = Activity()
    var prefs = SharedPreferences()
    var lifecycle = HostEvents("lifecycle")
    var chat = HostEvents("chat")
    var failure: String? = null
    val sentinel = IllegalStateException("optional service boundary")
    val trace = mutableListOf<String>()
    val runtimes = mutableListOf<HomeSidePanelRuntime>()
    val errors = mutableListOf<Throwable>()
    val messages = mutableListOf<String>()
    var nativeCloses = 0
    var nativeCreates = 0
    var runtimeFalse = false
    val stageActions = mutableMapOf<String, () -> Unit>()
    fun hit(stage: String) {
        trace.add(stage)
        val throwing = failure == stage
        stageActions.remove(stage)?.invoke()
        if (throwing) throw sentinel
    }
    fun reset(enabled: Boolean = false) {
        activity = Activity(); prefs = SharedPreferences(); prefs.values["enable"] = enabled
        lifecycle = HostEvents("lifecycle"); chat = HostEvents("chat")
        failure = null; trace.clear(); runtimes.clear(); errors.clear(); messages.clear()
        nativeCloses = 0; nativeCreates = 0; runtimeFalse = false; stageActions.clear()
    }
}
