"""Execute production voice-export and player lifecycle regressions with JVM doubles.

No Gradle, JNI, device or Compose runtime. VoicePanelFiles.kt is compiled whole;
player initialization/paused/resumed/destroyed behavior comes from verbatim
production callback/function blocks, never a copied foreground state machine.
Set VOICE_TEST_JAVA / VOICE_TEST_KOTLIN_LIB (or JAVA_HOME / KOTLIN_LIB_DIR)
to override the cached toolchain.
"""
from pathlib import Path
import os
import re
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
TOOLCHAIN = ROOT.parents[1] / '.toolchain'
JAVA_HOME = os.environ.get('JAVA_HOME', '').strip()
JAVA = (os.environ.get('VOICE_TEST_JAVA') or
        (str(Path(JAVA_HOME) / 'bin' / ('java.exe' if os.name == 'nt' else 'java')) if JAVA_HOME else '') or
        shutil.which('java') or str(TOOLCHAIN / 'jdk-21.0.13+9/bin/java.exe'))
LIB_VALUE = os.environ.get('KOTLIN_LIB_DIR') or os.environ.get('VOICE_TEST_KOTLIN_LIB')
LIB = Path(LIB_VALUE) if LIB_VALUE else next((TOOLCHAIN / 'gradle-home/wrapper/dists/gradle').glob('*/gradle-*/lib'))
STDLIB = next(LIB.glob('kotlin-stdlib-*.jar'))
JSON_JAR = os.environ.get('JSON_JAR', '').strip()
MAIN = ROOT / 'app/src/main/java/t/mma'


def production_block(text, anchor):
    """Return one complete Kotlin braced block, respecting strings/comments."""
    start = text.index(anchor)
    first = text.index('{', start + len(anchor) - 1)
    depth, index = 0, first
    while index < len(text):
        if text.startswith('//', index):
            end = text.find('\n', index)
            index = len(text) if end < 0 else end + 1
            continue
        if text.startswith('/*', index):
            end = text.find('*/', index + 2)
            if end < 0:
                raise AssertionError('Unterminated Kotlin comment')
            index = end + 2
            continue
        if text[index] in ('"', "'"):
            quote = text[index]
            if text.startswith('"""', index):
                end = text.find('"""', index + 3)
                if end < 0:
                    raise AssertionError('Unterminated Kotlin raw string')
                index = end + 3
                continue
            index += 1
            while index < len(text):
                if text[index] == '\\':
                    index += 2
                elif text[index] == quote:
                    index += 1
                    break
                else:
                    index += 1
            continue
        if text[index] == '{':
            depth += 1
        elif text[index] == '}':
            depth -= 1
            if depth == 0:
                return text[start:index + 1]
        index += 1
    raise AssertionError(f'Unterminated Kotlin block: {anchor}')


