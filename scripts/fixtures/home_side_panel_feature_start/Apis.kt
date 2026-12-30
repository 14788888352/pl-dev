package t.mma.hooks.api.core
import android.app.Activity
import t.mma.hooks.items.homesidepanel.Probe

class Subscription(private val owner: HostEvents, val callback: (Any) -> Unit) {
    var closes = 0
    fun unsubscribe() { closes++; owner.listeners.remove(this); Probe.trace.add("${owner.stage}.unsubscribe") }
}
class HostEvents(val stage: String) {
    val listeners = mutableListOf<Subscription>()
    fun subscribe(callback: (Any) -> Unit): Subscription { Probe.hit(stage); return Subscription(this, callback).also { listeners.add(it) } }
}
class Current { fun currentActivity(): Activity { Probe.hit("current"); return Probe.activity } }
class Version {
    fun versionName() = Probe.activity.packageManager.info.versionName
    fun versionCode() = Probe.activity.packageManager.info.versionCode.toLong()
}
object WeChatApis {
    fun lifecycle() = Probe.lifecycle
    fun chatPage() = Probe.chat
    fun currentActivity() = Current()
    fun version() = Version()
}
