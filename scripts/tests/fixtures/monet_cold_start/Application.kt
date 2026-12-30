package android.app

import android.content.ComponentCallbacks
import android.content.Context
import android.content.SharedPreferences
import android.content.TestSharedPreferences
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Bundle
import java.io.File

open class Application(
    override val cacheDir: File = createCache(),
) : Context() {
    private val preferences = LinkedHashMap<String, SharedPreferences>()
    override val resources: Resources = Resources()
    private val activityCallbacks = LinkedHashSet<ActivityLifecycleCallbacks>()
    private val componentCallbacks = LinkedHashSet<ComponentCallbacks>()
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = synchronized(preferences) {
        preferences.getOrPut(name) { TestSharedPreferences() }
    }
    fun registerActivityLifecycleCallbacks(callback: ActivityLifecycleCallbacks) { activityCallbacks += callback }
    fun unregisterActivityLifecycleCallbacks(callback: ActivityLifecycleCallbacks) { activityCallbacks -= callback }
    fun registerComponentCallbacks(callback: ComponentCallbacks) { componentCallbacks += callback }
    fun unregisterComponentCallbacks(callback: ComponentCallbacks) { componentCallbacks -= callback }
    fun resume(activity: Activity) = activityCallbacks.toList().forEach { it.onActivityResumed(activity) }
    fun destroy(activity: Activity) = activityCallbacks.toList().forEach { it.onActivityDestroyed(activity) }
    fun configurationChanged() = componentCallbacks.toList().forEach { it.onConfigurationChanged(Configuration()) }
    fun lifecycleCallbackCount(): Int = activityCallbacks.size
    interface ActivityLifecycleCallbacks {
        fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?)
        fun onActivityStarted(activity: Activity)
        fun onActivityResumed(activity: Activity)
        fun onActivityPaused(activity: Activity)
        fun onActivityStopped(activity: Activity)
        fun onActivitySaveInstanceState(activity: Activity, outState: Bundle)
        fun onActivityDestroyed(activity: Activity)
    }
    companion object { @JvmStatic fun getProcessName() = process; var process = "com.tencent.mm"; private fun createCache(): File = kotlin.io.path.createTempDirectory("monet-runtime").toFile() }
}

open class Activity(application: Application) : android.content.ContextWrapper(application) {
    val window: Window = Window()
    var isFinishing: Boolean = false
    var isDestroyed: Boolean = false
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = baseContext.getSharedPreferences(name, mode)
    override fun toString(): String = javaClass.name
}
