package t.mma.hooks.items.tiantianmusic

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import t.mma.utils.HLog

/** Standalone DocumentsUI bridge owned by 天天动听; it does not call group-manager code. */
internal object TiantianMusicFilePicker {
    private const val REQUEST_FIRST = 0x6F30
    // Android reserves the upper bits of Activity result codes; this large lower
    // 16-bit pool lets cancelled results keep their code until the old picker exits.
    private const val REQUEST_LAST = 0x7FFF
    private const val MAX_BYTES = 64L * 1024L * 1024L
    private val nextRequest = AtomicInteger(REQUEST_FIRST)
    private val pending = ConcurrentHashMap<Int, Pending>()
    private val hookedClasses = ConcurrentHashMap.newKeySet<Class<*>>()
    private val destroyedClasses = ConcurrentHashMap.newKeySet<Class<*>>()
    private val extensions = setOf("mp3", "wav", "wave", "flac", "ogg", "oga", "opus", "m4a", "mp4", "aac", "amr", "awb", "silk", "slk", "3gp", "3gpp")

    sealed class Result {
        data class Selected(val path: String, val displayName: String = File(path).name) : Result()
        data object Cancelled : Result()
        data class Failed(val message: String) : Result()
    }

    private class Pending(activity: Activity, callback: (Result) -> Unit) {
        val activity = WeakReference(activity)
        val processing = AtomicBoolean(false)
        val callback = AtomicReference<((Result) -> Unit)?>(callback)
        fun isActive() = callback.get() != null
        fun deliver(result: Result): Boolean {
            val action = callback.getAndSet(null) ?: return false
            return runCatching { action(result) }
                .onFailure { HLog.e("[Hchat:TiantianMusic] 选择回调失败", it) }
                .isSuccess
        }
    }

    fun interface Ticket { fun cancel() }

    fun launch(activity: Activity, callback: (Result) -> Unit): Ticket {
        if (!alive(activity)) { callback(Result.Failed("当前页面已关闭")); return Ticket {} }
        if (!hookHierarchy(activity.javaClass)) { callback(Result.Failed("系统选择器回调不可用")); return Ticket {} }
        val item = Pending(activity, callback)
        val code = allocate(item) ?: run { callback(Result.Failed("请先完成当前音频选择")); return Ticket {} }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { activity.startActivityForResult(intent, code) }.onFailure {
            pending.remove(code, item)
            HLog.e("[Hchat:TiantianMusic] 打开系统选择器失败", it)
            item.deliver(Result.Failed("无法打开系统文件选择器: ${it.message.orEmpty()}"))
        }
        // Keep a cancelled request's code reserved until its result or owner destruction.
        // Otherwise a delayed DocumentsUI result could be delivered to a newer request.
        return Ticket { item.deliver(Result.Cancelled) }
    }

    fun cancelAll() {
        pending.values.toList().forEach { it.deliver(Result.Cancelled) }
    }

    private fun hookHierarchy(clazz: Class<*>): Boolean {
        var current: Class<*>? = clazz
        var result = false
        while (current != null && Activity::class.java.isAssignableFrom(current)) {
            result = hookResult(current) || result
            hookDestroy(current)
            current = current.superclass
        }
        return result
    }

