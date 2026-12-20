package t.mma.hooks.api.core

import android.app.Activity

class CurrentActivity {
    var activity: Activity? = null
    fun currentActivity(): Activity? = activity
}

object WeChatApis {
    val current = CurrentActivity()
    @JvmStatic fun currentActivity(): CurrentActivity? = current
}
