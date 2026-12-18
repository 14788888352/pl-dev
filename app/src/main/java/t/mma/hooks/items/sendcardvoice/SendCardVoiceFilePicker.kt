package t.mma.hooks.items.sendcardvoice

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * One-shot system audio picker.
 *
 * The picker keeps the provider URI out of the WeChat send path: it copies a
 * validated audio file into cache using the system result's temporary read grant.
 * Existing persisted URI permissions belong to their original consumers.
 */
internal object SendCardVoiceFilePicker {
    // Keep this range disjoint from the existing image/document pickers
    // (0x6A10..0x6EFF, including BackgroundBeautyPicker's 0x6D10..0x6DFF).
    private const val REQUEST_FIRST = 0x6F10
    private const val REQUEST_LAST = 0x6F1F
    private val nextRequest = java.util.concurrent.atomic.AtomicInteger(REQUEST_FIRST)
    private val pending = ConcurrentHashMap<Int, Pending>()
    private val hookedClasses = ConcurrentHashMap.newKeySet<Class<*>>()
    private val destroyHookedClasses = ConcurrentHashMap.newKeySet<Class<*>>()

    private val knownExtensions = setOf(
        "amr", "awb", "silk", "slk", "spx", "speex", "mp3", "wav", "wave",
        "flac", "ogg", "oga", "opus", "m4a", "mp4", "aac", "3gp", "3gpp"
    )

    private class Pending(activity: Activity, callback: (Result) -> Unit) {
        val activity = java.lang.ref.WeakReference(activity)
        val processing = AtomicBoolean(false)
        private val callback = AtomicReference<((Result) -> Unit)?>(callback)

        fun isActive(): Boolean = callback.get() != null

        fun deliver(result: Result): Boolean {
            val action = callback.getAndSet(null) ?: return false
            action(result)
            return true
        }
    }

    sealed class Result {
        data class Selected(val path: String) : Result()
        data object Cancelled : Result()
        data class Failed(val message: String) : Result()
    }

    fun launch(activity: Activity, callback: (Result) -> Unit) {
        if (!isAlive(activity)) {
            callback(Result.Failed("当前页面已关闭"))
            return
        }
        if (!hookActivityHierarchy(activity.javaClass)) {
            callback(Result.Failed("系统文件选择结果入口不可用"))
            return
        }
        val item = Pending(activity, callback)
        val requestCode = allocateRequestCode(item)
        if (requestCode == null) {
            item.deliver(Result.Failed("请先完成仍在等待系统返回的语音选择"))
            return
        }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { activity.startActivityForResult(intent, requestCode) }
            .onFailure {
                val fallback = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "audio/*"
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runCatching {
                    activity.startActivityForResult(
                        Intent.createChooser(fallback, "选择语音文件"),
                        requestCode
                    )
                }.onFailure { error ->
                    if (pending.remove(requestCode, item)) {
                        item.deliver(Result.Failed("无法打开系统文件选择器: ${error.message.orEmpty()}"))
                    }
                }
            }
    }

    fun cancelAll() {
        pending.entries.toList().forEach { entry ->
            val item = entry.value
            item.deliver(Result.Cancelled)
            // Reserve a cancelled request until its system result or Activity
            // destruction arrives, so a late result cannot target a new picker.
            if (item.processing.get() || item.activity.get() == null) {
                pending.remove(entry.key, item)
            }
        }
    }

    private fun allocateRequestCode(item: Pending): Int? {
        repeat(REQUEST_LAST - REQUEST_FIRST + 1) {
            val candidate = nextRequest.getAndUpdate { current ->
                if (current >= REQUEST_LAST) REQUEST_FIRST else current + 1
            }
            if (pending.putIfAbsent(candidate, item) == null) return candidate
        }
        return null
    }

