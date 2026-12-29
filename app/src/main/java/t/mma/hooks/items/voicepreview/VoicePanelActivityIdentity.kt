package t.mma.hooks.items.voicepreview

import android.app.Activity
import android.app.Application
import android.content.Context

/** Context aliases belong to this host only when they share its actual Application. */
internal class VoicePanelActivityIdentity(context: Context, private val allowContextAlias: Boolean) {
    private val packageName = context.packageName
    private val application = if (allowContextAlias) context.applicationContext as? Application else null

    fun allows(activity: Activity): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        if (!allowContextAlias) return activity.packageName == packageName
        val host = application ?: return false
        return packageName.startsWith("com.tencent.mm") && activity.packageName.startsWith("com.tencent.mm") &&
            activity.application === host
    }
}
