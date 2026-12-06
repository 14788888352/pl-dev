package t.mma.hooks.items.floatingchat

import android.app.Activity
import android.content.Intent
import android.net.Uri
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Routes the system photo picker result back to the owning quick-reply dialog. */
internal class FriendDirectPickerBridge : AutoCloseable {
    private data class Pending(val activity: WeakReference<Activity>, val callback: (String?) -> Unit)
    private val pending = ConcurrentHashMap<Int, Pending>()
    private val hookedClasses = ConcurrentHashMap.newKeySet<Class<*>>()
    private val hooks = mutableListOf<XC_MethodHook.Unhook>()
    private var closed = false

    override fun close() {
        closed = true
        pending.clear()
        hooks.toList().forEach { handle -> runCatching { handle.unhook() } }
        hooks.clear()
        hookedClasses.clear()
    }

    fun pickImage(activity: Activity, callback: (String?) -> Unit) {
        if (closed || !FriendDirectDialogs.isUsable(activity)) return
        hook(activity.javaClass)
        val code = allocateCode()
        pending[code] = Pending(WeakReference(activity), callback)
        val open = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { activity.startActivityForResult(open, code) }.onFailure {
            val fallback = Intent.createChooser(
                Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, "选择图片"
            )
            runCatching { activity.startActivityForResult(fallback, code) }
                .onFailure { pending.remove(code)?.callback?.invoke(null) }
        }
    }

    private fun hook(activityClass: Class<*>) {
        var current: Class<*>? = activityClass
        while (current != null && Activity::class.java.isAssignableFrom(current)) {
            val target = current
            if (hookedClasses.add(target)) runCatching {
                hooks.addAll(XposedBridge.hookAllMethods(target, "onActivityResult", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (closed) return
                        val code = param.args.getOrNull(0) as? Int ?: return
                        val request = pending[code] ?: return
                        val activity = request.activity.get()
                        if (activity == null || param.thisObject !== activity || !pending.remove(code, request)) return
                        val resultCode = param.args.getOrNull(1) as? Int ?: Activity.RESULT_CANCELED
                        val data = param.args.getOrNull(2) as? Intent
                        val uri = data?.data
                        if (resultCode != Activity.RESULT_OK || uri == null) {
                            activity.runOnUiThread {
                                if (!closed) FriendDirectDialogs.guard("取消相册回调") { request.callback(null) }
                            }
                            return
                        }
                        Thread({
                            val path = runCatching { materialize(activity, uri) }.getOrNull()
                            activity.runOnUiThread {
                                if (!closed && FriendDirectDialogs.isUsable(activity))
                                    FriendDirectDialogs.guard("相册回调") { request.callback(path) }
                            }
                        }, "Hchat-FriendPhotoPicker").apply { priority = Thread.MIN_PRIORITY }.start()
                    }
                }))
            }.onFailure { hookedClasses.remove(target) }
            current = current.superclass
        }
    }

    private fun materialize(activity: Activity, uri: Uri): String {
        val root = File(activity.cacheDir, "hchat_friend_direct").apply { mkdirs() }
        val file = File(root, "reply_${System.currentTimeMillis()}.jpg")
        activity.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(file, false).use { output -> input.copyTo(output) }
        } ?: error("图片读取失败")
        require(file.isFile && file.length() > 0L)
        return file.absolutePath
    }

    private fun allocateCode(): Int {
        repeat(REQUEST_END - REQUEST_START) {
            val code = nextCode.updateAndGet { if (it >= REQUEST_END) REQUEST_START else it + 1 }
            if (!pending.containsKey(code)) return code
        }
        val first = pending.keys.minOrNull() ?: REQUEST_START
        pending.remove(first)?.callback?.invoke(null)
        return first
    }

    companion object {
        private const val REQUEST_START = 0x7A10
        private const val REQUEST_END = 0x7AFF
        private val nextCode = AtomicInteger(REQUEST_START)
    }
}