STUBS = {
    'Context.kt': r'''package android.content
import java.io.File
open class Context {
    val cacheDir get() = File(System.getProperty("voice.lifecycle.root"), "cache").apply { mkdirs() }
    open val applicationContext: Context get() = this
    val contentResolver = ContentResolver()
}
class ContentResolver {
    var fail = false
    fun openOutputStream(uri: android.net.Uri, mode: String): java.io.OutputStream? {
        if (fail) error("injected output failure")
        return uri.file.outputStream()
    }
}
class Intent(val action: String = "") {
    var data: android.net.Uri? = null
    var type: String = ""
    fun addCategory(value: String) = this
    fun addFlags(value: Int) = this
    fun putExtra(key: String, value: String) = this
    companion object {
        const val ACTION_CREATE_DOCUMENT = "create-document"
        const val CATEGORY_OPENABLE = "openable"
        const val EXTRA_TITLE = "title"
        const val FLAG_GRANT_WRITE_URI_PERMISSION = 2
    }
}
interface SharedPreferences {
    fun getBoolean(key: String, default: Boolean): Boolean
    fun edit(): Editor
    interface Editor { fun putBoolean(key: String, value: Boolean): Editor; fun apply() }
}
''',
    'Bundle.kt': r'''package android.os
class Bundle {
    private val values = mutableMapOf<String, String?>()
    fun putString(key: String, value: String?) { values[key] = value }
    fun getString(key: String): String? = values[key]
    fun isEmpty() = values.isEmpty()
}
''',
    'Uri.kt': r'''package android.net
class Uri(val file: java.io.File)
''',
    'Activity.kt': r'''package android.app
import android.os.Bundle
import android.content.Intent
open class Application: android.content.Context() {
    interface ActivityLifecycleCallbacks {
        fun onActivityCreated(owner: Activity, state: Bundle?)
        fun onActivityStarted(owner: Activity)
        fun onActivityResumed(owner: Activity)
        fun onActivityPaused(owner: Activity)
        fun onActivityStopped(owner: Activity)
        fun onActivitySaveInstanceState(owner: Activity, state: Bundle)
        fun onActivityDestroyed(owner: Activity)
    }
    val callbacks = linkedSetOf<ActivityLifecycleCallbacks>()
    fun registerActivityLifecycleCallbacks(value: ActivityLifecycleCallbacks) { check(callbacks.add(value)) }
    fun unregisterActivityLifecycleCallbacks(value: ActivityLifecycleCallbacks) { check(callbacks.remove(value)) }
    fun created(owner: Activity, state: Bundle?) = callbacks.toList().forEach { it.onActivityCreated(owner, state) }
    fun save(owner: Activity, state: Bundle) = callbacks.toList().forEach { it.onActivitySaveInstanceState(owner, state) }
    fun destroy(owner: Activity) { owner.isDestroyed = true; callbacks.toList().forEach { it.onActivityDestroyed(owner) } }
}
open class Activity(val application: Application = Application()): android.content.Context() {
    override val applicationContext get() = application
    var isFinishing = false
    var isDestroyed = false
    var isChangingConfigurations = false
    var failLaunch = false
    var windowFocus = true
    fun hasWindowFocus() = windowFocus
    var launches = 0
    open fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {}
    fun startActivityForResult(intent: Intent, request: Int) {
        if (failLaunch) error("injected launch failure")
        launches++
    }
    fun runOnUiThread(task: Runnable) { task.run() }
    companion object { const val RESULT_OK = -1; const val RESULT_CANCELED = 0 }
}
''',
    'Toast.kt': r'''package android.widget
class Toast(private val text: String) {
    fun show() { shown += text }
    companion object {
        val shown = mutableListOf<String>()
        const val LENGTH_LONG = 1
        const val LENGTH_SHORT = 0
        fun makeText(context: android.content.Context, text: String, duration: Int) = Toast(text)
    }
}
''',
    'Xposed.kt': r'''package de.robv.android.xposed
open class XC_MethodHook {
    open fun afterHookedMethod(param: MethodHookParam) {}
    class MethodHookParam(val thisObject: Any?, val args: Array<Any?>)
    class Unhook
}
''',
    'Hook.kt': r'''package t.mma.hooks.core
import java.lang.reflect.Method
import de.robv.android.xposed.XC_MethodHook
object HookRegistry {
    private val hooks = linkedMapOf<Method, XC_MethodHook>()
    fun get() = this
    fun hook(method: Method, callback: XC_MethodHook): XC_MethodHook.Unhook {
        check(hooks.put(method, callback) == null) { "duplicate result hook" }
        return XC_MethodHook.Unhook()
    }
    fun result(owner: android.app.Activity, request: Int, result: Int, data: android.content.Intent?) {
        hooks.toList().filter { (method, _) -> method.declaringClass.isInstance(owner) }
            .forEach { (_, callback) -> callback.afterHookedMethod(
                XC_MethodHook.MethodHookParam(owner, arrayOf(request, result, data))) }
    }
}
''',
    'Reflect.kt': r'''package t.mma.utils
object KavaReflector {
    fun declaredMethods(type: Class<*>?) = type?.declaredMethods?.toList().orEmpty()
    fun accessible(method: java.lang.reflect.Method?) = method?.apply { isAccessible = true }
}
object HLog {
    val errors = mutableListOf<Throwable>()
    fun e(message: String, error: Throwable) { errors += error }
}
''',
    'Codec.kt': r'''package t.mma.media
class AudioTransformBridge {
    class Result(val code: Int, val sampleRate: Int)
    fun autoToMonoPcmWithInfo(input: String, output: String): Result = error("unused codec")
    fun autoToSilk(input: String, output: String, rate: Int): Int = error("unused codec")
    fun silkToMp3(input: String, output: String, rate: Int): Int = error("unused codec")
}
''',
    'Headers.kt': r'''package t.mma.hooks.items.voicepreview
object VoicePanelAudioHeaders {
    fun detect(file: java.io.File) = "MP3"
    fun writeWav(pcm: java.io.File, target: java.io.File, rate: Int) { error("unused codec") }
}
''',
    'Storage.kt': r'''package t.mma.preferences
object HchatStorage {
    fun storageDir(context: android.content.Context) = java.io.File(context.cacheDir, "storage").apply { mkdirs() }
    fun preferences(context: android.content.Context, name: String): android.content.SharedPreferences = error("unused preferences")
}
''',
    'Json.kt': r'''package org.json
class JSONObject(text: String = "") {
    fun put(key: String, value: Any?) = this
    fun getString(key: String): String = error("unused saved library")
    fun optString(key: String, default: String = "") = default
    fun optInt(key: String) = 0
    fun optLong(key: String) = 0L
}
''',
    'Ui.kt': r'''package t.mma.ui.miuix
import android.app.Activity
fun android.content.Intent.preferSystemDocumentsUi(context: android.content.Context) = this
class VoicePanelAudio(val playablePath: String, val sourcePath: String, val realDurationMillis: Int,
    val format: String, val sampleRate: Int, val sourceBytes: Long)
object VoiceForwardMiuixDialog {
    fun showListChoices(activity: Activity, title: String, summary: String,
        choices: List<Pair<String, String>>, onSelected: (Int) -> Unit,
        onDismiss: () -> Unit, searchable: Boolean) {}
}
object VoicePreviewPanelDialog {
    fun show(activity: Activity, declared: Int, sender: String, sentAt: Long, takeover: Boolean,
        onTakeoverChanged: (Boolean) -> Unit, prepareAudio: () -> VoicePanelAudio?, onDismiss: () -> Unit) {}
}
''',
    'Media.kt': r'''package android.media
class MediaPlayer {
    var starts = 0
    var pauses = 0
    var failStart = false
    private var prepared: ((MediaPlayer) -> Unit)? = null
    fun setOnPreparedListener(callback: ((MediaPlayer) -> Unit)?) { prepared = callback }
    fun prepared() { prepared!!(this) }
    fun start() { if (failStart) error("injected player start failure"); starts++ }
    fun pause() { pauses++ }
}
''',
}