    @Synchronized private fun hookResult(clazz: Class<*>): Boolean {
        if (clazz in hookedClasses) return true
        return runCatching {
            val hooks = XposedBridge.hookAllMethods(clazz, "onActivityResult", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val code = (param.args.getOrNull(0) as? Number)?.toInt() ?: return
                    val item = pending[code] ?: return
                    val owner = item.activity.get()
                    if (owner == null) { pending.remove(code, item); item.deliver(Result.Cancelled); return }
                    if (param.thisObject !== owner) return
                    if (!item.processing.compareAndSet(false, true)) return
                    if (!alive(owner) || !item.isActive()) {
                        pending.remove(code, item)
                        item.deliver(Result.Cancelled)
                        return
                    }
                    val resultCode = (param.args.getOrNull(1) as? Number)?.toInt() ?: Activity.RESULT_CANCELED
                    val data = param.args.getOrNull(2) as? Intent
                    val uri = data?.data
                    if (resultCode != Activity.RESULT_OK || uri == null) {
                        pending.remove(code, item)
                        item.deliver(Result.Cancelled)
                        return
                    }
                    runCatching { Thread({
                        val result = runCatching { copy(owner, uri) {
                            pending[code] === item && item.isActive() && alive(owner) && !Thread.currentThread().isInterrupted
                        } }.getOrElse {
                            HLog.e("[Hchat:TiantianMusic] 读取音频失败", it)
                            Result.Failed("读取音频文件失败: ${it.message.orEmpty()}")
                        }
                        try {
                            owner.runOnUiThread {
                                if (!pending.remove(code, item) || !alive(owner)) {
                                    selectedPath(result)?.let { runCatching { File(it).delete() } }
                                    item.deliver(Result.Cancelled)
                                } else if (!item.deliver(result)) {
                                    selectedPath(result)?.let { runCatching { File(it).delete() } }
                                }
                            }
                        } catch (error: Throwable) {
                            pending.remove(code, item)
                            selectedPath(result)?.let { runCatching { File(it).delete() } }
                            item.deliver(Result.Cancelled)
                            HLog.e("[Hchat:TiantianMusic] 回主线程交付失败", error)
                        }
                    }, "Hchat-TiantianMusicCopy").start() }.onFailure {
                        HLog.e("[Hchat:TiantianMusic] 启动复制失败", it)
                        pending.remove(code, item)
                        item.deliver(Result.Failed("启动音频复制失败"))
                    }
                }
            })
            if (hooks.isNotEmpty()) { hookedClasses.add(clazz); true } else false
        }.getOrElse { HLog.e("[Hchat:TiantianMusic] 安装结果回调失败", it); false }
    }

    @Synchronized private fun hookDestroy(clazz: Class<*>) {
        if (clazz in destroyedClasses) return
        runCatching {
            val hooks = XposedBridge.hookAllMethods(clazz, "onDestroy", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val activity = param.thisObject as? Activity ?: return
                    pending.entries.forEach { (code, item) ->
                        if (item.activity.get() == null || item.activity.get() === activity) {
                            if (pending.remove(code, item)) item.deliver(Result.Cancelled)
                        }
                    }
                }
            })
            if (hooks.isNotEmpty()) destroyedClasses.add(clazz)
        }.onFailure { destroyedClasses.remove(clazz); HLog.e("[Hchat:TiantianMusic] 安装销毁回调失败", it) }
    }

    private fun copy(activity: Activity, uri: Uri, isActive: () -> Boolean): Result {
        if (!isActive()) return Result.Cancelled
        if (uri.scheme != "content" && uri.scheme != "file") return Result.Failed("不支持该音频 URI")
        val resolver = activity.contentResolver
        val name = queryName(resolver, uri).ifBlank { uri.lastPathSegment.orEmpty() }
        val extension = extension(name)
        val mime = runCatching { resolver.getType(uri).orEmpty().lowercase() }.getOrDefault("")
        val safeExtension = supportedExtension(mime, extension) ?: return Result.Failed("只支持已识别的音频格式")
        val root = File(activity.cacheDir, "hchat_tiantian_music_picker")
        if (!root.isDirectory && !root.mkdirs()) return Result.Failed("无法创建音频缓存目录")
        root.listFiles()?.forEach { if (it.isFile && System.currentTimeMillis() - it.lastModified() > 24L * 60L * 60L * 1000L) runCatching { it.delete() } }
        val target = File(root, "picked_${UUID.randomUUID()}.$safeExtension")
        var complete = false
        try {
            val input = resolver.openInputStream(uri) ?: return Result.Failed("无法读取所选音频")
            input.use { source ->
                FileOutputStream(target, false).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        if (!isActive()) return Result.Cancelled
                        val read = source.read(buffer)
                        if (!isActive()) return Result.Cancelled
                        if (read < 0) break
                        if (read == 0) continue
                        total += read
                        if (total > MAX_BYTES) return Result.Failed("音频文件不能超过 64 MiB")
                        output.write(buffer, 0, read)
                    }
                }
            }
            if (!isActive()) return Result.Cancelled
            if (!target.isFile || target.length() <= 0L) return Result.Failed("所选音频文件为空")
            complete = true
            return Result.Selected(target.absolutePath, name)
        } catch (error: Throwable) {
            HLog.e("[Hchat:TiantianMusic] 复制音频失败", error)
            return Result.Failed("读取音频文件失败: ${error.message.orEmpty()}")
        } finally { if (!complete) target.delete() }
    }

    private fun allocate(item: Pending): Int? = repeatAllocate(item)
    private fun repeatAllocate(item: Pending): Int? {
        repeat(REQUEST_LAST - REQUEST_FIRST + 1) {
            val code = nextRequest.getAndUpdate { if (it >= REQUEST_LAST) REQUEST_FIRST else it + 1 }
            if (pending.putIfAbsent(code, item) == null) return code
        }
        return null
    }

    private fun queryName(resolver: android.content.ContentResolver, uri: Uri): String = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0).orEmpty() else "" }.orEmpty()
    }.getOrDefault("")

    private fun supportedExtension(mime: String, extension: String): String? {
        val clean = extension.removePrefix(".").lowercase()
        if (clean in extensions && (mime.isBlank() || mime.startsWith("audio/") || mime == "application/octet-stream")) return clean
        return when (mime) {
            "audio/mpeg", "audio/mp3" -> "mp3"; "audio/wav", "audio/x-wav" -> "wav"; "audio/flac" -> "flac"
            "audio/ogg", "audio/opus" -> if (mime.endsWith("opus")) "opus" else "ogg"; "audio/mp4", "audio/m4a", "audio/x-m4a" -> "m4a"
            "audio/aac" -> "aac"; "audio/amr" -> "amr"; "audio/amr-wb", "audio/awb" -> "awb"; "audio/x-silk", "audio/silk" -> "silk"; else -> null
        }
    }

    private fun extension(name: String): String = name.substringAfterLast('.', "")
    private fun selectedPath(result: Result): String? = (result as? Result.Selected)?.path
    private fun alive(activity: Activity): Boolean = !activity.isFinishing && (android.os.Build.VERSION.SDK_INT < 17 || !activity.isDestroyed)
}