    private fun hookActivityHierarchy(activityClass: Class<*>): Boolean {
        var current: Class<*>? = activityClass
        var hooked = false
        while (current != null && Activity::class.java.isAssignableFrom(current)) {
            hooked = hookActivityResult(current) || hooked
            hookActivityDestroy(current)
            current = current.superclass
        }
        return hooked
    }

    @Synchronized
    private fun hookActivityResult(clazz: Class<*>): Boolean {
        if (!hookedClasses.add(clazz)) return true
        return runCatching {
            XposedBridge.hookAllMethods(clazz, "onActivityResult", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val requestCode = (param.args.getOrNull(0) as? Number)?.toInt() ?: return
                    val item = pending[requestCode] ?: return
                    val owner = item.activity.get()
                    if (owner == null || param.thisObject !== owner) {
                        if (owner == null && pending.remove(requestCode, item)) {
                            item.deliver(Result.Cancelled)
                        }
                        return
                    }
                    if (!item.processing.compareAndSet(false, true)) return
                    if (!isAlive(owner) || !item.isActive()) {
                        pending.remove(requestCode, item)
                        item.deliver(Result.Cancelled)
                        return
                    }
                    val resultCode = (param.args.getOrNull(1) as? Number)?.toInt()
                        ?: Activity.RESULT_CANCELED
                    val data = param.args.getOrNull(2) as? Intent
                    val uri = data?.data
                    if (resultCode != Activity.RESULT_OK || uri == null) {
                        if (pending.remove(requestCode, item)) item.deliver(Result.Cancelled)
                        return
                    }
                    runCatching {
                        Thread({
                            val result = runCatching {
                                copyUri(owner, uri) {
                                    pending[requestCode] === item && item.isActive() &&
                                        isAlive(owner) && !Thread.currentThread().isInterrupted
                                }
                            }.getOrElse { Result.Failed("读取语音文件失败: ${it.message.orEmpty()}") }
                            owner.runOnUiThread {
                                if (!pending.remove(requestCode, item) || !isAlive(owner)) {
                                    selectedPath(result)?.let(::deleteQuietly)
                                    item.deliver(Result.Cancelled)
                                    return@runOnUiThread
                                }
                                if (!item.deliver(result)) selectedPath(result)?.let(::deleteQuietly)
                            }
                        }, "Hchat-SendCardVoiceCopy").start()
                    }.onFailure { error ->
                        if (pending.remove(requestCode, item)) {
                            item.deliver(Result.Failed("无法读取所选语音文件: ${error.message.orEmpty()}"))
                        }
                    }
                }
            })
            true
        }.getOrElse {
            hookedClasses.remove(clazz)
            false
        }
    }

    @Synchronized
    private fun hookActivityDestroy(clazz: Class<*>) {
        if (!destroyHookedClasses.add(clazz)) return
        runCatching {
            XposedBridge.hookAllMethods(clazz, "onDestroy", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val activity = param.thisObject as? Activity ?: return
                    pending.entries.forEach { entry ->
                        val owner = entry.value.activity.get()
                        if (owner == null || owner === activity) {
                            if (pending.remove(entry.key, entry.value)) {
                                entry.value.deliver(Result.Cancelled)
                            }
                        }
                    }
                }
            })
        }.onFailure { destroyHookedClasses.remove(clazz) }
    }

    private fun copyUri(activity: Activity, uri: Uri, isActive: () -> Boolean): Result {
        if (!isActive()) return Result.Cancelled
        if (uri.scheme != "content" && uri.scheme != "file") {
            return Result.Failed("不支持该文件 URI")
        }
        val resolver = activity.contentResolver
        val displayName = queryDisplayName(resolver, uri).ifBlank { uri.lastPathSegment.orEmpty() }
        val extension = extension(displayName)
        val mime = runCatching { resolver.getType(uri)?.trim()?.lowercase() }.getOrNull().orEmpty()
        val safeExtension = supportedExtension(mime, extension)
            ?: return Result.Failed("只支持已识别的语音格式")
        if (!isActive()) return Result.Cancelled
        val directory = File(activity.cacheDir, "hchat_send_card_voice")
        if (!directory.isDirectory && !directory.mkdirs()) {
            return Result.Failed("无法创建语音缓存目录")
        }
        cleanupStaleFiles(directory)
        val file = File(directory, "voice_${UUID.randomUUID()}.$safeExtension")
        return try {
            check(isActive()) { "语音选择已取消" }
            val input = resolver.openInputStream(uri)
            if (input == null) {
                deleteQuietly(file)
                return Result.Failed("无法读取所选语音文件")
            }
            input.use { source ->
                FileOutputStream(file, false).use { target ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        check(isActive()) { "语音选择已取消" }
                        val count = source.read(buffer)
                        check(isActive()) { "语音选择已取消" }
                        if (count < 0) break
                        if (count == 0) continue
                        target.write(buffer, 0, count)
                    }
                    target.flush()
                }
            }
            check(isActive()) { "语音选择已取消" }
            if (!file.isFile || file.length() <= 0L) {
                deleteQuietly(file)
                Result.Failed("所选语音文件为空")
            } else {
                Result.Selected(file.absolutePath)
            }
        } catch (error: Throwable) {
            deleteQuietly(file)
            if (!isActive()) Result.Cancelled
            else Result.Failed("读取语音文件失败: ${error.message.orEmpty()}")
        }
    }

    private fun queryDisplayName(resolver: android.content.ContentResolver, uri: Uri): String {
        return runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else ""
            }.orEmpty()
        }.getOrDefault("")
    }

    private fun supportedExtension(mime: String, extension: String): String? {
        val cleanExt = extension.trim().lowercase().removePrefix(".")
        if (cleanExt in knownExtensions && (mime.isEmpty() || mime.startsWith("audio/") || mime == "application/octet-stream")) {
            return cleanExt
        }
        val mimeExt = when (mime) {
            "audio/amr" -> "amr"
            "audio/amr-wb", "audio/awb" -> "awb"
            "audio/x-silk", "audio/silk" -> "silk"
            "audio/spx", "audio/x-speex" -> "spx"
            "audio/mpeg", "audio/mp3" -> "mp3"
            "audio/wav", "audio/x-wav" -> "wav"
            "audio/flac", "audio/x-flac" -> "flac"
            "audio/ogg", "audio/opus" -> if (mime.endsWith("opus")) "opus" else "ogg"
            "audio/mp4", "audio/x-m4a", "audio/m4a" -> "m4a"
            "audio/aac" -> "aac"
            "audio/3gpp", "audio/3gp" -> "3gp"
            else -> null
        }
        return mimeExt ?: cleanExt.takeIf { it in knownExtensions && mime.startsWith("audio/") }
    }

    private fun extension(name: String): String {
        val clean = name.substringAfterLast('/', name).substringAfterLast('\\', name)
        val dot = clean.lastIndexOf('.')
        return if (dot >= 0 && dot < clean.length - 1) clean.substring(dot + 1) else ""
    }

    private fun selectedPath(result: Result): String? =
        (result as? Result.Selected)?.path

    private fun deleteQuietly(path: String) {
        runCatching { File(path).delete() }
    }

    private fun deleteQuietly(file: File) {
        runCatching { file.delete() }
    }

    private fun cleanupStaleFiles(directory: File) {
        val cutoff = System.currentTimeMillis() - CACHE_MAX_AGE_MS
        directory.listFiles()?.forEach { file ->
            if (file.isFile && file.name.startsWith("voice_") && file.lastModified() < cutoff) {
                deleteQuietly(file)
            }
        }
    }

    private fun isAlive(activity: Activity): Boolean =
        !activity.isFinishing && (android.os.Build.VERSION.SDK_INT < 17 || !activity.isDestroyed)

    private const val CACHE_MAX_AGE_MS = 24L * 60L * 60L * 1000L
}