def player_fixture():
    source = (MAIN / 'ui/miuix/VoicePreviewPanelDialog.kt').read_text(encoding='utf-8')
    foreground = re.search(r'val foreground = remember\s*\{[^\n]+\}', source)
    if foreground is None:
        raise AssertionError('Production foreground state is missing')
    prepared = production_block(source, 'media.setOnPreparedListener {')
    pause = production_block(source, 'fun pause() {')
    callbacks = production_block(source, 'val callbacks = object : android.app.Application.ActivityLifecycleCallbacks {')
    return '''package t.mma.ui.miuix
import android.app.Activity
import android.media.MediaPlayer
import t.mma.utils.HLog
import java.util.concurrent.atomic.AtomicBoolean
class PlayerLifecycleFixture(val activity: Activity) {
    fun <T> remember(block: () -> T): T = block()
    var disposed = false
    var ready = false
    var playing = false
    var failure = ""
    var closes = 0
    val media = MediaPlayer()
    val player: MediaPlayer? = media
    fun close() { closes++ }
    FOREGROUND
    init { PREPARED }
    PAUSE
    CALLBACKS
}
'''.replace('FOREGROUND', foreground.group()).replace('PREPARED', prepared).replace('PAUSE', pause).replace('CALLBACKS', callbacks)


