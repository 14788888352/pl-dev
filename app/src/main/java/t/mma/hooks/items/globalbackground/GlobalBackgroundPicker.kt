// Adapted from Ujhhgtg/WeKit commit e09e52aabbfbf8370c1b149371821c76258c6c5d.
// Licensed under GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
package t.mma.hooks.items.globalbackground

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import de.robv.android.xposed.XC_MethodHook
import kotlinx.coroutines.suspendCancellableCoroutine
import t.mma.hooks.core.OwnedHooks
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/** The settings route owns this request. No permanent hooks, URI grants, Activity maps or host fragments. */
internal object GlobalBackgroundPicker {
    private val next = AtomicInteger(0x7810)

    @Suppress("DEPRECATION")
    suspend fun pick(activity: Activity): Uri? {
        check(!activity.isFinishing && !activity.isDestroyed)
        val method = checkNotNull(KavaReflector.findMethodRecursive(
            activity.javaClass, "onActivityResult", Integer.TYPE, Integer.TYPE, Intent::class.java
        ))
        val request = next.getAndUpdate { if (it >= 0x78ff) 0x7810 else it + 1 }
        val hooks = OwnedHooks { HLog.e("[Hchat:全局背景] 选图结果监听失败", it) }
        try {
            return suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation { hooks.close() }
                checkNotNull(hooks.hook(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (param.thisObject !== activity || param.args.getOrNull(0) != request || hooks.isClosed()) return
                        param.result = null
                        hooks.close()
                        val selected = if (param.args.getOrNull(1) == Activity.RESULT_OK) {
                            (param.args.getOrNull(2) as? Intent)?.data
                        } else null
                        if (continuation.isActive) continuation.resume(selected)
                    }
                }))
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                try {
                    activity.startActivityForResult(intent, request)
                } catch (_: ActivityNotFoundException) {
                    intent.action = Intent.ACTION_GET_CONTENT
                    activity.startActivityForResult(intent, request)
                }
            }
        } finally {
            hooks.close()
        }
    }
}
