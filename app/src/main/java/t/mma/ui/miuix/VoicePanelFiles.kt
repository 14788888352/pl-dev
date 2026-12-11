package t.mma.ui.miuix

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.core.HookRegistry
import t.mma.hooks.items.voicepreview.VoicePanelAudioHeaders
import t.mma.media.AudioTransformBridge
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.io.File
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

/** Independent staged WAV / MP3 exports; legacy saved-library data is left untouched. */
internal object VoicePanelFiles {
    private const val REQUEST = 0x4856
    private const val LIMIT = 64L * 1024 * 1024
    private val io = Executors.newSingleThreadExecutor { task -> Thread(task, "Hchat-VoiceExport").apply { isDaemon = true } }
    private val hooked = HashSet<Method>()
    private const val STATE_TOKEN = "Hchat.voicePanel.export.token"
    private class Pending(activity: Activity, val file: File) {
        var owner = WeakReference(activity)
        val application = activity.application
        val token = UUID.randomUUID().toString()
    }
    private var pending: Pending? = null
    private val exportLifecycle = object : android.app.Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(owner: Activity, state: android.os.Bundle?) {
            restorePendingOwner(owner, state)
        }
        override fun onActivitySaveInstanceState(owner: Activity, state: android.os.Bundle) {
            savePendingOwner(owner, state)
        }
        override fun onActivityDestroyed(owner: Activity) {
            destroyPendingOwner(owner)
        }
        override fun onActivityStarted(owner: Activity) = Unit
        override fun onActivityResumed(owner: Activity) = Unit
        override fun onActivityPaused(owner: Activity) = Unit
        override fun onActivityStopped(owner: Activity) = Unit
    }
    @Synchronized private fun savePendingOwner(owner: Activity, state: android.os.Bundle) {
        pending?.takeIf { it.owner.get() === owner }?.let { state.putString(STATE_TOKEN, it.token) }
    }
    @Synchronized private fun restorePendingOwner(owner: Activity, state: android.os.Bundle?) {
        val value = pending ?: return
        if (state?.getString(STATE_TOKEN) == value.token) value.owner = WeakReference(owner)
    }
    @Synchronized private fun destroyPendingOwner(owner: Activity) {
        val value = pending ?: return
        if (value.owner.get() === owner && !owner.isChangingConfigurations) {
            clearPending()?.file?.delete()
        }
    }
    @Synchronized private fun clearPending(): Pending? {
        val value = pending ?: return null
        pending = null
        value.application.unregisterActivityLifecycleCallbacks(exportLifecycle)
        return value
    }

    fun stage(context: Context, audio: VoicePanelAudio, kind: String): File {
        require(kind == "wav" || kind == "mp3")
        val source = File(audio.sourcePath)
        check(source.isFile && source.length() in 1L..LIMIT) { "原始语音文件无效或超过 64MB" }
        val root = File(context.cacheDir, "hchat_voice_exports").apply { check(isDirectory || mkdirs()) }
        root.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000L }?.forEach { it.deleteRecursively() }
        val work = File(root, UUID.randomUUID().toString()).apply { check(mkdirs()) }
        val target = File(root, "Hchat_voice_${UUID.randomUUID()}.$kind")
        try {
            val codec = AudioTransformBridge()
            if (kind == "wav") {
                if (VoicePanelAudioHeaders.detect(File(audio.playablePath)) == "WAV") {
                    File(audio.playablePath).copyTo(target)
                } else {
                    val pcm = File(work, "audio.pcm")
                    val input = VoicePanelAudioHeaders.silkInputForCodec(source, work) ?: error("WAV 导出已取消")
                    val decoded = codec.autoToMonoPcmWithInfo(input.absolutePath, pcm.absolutePath)
                    check(decoded.code == 0 && pcm.isFile && pcm.length() in 1L..LIMIT) { "WAV 解码失败" }
                    VoicePanelAudioHeaders.writeWav(pcm, target, decoded.sampleRate)
                }
            } else if (VoicePanelAudioHeaders.detect(source) == "MP3") {
                source.copyTo(target)
            } else {
                val silk = if (VoicePanelAudioHeaders.detect(source) == "SILK") {
                    VoicePanelAudioHeaders.silkInputForCodec(source, work) ?: error("MP3 导出已取消")
                } else File(work, "audio.silk").also {
                    check(codec.autoToSilk(source.absolutePath, it.absolutePath, 24000) == 0) { "MP3 转换准备失败" }
                }
                check(codec.silkToMp3(silk.absolutePath, target.absolutePath, 24000) == 0) { "MP3 转换失败" }
            }
            check(target.isFile && target.length() in 1L..LIMIT) { "导出文件为空或过大" }
            return target
        } catch (error: Throwable) {
            target.delete(); throw error
        } finally { work.deleteRecursively() }
    }

    @Synchronized fun export(activity: Activity, staged: File, kind: String) {
        clearPending()?.file?.delete()
        try {
            var activityClass: Class<*>? = activity.javaClass
            while (activityClass != null && Activity::class.java.isAssignableFrom(activityClass)) {
                val method = KavaReflector.declaredMethods(activityClass).firstOrNull {
                    it.name == "onActivityResult" && it.parameterTypes.contentEquals(
                        arrayOf(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Intent::class.java))
                }
                if (method != null && !hooked.contains(method)) {
                    HookRegistry.get().hook(KavaReflector.accessible(method) ?: method, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val owner = param.thisObject as? Activity ?: return
                            if (param.args.getOrNull(0) != REQUEST) return
                            val request = consume(owner) ?: return
                            if (param.args.getOrNull(1) != Activity.RESULT_OK) { request.file.delete(); return }
                            val uri = (param.args.getOrNull(2) as? Intent)?.data
                            if (uri == null) { request.file.delete(); return }
                            val app = owner.applicationContext
                            io.execute {
                                val result = runCatching {
                                    val output = app.contentResolver.openOutputStream(uri, "wt") ?: error("文件创建失败")
                                    output.use { out -> request.file.inputStream().use { it.copyTo(out) } }
                                }
                                request.file.delete()
                                result.exceptionOrNull()?.let { HLog.e("[Hchat:VoicePanel] 导出音频失败", it) }
                                owner.runOnUiThread {
                                    if (!owner.isFinishing && !owner.isDestroyed) Toast.makeText(owner,
                                        if (result.isSuccess) "语音已导出" else "文件写入失败", Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    })
                    hooked.add(method)
                }
                activityClass = activityClass.superclass
            }
            check(hooked.isNotEmpty()) { "文件结果回调不可用" }
            pending = Pending(activity, staged)
            activity.application.registerActivityLifecycleCallbacks(exportLifecycle)
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = if (kind == "mp3") "audio/mpeg" else "audio/wav"
                putExtra(Intent.EXTRA_TITLE, "Hchat_voice_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.$kind")
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }.preferSystemDocumentsUi(activity)
            activity.startActivityForResult(intent, REQUEST)
        } catch (error: Throwable) {
            clearPending(); staged.delete()
            HLog.e("[Hchat:VoicePanel] 打开语音导出失败", error)
            Toast.makeText(activity, "文件选择器启动失败", Toast.LENGTH_SHORT).show()
        }
    }

    @Synchronized private fun consume(activity: Activity): Pending? {
        val value = pending ?: return null
        if (value.owner.get() !== activity) return null
        return clearPending()
    }

}