TEST = r'''package t.mma.ui.miuix
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import t.mma.hooks.core.HookRegistry
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

private class Host(app: Application): Activity(app) {
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
    }
}
private const val REQUEST = 0x4856
private fun flushIo() {
    val field = VoicePanelFiles::class.java.getDeclaredField("io").apply { isAccessible = true }
    (field.get(VoicePanelFiles) as ExecutorService).submit {}.get(5, TimeUnit.SECONDS)
}
fun main(args: Array<String>) {
    val root = File(args[0]).apply { mkdirs() }
    val app = Application()
    fun staged(name: String): File = File(root, "$name.mp3").apply { writeText("payload:$name") }
    fun result(owner: Activity, code: Int = Activity.RESULT_OK, target: File? = null, request: Int = REQUEST) {
        HookRegistry.result(owner, request, code, target?.let { Intent().apply { data = Uri(it) } })
        flushIo()
    }
    // Normal export writes exactly once, then unregisters request-owned lifecycle state.
    val normal = Host(app)
    val first = staged("normal")
    val firstOut = File(root, "normal.out")
    VoicePanelFiles.export(normal, first, "mp3")
    check(normal.launches == 1 && app.callbacks.size == 1)
    result(normal, target = firstOut)
    check(firstOut.readText() == "payload:normal" && !first.exists() && app.callbacks.isEmpty())
    firstOut.writeText("preserved")
    result(normal, target = firstOut)
    check(firstOut.readText() == "preserved")

    // Unrelated Activity / request / saved state must never consume or adopt a pending export.
    val owner = Host(app)
    val other = Host(app)
    val guarded = staged("owner")
    val guardedOut = File(root, "owner.out")
    VoicePanelFiles.export(owner, guarded, "mp3")
    result(other, target = guardedOut)
    result(owner, target = guardedOut, request = REQUEST + 1)
    val otherState = Bundle(); app.save(other, otherState)
    check(otherState.isEmpty())
    app.created(other, Bundle())
    app.destroy(other)
    check(guarded.exists() && !guardedOut.exists() && app.callbacks.size == 1)
    result(owner, Activity.RESULT_CANCELED)
    check(!guarded.exists() && app.callbacks.isEmpty())

    // Exact saved-state token moves ownership across config recreation; the old instance is stale.
    val old = Host(app)
    val saved = staged("rotation")
    val savedOut = File(root, "rotation.out")
    VoicePanelFiles.export(old, saved, "mp3")
    val state = Bundle(); app.save(old, state)
    check(!state.isEmpty()) { "pending export token missing from saved state" }
    old.isChangingConfigurations = true
    app.destroy(old)
    check(saved.exists() && app.callbacks.size == 1)
    val recreated = Host(app)
    app.created(recreated, state)
    result(old, target = savedOut)
    check(saved.exists() && !savedOut.exists()) { "stale owner consumed recreated request" }
    result(recreated, target = savedOut)
    check(savedOut.readText() == "payload:rotation" && !saved.exists() && app.callbacks.isEmpty())

    // A second recreation and old-destroy-after-new-created ordering retain the active request.
    val a = Host(app)
    val chained = staged("twice")
    VoicePanelFiles.export(a, chained, "wav")
    val aState = Bundle(); app.save(a, aState)
    val b = Host(app); app.created(b, aState)
    app.destroy(a)
    check(chained.exists())
    val bState = Bundle(); app.save(b, bState)
    b.isChangingConfigurations = true; app.destroy(b)
    val c = Host(app); app.created(c, bState)
    result(c, Activity.RESULT_CANCELED)
    check(!chained.exists() && app.callbacks.isEmpty())

    // Final destruction cleans staged files; config destruction waits for recreation instead.
    val gone = Host(app)
    val abandoned = staged("destroy")
    VoicePanelFiles.export(gone, abandoned, "mp3")
    app.destroy(gone)
    check(!abandoned.exists() && app.callbacks.isEmpty())

    // Replacement cancels the old request; its old Bundle token cannot hijack the new owner.
    val replacedOwner = Host(app)
    val replaced = staged("replaced")
    VoicePanelFiles.export(replacedOwner, replaced, "mp3")
    val staleState = Bundle(); app.save(replacedOwner, staleState)
    val activeOwner = Host(app)
    val active = staged("replacement")
    VoicePanelFiles.export(activeOwner, active, "mp3")
    check(!replaced.exists() && active.exists() && app.callbacks.size == 1)
    val impostor = Host(app); app.created(impostor, staleState)
    result(impostor, Activity.RESULT_CANCELED)
    check(active.exists())
    result(activeOwner) // RESULT_OK with no URI still cleans the pending request.
    check(!active.exists() && app.callbacks.isEmpty())

    // Launcher and destination failures also release pending state and temporary files.
    val fail = Host(app).apply { failLaunch = true }
    val badLaunch = staged("launch-failure")
    VoicePanelFiles.export(fail, badLaunch, "mp3")
    check(!badLaunch.exists() && app.callbacks.isEmpty())
    val ioOwner = Host(app)
    val badOutput = staged("io-failure")
    VoicePanelFiles.export(ioOwner, badOutput, "mp3")
    app.contentResolver.fail = true
    result(ioOwner, target = File(root, "failed.out"))
    app.contentResolver.fail = false
    check(!badOutput.exists() && app.callbacks.isEmpty())
    check(t.mma.utils.HLog.errors.size == 2) { "expected only injected launch/output failures" }
    println("PASS full VoicePanelFiles: normal/repeated result; exact owner/request; saved token recreation; stale token; two rotations; cancel/null URI; final destroy; replacement; launch/output failures; staged cleanup and callback release")

    // Execute actual production onPrepared / pause / complete lifecycle callback object.
    val host = Host(app)
    val foreign = Host(app)
    host.windowFocus = false
    val initiallyHidden = PlayerLifecycleFixture(host)
    initiallyHidden.media.prepared()
    check(initiallyHidden.ready && !initiallyHidden.playing && initiallyHidden.media.starts == 0)
    host.windowFocus = true
    val front = PlayerLifecycleFixture(host)
    front.media.prepared()
    check(front.ready && front.playing && front.media.starts == 1)
    front.callbacks.onActivityPaused(foreign)
    check(front.foreground.get() && front.playing && front.media.pauses == 0)
    front.callbacks.onActivityPaused(host)
    check(!front.foreground.get() && !front.playing && front.media.pauses == 1)
    front.callbacks.onActivityResumed(foreign)
    check(!front.foreground.get())

    val late = PlayerLifecycleFixture(host)
    late.callbacks.onActivityPaused(host) // file parse and/or prepareAsync still pending
    late.media.prepared()
    check(late.ready && !late.playing && late.media.starts == 0) { "late prepared started audio in background" }
    late.callbacks.onActivityResumed(host)
    check(late.foreground.get() && late.media.starts == 0) { "resume alone must not start audio" }
    late.media.prepared()
    check(late.ready && late.playing && late.media.starts == 1)
    late.callbacks.onActivityDestroyed(foreign); check(late.closes == 0)
    late.callbacks.onActivityDestroyed(host); check(late.closes == 1)
    val disposed = PlayerLifecycleFixture(host).apply { disposed = true }
    disposed.media.prepared()
    check(!disposed.ready && !disposed.playing && disposed.media.starts == 0)
    val broken = PlayerLifecycleFixture(host)
    broken.media.failStart = true; broken.media.prepared()
    check(broken.failure.isNotBlank() && !broken.playing)
    println("PASS verbatim player callbacks: foreground autoplay; pause; late prepared stays silent; foreign owner ignored; resume guard; destroy; disposed/error callbacks")
}
'''


def main():
    with tempfile.TemporaryDirectory(prefix='.voice-lifecycle-test-', dir=ROOT) as temporary:
        target = Path(temporary)
        (target / 'classes').mkdir()
        for name, content in {**STUBS, 'PlayerLifecycle.kt': player_fixture(), 'Test.kt': TEST}.items():
            (target / name).write_text(content, encoding='utf-8')
        sources = [*target.glob('*.kt'), MAIN / 'ui/miuix/VoicePanelFiles.kt',
                   MAIN / 'hooks/items/voicepreview/VoicePreviewSettings.kt']
        subprocess.run([JAVA, '-Xmx384m', '-cp', str(LIB / '*'),
                        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                        '-classpath', str(STDLIB), '-d', str(target / 'classes'), *map(str, sources)],
                       check=True, timeout=90)
        subprocess.run([JAVA, '-Dvoice.lifecycle.root=' + str(target / 'files'), '-cp',
                        os.pathsep.join([str(target / 'classes'), str(STDLIB)]),
                        't.mma.ui.miuix.TestKt', str(target / 'files')], check=True, timeout=20)
    print('PASS production export and player lifecycle regressions; temporary fixtures cleaned')


if __name__ == '__main__':
    main()
