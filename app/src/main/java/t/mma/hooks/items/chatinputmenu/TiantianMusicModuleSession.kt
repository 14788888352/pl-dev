package t.mma.hooks.items.chatinputmenu

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer
import okhttp3.OkHttpClient
import t.mma.BuildConfig
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.items.script.ScriptPluginRuntime
import t.mma.preferences.HchatStorage
import t.mma.ui.miuix.VoiceForwardMiuixDialog
import t.mma.utils.HLog

/** Owns the original ZIP panel without joining the user-script or group-manager lifecycle. */
internal class TiantianMusicModuleSession private constructor(
    private val host: Activity,
    private val targetTalker: String,
    private val preferences: SharedPreferences,
    private val voiceDir: File,
    private val script: ScriptPluginRuntime.ModuleScriptSession,
    private val allowed: () -> Boolean,
    private val current: () -> Boolean,
    private val onPickerState: (Boolean) -> Unit,
    private val onDismiss: () -> Unit
) : VoiceForwardMiuixDialog.DialogHandle {
    private val lock = Any()
    private val closed = AtomicBoolean(false)
    private val notified = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())
    private val nativeDialogs = Collections.newSetFromMap(IdentityHashMap<Dialog, Boolean>())
    private val choiceDialogs = Collections.newSetFromMap(IdentityHashMap<VoiceForwardMiuixDialog.DialogHandle, Boolean>())
    private var primaryDialog: Dialog? = null
    private var background = false
    private var picking = false

    fun show() {
        check(Looper.myLooper() == Looper.getMainLooper()) { "音乐工厂界面须在主线程打开" }
        check(isAllowed()) { "天天动听所属聊天已变化" }
        script.invoke("_0x84b0", targetTalker)
        check(isShowing()) { "音乐工厂原始界面未能打开" }
    }

    // A background chorus job can intentionally have no visible main panel.
    override fun isShowing(): Boolean = synchronized(lock) {
        !closed.get() && (background || picking || nativeDialogs.any { it.isShowing } || choiceDialogs.any { it.isShowing() })
    }

    fun isAlive(): Boolean = !closed.get() && !host.isFinishing && !host.isDestroyed
    fun isAllowed(): Boolean = isAlive() && allowed()
    fun activity(): Activity? = host.takeIf { isAllowed() }
    fun talker(): String = targetTalker
    fun voiceDirectory(): String = resourceDirectory("音频").absolutePath
    fun resourceDirectory(child: String?): File {
        val directory = File(voiceDir, child.orEmpty()).canonicalFile
        check(directory == voiceDir.canonicalFile || directory.path.startsWith(voiceDir.canonicalPath + File.separator))
        check(directory.isDirectory || directory.mkdirs())
        return directory
    }

    /** Preserve the original Builder styling/listeners, including chained show() subdialogs. */
    fun dialogBuilder(context: Context): AlertDialog.Builder = object : AlertDialog.Builder(context) {
        override fun create(): AlertDialog = super.create().also { track(it) }
        override fun show(): AlertDialog {
            val dialog = create()
            if (track(dialog)) dialog.show()
            return dialog
        }
    }

    /** Does not show/re-show a dialog or replace the original dismiss/show listeners. */
    fun track(dialog: Dialog?): Boolean {
        if (dialog == null) return false
        if (!isAllowed()) {
            runOnMain { runCatching { dialog.dismiss() } }
            return false
        }
        val added = synchronized(lock) { nativeDialogs.add(dialog) }
        if (added) dialog.window?.decorView?.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) {
                main.post {
                    synchronized(lock) { nativeDialogs.remove(dialog) }
                    settle()
                }
            }
        })
        return true
    }

    fun primary(dialog: Dialog) { synchronized(lock) { primaryDialog = dialog } }

    fun primaryDismissed(dialog: DialogInterface?) {
        synchronized(lock) {
            if (primaryDialog === dialog) primaryDialog = null
        }
        settle()
    }

    fun beginBackground() { synchronized(lock) { if (!closed.get()) background = true } }
    fun backgroundFinished() {
        synchronized(lock) { background = false }
        settle()
    }

    fun pickerState(value: Boolean) {
        synchronized(lock) { picking = value && !closed.get() }
        onPickerState(value && !closed.get())
        if (!value) settle()
    }

    /** Called after the system picker resumes even when its result was cancelled. */
    fun resume() { if (synchronized(lock) { picking }) pickerState(false) }

    private fun settle() {
        main.postDelayed({
            if (closed.get()) return@postDelayed
            val idle = synchronized(lock) {
                nativeDialogs.removeAll { !it.isShowing }
                choiceDialogs.removeAll { !it.isShowing() }
                !background && !picking && nativeDialogs.isEmpty() && choiceDialogs.isEmpty()
            }
            if (idle && notified.compareAndSet(false, true)) {
                close()
                onDismiss()
            }
        }, 300L)
    }

    fun showChoices(title: String?, summary: String?, choices: List<*>?, position: String?, callback: Consumer<Int>?): Boolean {
        if (!isAllowed() || choices.isNullOrEmpty()) return false
        runOnMain {
            if (!isAllowed()) return@runOnMain
            val reference = AtomicReference<VoiceForwardMiuixDialog.DialogHandle?>()
            val handle = VoiceForwardMiuixDialog.showChoices(
                activity = host,
                title = title.orEmpty(),
                summary = summary.orEmpty(),
                choices = choices.map { it.toString() to "" },
                onSelected = { index ->
                    if (isAllowed()) runCatching { callback?.accept(index) }
                        .onFailure { HLog.e("$TAG 歌曲选择回调失败", it) }
                },
                onDismiss = {
                    reference.get()?.let { synchronized(lock) { choiceDialogs.remove(it) } }
                    settle()
                },
                position = VoiceForwardMiuixDialog.DialogPosition.from(position)
            )
            reference.set(handle)
            synchronized(lock) { if (!closed.get()) choiceDialogs.add(handle) }
            if (!isAllowed()) handle.close()
        }
        return true
    }

    fun sendVoice(talker: String, path: String, actualSeconds: Int, shown: Int): Boolean {
        if (!isAllowed() || talker != targetTalker || actualSeconds <= 0) return false
        val source = File(path)
        if (!source.isFile) return false
        return WeChatApis.media()?.voices()?.sendPickedVoice(
            talker, source, "SILK", secondsMillis(actualSeconds), secondsMillis(shown.coerceIn(1, 60))
        ) { !closed.get() && current() } == true
    }

    fun shareMusic(talker: String, title: String?, artist: String?, url: String?, audio: String?, thumb: ByteArray?, appId: String?): Boolean {
        if (!isAllowed() || talker.isBlank()) return false
        // The original custom-card page can explicitly select a different recipient.
        return WeChatApis.media()?.files()?.shareMusic(
            talker, title.orEmpty(), artist.orEmpty(), url.orEmpty(), audio.orEmpty(), thumb, appId.orEmpty()
        ) { !closed.get() && current() } == true
    }

    fun sendXml(talker: String, xml: String): Boolean {
        if (!isAllowed() || talker.isBlank()) return false
        return WeChatApis.message()?.sender()?.sendCardXml(talker, xml) { !closed.get() && current() } == true
    }

    fun toast(message: Any?) {
        runOnMain { if (isAllowed()) Toast.makeText(host, message.toString(), Toast.LENGTH_SHORT).show() }
    }

    fun getString(key: String?, fallback: String?): String? = key?.let { preferences.all[it]?.toString() } ?: fallback
    fun getBoolean(key: String?, fallback: Boolean): Boolean = when (getString(key, null)?.lowercase(java.util.Locale.ROOT)) {
        "true", "1", "yes", "on" -> true
        "false", "0", "no", "off" -> false
        else -> fallback
    }
    fun getInt(key: String?, fallback: Int): Int = getString(key, null)?.toIntOrNull() ?: fallback
    fun getLong(key: String?, fallback: Long): Long = getString(key, null)?.toLongOrNull() ?: fallback
    fun getFloat(key: String?, fallback: Float): Float = getString(key, null)?.toFloatOrNull() ?: fallback
    fun getStringSet(key: String?, fallback: Set<String>?): Set<String> =
        (key?.let { preferences.all[it] } as? Set<*>)?.filterIsInstance<String>()?.toSet() ?: fallback.orEmpty()
    fun putString(key: String?, value: String?) { if (key != null && !closed.get()) preferences.edit().putString(key, value.orEmpty()).apply() }
    fun putBoolean(key: String?, value: Boolean) { if (key != null && !closed.get()) preferences.edit().putBoolean(key, value).apply() }
    fun putInt(key: String?, value: Int) { if (key != null && !closed.get()) preferences.edit().putInt(key, value).apply() }
    fun putLong(key: String?, value: Long) { if (key != null && !closed.get()) preferences.edit().putLong(key, value).apply() }
    fun putFloat(key: String?, value: Float) { if (key != null && !closed.get()) preferences.edit().putFloat(key, value).apply() }
    fun putStringSet(key: String?, value: Set<String>?) { if (key != null && !closed.get()) preferences.edit().putStringSet(key, value.orEmpty()).apply() }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        // Close the admission gate before dismissing a window or invoking any script callback.
        runOnMain {
            main.removeCallbacksAndMessages(null)
            val windows = synchronized(lock) {
                val result = nativeDialogs.toList() to choiceDialogs.toList()
                nativeDialogs.clear(); choiceDialogs.clear(); primaryDialog = null
                background = false; picking = false
                result
            }
            windows.second.asReversed().forEach { runCatching { it.close() }.onFailure { HLog.e("$TAG 关闭歌曲选择框失败", it) } }
            windows.first.asReversed().forEach { runCatching { it.dismiss() }.onFailure { HLog.e("$TAG 关闭原生面板失败", it) } }
            // Never call the group manager's lifecycle/backup callbacks.
            listOf("_0x848b", "_0x12a08").forEach { name ->
                runCatching { script.invoke(name) }.onFailure { HLog.e("$TAG 原脚本清理失败：$name", it) }
            }
            runCatching {
                (script.read("_0z3e49") as? OkHttpClient)?.let { client ->
                    client.dispatcher.cancelAll()
                    client.connectionPool.evictAll()
                    client.dispatcher.executorService.shutdownNow()
                }
            }.onFailure { HLog.e("$TAG 清理原脚本网络资源失败", it) }
            runCatching {
                (script.read("_0z5f08") as? Iterable<*>)?.toList()?.forEach { handle ->
                    if (handle is de.robv.android.xposed.XC_MethodHook.Unhook) handle.unhook()
                }
                (script.read("_0z5f08") as? MutableCollection<*>)?.clear()
            }.onFailure { HLog.e("$TAG 清理目录授权 Hook 失败", it) }
            runCatching { script.close() }.onFailure { HLog.e("$TAG 关闭模块脚本会话失败", it) }
            onPickerState(false)
        }
    }

    private fun runOnMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post(action)
    }

    companion object {
        private const val TAG = "[Hchat:TiantianMusic]"
        private const val ASSET_ROOT = "tiantian_music"
        private const val PREFS_NAME = "Hchat_tiantian_music_config"
        private val ASSET_NAMES = listOf("sound_tools_compat.java", "sound_payload.java", "sound-clip-helper.dex")

        /** Background preparation; show() is the only operation that creates the original UI. */
        fun prepare(context: Context, activity: Activity, classLoader: ClassLoader, talker: String,
                    isAllowed: () -> Boolean, onPickerState: (Boolean) -> Unit, onDismiss: () -> Unit,
                    isCurrent: () -> Boolean = isAllowed): TiantianMusicModuleSession {
            check(isAllowed()) { "天天动听所属聊天已变化" }
            val moduleContext = context.createPackageContext(BuildConfig.APPLICATION_ID, Context.CONTEXT_IGNORE_SECURITY)
            val root = File(context.cacheDir, "hchat_tiantian_music")
            val pluginDir = File(root, "plugin").apply { check(isDirectory || mkdirs()) }
            val cacheDir = File(root, "audio").apply { check(isDirectory || mkdirs()) }
            copyAssets(moduleContext, pluginDir)
            check(isAllowed()) { "天天动听所属聊天已变化" }
            val script = ScriptPluginRuntime.openModuleSession(context, classLoader, pluginDir, cacheDir)
            val result = TiantianMusicModuleSession(activity, talker, HchatStorage.preferences(context, PREFS_NAME),
                HchatStorage.resourceDirectory(context, "tiantian_music"), script, isAllowed, isCurrent, onPickerState, onDismiss)
            try {
                script.bind("__hchat_module_session", result)
                script.eval(BINDINGS)
                script.eval(File(pluginDir, "sound_tools_compat.java").readText(Charsets.UTF_8))
                val payload = File(pluginDir, "sound_payload.java").readText(Charsets.UTF_8)
                val patched = script.invoke("GM_S_basePatch", payload) as? String ?: error("音乐工厂兼容补丁加载失败")
                script.eval(TiantianMusicSourceAdapter.prepare(patched))
                check(isAllowed()) { "天天动听所属聊天已变化" }
                return result
            } catch (error: Throwable) {
                result.close()
                throw error
            }
        }

        private fun copyAssets(context: Context, target: File) {
            ASSET_NAMES.forEach { name ->
                val bytes = context.assets.open("$ASSET_ROOT/$name").use { it.readBytes() }
                val destination = File(target, name)
                if (!destination.isFile || !destination.readBytes().contentEquals(bytes)) {
                    val pending = File(target, "$name.tmp")
                    pending.outputStream().use { it.write(bytes) }
                    if (!pending.renameTo(destination)) {
                        pending.copyTo(destination, overwrite = true)
                        check(pending.delete()) { "移除天天动听安装暂存失败" }
                    }
                }
            }
        }

        private fun secondsMillis(seconds: Int): Int = seconds.coerceIn(1, Int.MAX_VALUE / 1000) * 1000

        private const val BINDINGS = """
            import android.app.Activity;
            String getString(String key, String fallback) { return __hchat_module_session.getString(key, fallback); }
            boolean getBoolean(String key, boolean fallback) { return __hchat_module_session.getBoolean(key, fallback); }
            int getInt(String key, int fallback) { return __hchat_module_session.getInt(key, fallback); }
            long getLong(String key, long fallback) { return __hchat_module_session.getLong(key, fallback); }
            float getFloat(String key, float fallback) { return __hchat_module_session.getFloat(key, fallback); }
            Set getStringSet(String key, Set fallback) { return __hchat_module_session.getStringSet(key, fallback); }
            void putString(String key, String value) { __hchat_module_session.putString(key, value); }
            void putBoolean(String key, boolean value) { __hchat_module_session.putBoolean(key, value); }
            void putInt(String key, int value) { __hchat_module_session.putInt(key, value); }
            void putLong(String key, long value) { __hchat_module_session.putLong(key, value); }
            void putFloat(String key, float value) { __hchat_module_session.putFloat(key, value); }
            void putStringSet(String key, Set value) { __hchat_module_session.putStringSet(key, value); }
            Activity getTopActivity() { return __hchat_module_session.activity(); }
            String getTargetTalker() { return __hchat_module_session.talker(); }
            void toast(Object message) { __hchat_module_session.toast(message); }
            boolean sendVoice(String talker, String path) { return __hchat_module_session.sendVoice(talker, path, 1, 1); }
            boolean sendVoice(String talker, String path, int seconds) { return __hchat_module_session.sendVoice(talker, path, seconds, seconds); }
            boolean sendXmlMsg(String talker, String xml) { return __hchat_module_session.sendXml(talker, xml); }
            boolean showModuleChoiceDialog(String title, String summary, List choices, Consumer callback) { return __hchat_module_session.showChoices(title, summary, choices, null, callback); }
            boolean showModuleChoiceDialog(String title, String summary, List choices, String position, Consumer callback) { return __hchat_module_session.showChoices(title, summary, choices, position, callback); }
            boolean shareMusic(String talker, String title, String artist, String url, String audioUrl, byte[] thumb, String appId) { return __hchat_module_session.shareMusic(talker, title, artist, url, audioUrl, thumb, appId); }
        """
    }
}
