package android.app

import android.content.res.Resources
import android.content.res.ResourcesImpl
import java.lang.ref.WeakReference

class Info(val sourceDir: String, val splitSourceDirs: Array<String>, val dataDir: String) {
    var packageName = "com.tencent.mm"
}
class Application(val applicationInfo: Info, val resources: Resources) {
    val assets get() = resources.impl.assets
}
class Activity(val resources: Resources, val baseContext: Application)
class Instrumentation {
    fun callActivityOnCreate(activity: Activity, state: Any?) = Unit
    fun callActivityOnCreate(activity: Activity, state: Any?, persistent: Any?) = Unit
}
class ResourcesManager {
    companion object { @JvmStatic val instance = ResourcesManager() }
    var mLock: Any? = Any()
    val mResourceImpls = mutableMapOf<Int, WeakReference<ResourcesImpl>>()
}
