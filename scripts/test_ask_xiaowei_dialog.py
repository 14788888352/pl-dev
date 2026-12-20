"""Compile the real dialog against Android 36, then exercise it on JVM UI doubles.

Run: python3 -B scripts/test_ask_xiaowei_dialog.py
Uses JAVA/JAVA_HOME, KOTLIN_LIB_DIR and ANDROID_JAR or the workspace .toolchain.
No Gradle, network, device, or installed WeChat required.
"""
from __future__ import annotations

import os
from pathlib import Path
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/t/mma/hooks/items/askxiaowei/AskXiaoweiDialog.kt"
PKG = "t.mma.hooks.items.askxiaowei"

LOG = '''package t.mma.utils
object HLog {
    val errors = mutableListOf<Throwable>()
    fun e(message: String, error: Throwable) { errors += error }
}
'''

STUBS = {
    "R.kt": '''package android
object R { object style {
    const val Theme_Material_Dialog_Alert = 1
    const val Theme_Material_Light_Dialog_Alert = 2
} }
''',
    "Resources.kt": '''package android.content.res
class Configuration {
    var uiMode = 0
    companion object { const val UI_MODE_NIGHT_MASK = 48; const val UI_MODE_NIGHT_YES = 32 }
}
class Resources { val configuration = Configuration(); val displayMetrics = Metrics() }
class Metrics { val density = 2f }
''',
    "Context.kt": '''package android.content
open class Context { val resources = android.content.res.Resources() }
object DialogInterface { const val BUTTON_POSITIVE = -1; const val BUTTON_NEGATIVE = -2; const val BUTTON_NEUTRAL = -3 }
''',
    "Bundle.kt": "package android.os\nclass Bundle\n",
    "Input.kt": "package android.text\nobject InputType { const val TYPE_CLASS_TEXT=1; const val TYPE_TEXT_FLAG_MULTI_LINE=131072 }\n",
    "Ime.kt": "package android.view.inputmethod\nobject EditorInfo { const val IME_FLAG_NO_EXTRACT_UI=268435456 }\n",
    "View.kt": '''package android.view
import android.content.Context
open class View(val context: Context) {
    var id = 0; var minimumHeight = 0; var focused = false
    var isAttachedToWindow = true; var windowToken: Any? = Any()
    private var click: ((View) -> Unit)? = null
    fun requestFocus(): Boolean { focused = true; return true }
    fun setPadding(l: Int, t: Int, r: Int, b: Int) {}
    fun setOnClickListener(action: (View) -> Unit) { click = action }
    fun tap() { checkNotNull(click)(this) }
    companion object { private var next = 1; fun generateViewId() = next++ }
}
open class ViewGroup(context: Context) : View(context) {
    val children = mutableListOf<View>()
    object LayoutParams { const val MATCH_PARENT = -1; const val WRAP_CONTENT = -2 }
    fun addView(child: View, w: Int, h: Int) { children += child }
}
class Window(context: Context) {
    val decorView = View(context); var imeMode = 0
    fun setSoftInputMode(mode: Int) { imeMode = mode }
}
object WindowManager { object LayoutParams {
    const val SOFT_INPUT_ADJUST_RESIZE = 16; const val SOFT_INPUT_STATE_ALWAYS_VISIBLE = 5
} }
object Gravity { const val TOP = 48; const val START = 8388611 }
''',
    "Widgets.kt": '''package android.widget
import android.content.Context
import android.view.*
open class TextView(context: Context) : View(context) {
    var text: CharSequence = ""; var textSize = 0f; var hint: CharSequence? = null; var error: CharSequence? = null
}
class EditText(context: Context) : TextView(context) {
    var inputType = 0; var imeOptions = 0; var gravity = 0; var minLines = 0; var maxLines = 0
    var caret = -1; var wraps = false
    fun setText(value: String) { text = value; caret = 0 }
    fun length() = text.length
    fun setSelection(index: Int) { caret = index }
    fun setHorizontallyScrolling(enabled: Boolean) { wraps = !enabled }
}
class ScrollView(context: Context) : ViewGroup(context)
open class LinearLayout(context: Context) : ViewGroup(context) {
    var orientation = -1
    companion object { const val HORIZONTAL = 0; const val VERTICAL = 1 }
}
class RadioButton(context: Context) : TextView(context)
class RadioGroup(context: Context) : LinearLayout(context) {
    var checkedRadioButtonId = 0
    class LayoutParams(w: Int, h: Int, weight: Float)
    private var listener: ((RadioGroup, Int) -> Unit)? = null
    fun addView(child: RadioButton, params: LayoutParams) { children += child }
    fun check(id: Int) { checkedRadioButtonId = id; listener?.invoke(this, id) }
    fun setOnCheckedChangeListener(action: (RadioGroup, Int) -> Unit) { listener = action }
}
class Toast {
    companion object { const val LENGTH_SHORT = 0; fun makeText(c: Context, s: String, t: Int) = Toast() }
    fun show() {}
}
''',
    "Activity.kt": '''package android.app
import android.content.*
import android.os.Bundle
import android.view.*
import android.widget.*
import java.util.concurrent.ConcurrentLinkedQueue
class Application : Context() {
    interface ActivityLifecycleCallbacks {
        fun onActivityCreated(activity: Activity, state: Bundle?)
        fun onActivityStarted(activity: Activity)
        fun onActivityResumed(activity: Activity)
        fun onActivityPaused(activity: Activity)
        fun onActivityStopped(activity: Activity)
        fun onActivitySaveInstanceState(activity: Activity, state: Bundle)
        fun onActivityDestroyed(activity: Activity)
    }
    val listeners = mutableSetOf<ActivityLifecycleCallbacks>()
    fun registerActivityLifecycleCallbacks(c: ActivityLifecycleCallbacks) { listeners.add(c) }
    fun unregisterActivityLifecycleCallbacks(c: ActivityLifecycleCallbacks) { listeners.remove(c) }
}
class Activity(val application: Application = Application()) : Context() {
    val main = Thread.currentThread(); val queue = ConcurrentLinkedQueue<Runnable>()
    val window = Window(this); var isDestroyed = false; var isFinishing = false
    var latest: AlertDialog? = null; var showError: RuntimeException? = null
    fun runOnUiThread(action: Runnable) { if (Thread.currentThread() === main) action.run() else queue.add(action) }
    fun drain() { while (true) (queue.poll() ?: return).run() }
    fun destroy() { isDestroyed = true; application.listeners.toList().forEach { it.onActivityDestroyed(this) } }
}
class AlertDialog(val host: Activity, val theme: Int) {
    val window = Window(host); var isShowing = false; var title = ""; lateinit var content: View
    private val buttons = mutableMapOf<Int, TextView>()
    private var listener: ((AlertDialog) -> Unit)? = null
    fun setOnDismissListener(value: ((AlertDialog) -> Unit)?) { listener = value }
    fun getButton(which: Int) = buttons.getValue(which)
    fun show() {
        check(Thread.currentThread() === host.main)
        host.showError?.let { throw it }
        isShowing = true; host.latest = this
        buttons.values.forEach { it.setOnClickListener { dismiss() } }
    }
    fun dismiss() {
        check(Thread.currentThread() === host.main)
        if (!isShowing) return
        isShowing = false
        listener?.let { callback -> host.queue.add { callback(this) } }
    }
    class Builder(host: Activity, theme: Int) {
        val context = Context(); private val dialog = AlertDialog(host, theme)
        fun setTitle(value: String) = apply { dialog.title = value }
        fun setView(view: View) = apply { dialog.content = view }
        private fun button(key: Int, label: String) = apply {
            dialog.buttons[key] = TextView(context).apply { text = label }
        }
        fun setPositiveButton(text: String, action: Any?) = button(DialogInterface.BUTTON_POSITIVE, text)
        fun setNegativeButton(text: String, action: Any?) = button(DialogInterface.BUTTON_NEGATIVE, text)
        fun setNeutralButton(text: String, action: Any?) = button(DialogInterface.BUTTON_NEUTRAL, text)
        fun create() = dialog
    }
}
''',
}

SCENARIOS = r'''package t.mma.hooks.items.askxiaowei
import android.app.*
import android.content.DialogInterface
import android.content.res.Configuration
import android.text.InputType
import android.view.WindowManager.LayoutParams
import android.widget.*
import java.lang.ref.WeakReference
import java.lang.reflect.Modifier
import kotlin.concurrent.thread
import t.mma.utils.HLog

class Form(val host: Activity = Activity(), initial: String = "原文") {
    val results = mutableListOf<Pair<String, Boolean>>()
    val handle = AskXiaoweiDialog.show(host, initial) { text, draw ->
        check(!host.latest!!.isShowing && host.application.listeners.isEmpty())
        results += text to draw
    }
    val dialog = checkNotNull(host.latest)
    val body = (dialog.content as ScrollView).children.single() as LinearLayout
    val modes = body.children.filterIsInstance<RadioGroup>().single()
    val options = modes.children.filterIsInstance<RadioButton>()
    val editor = body.children.filterIsInstance<EditText>().single()
    val note = body.children.single { it.javaClass == TextView::class.java } as TextView
    val submit = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
    val clear = dialog.getButton(DialogInterface.BUTTON_NEUTRAL)
    val cancel = dialog.getButton(DialogInterface.BUTTON_NEGATIVE)
    init {
        check(dialog.isShowing && dialog.title == "问小微＋" && results.isEmpty())
        check(options.map { it.text } == listOf("提问", "生图") && modes.checkedRadioButtonId == options[0].id)
        check(clear.text == "清空" && cancel.text == "取消" && submit.text == "提问")
        check(editor.focused && editor.text == initial && editor.caret == initial.length)
        check(note.text.contains("微信小微") && note.text.contains("不会发回当前聊天"))
        check(editor.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0 && editor.wraps)
        check(editor.minLines > 0 && editor.maxLines in editor.minLines..10)
        check(dialog.window.imeMode and LayoutParams.SOFT_INPUT_ADJUST_RESIZE != 0 && host.window.imeMode == 0)
        check(host.application.listeners.size == 1)
        // The retained feature handle must only capture a weak reference, never the activity or callback.
        val fields = handle.javaClass.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }
        check(fields.single().type == WeakReference::class.java)
    }
    fun verifyClosed(vararg expected: Pair<String, Boolean>) {
        host.drain()
        check(!dialog.isShowing && host.application.listeners.isEmpty())
        submit.tap(); handle.close(); handle.close(); host.drain()
        check(results == expected.toList())
    }
}

fun main() {
    Form(initial = "问🌙\n".repeat(120)).apply {
        check(dialog.theme == android.R.style.Theme_Material_Light_Dialog_Alert)
        modes.check(options[1].id); modes.check(options[0].id)
        check(submit.text == "提问" && editor.text.length == 480 && results.isEmpty())
        editor.setText("  整理成两行\n解释原因  "); submit.tap()
        verifyClosed("整理成两行\n解释原因" to false)
    }
    Form(Activity().apply { resources.configuration.uiMode = Configuration.UI_MODE_NIGHT_YES }).apply {
        check(dialog.theme == android.R.style.Theme_Material_Dialog_Alert)
        clear.tap(); submit.tap()
        check(editor.text.isEmpty() && editor.error != null && dialog.isShowing && results.isEmpty())
        modes.check(options[1].id)
        check(submit.text == "生图" && editor.error == null && editor.hint!!.contains("画面"))
        check(note.text.contains("生图结果取决于小微"))
        editor.setText(" \n\t　"); submit.tap()
        check(editor.error != null && dialog.isShowing && results.isEmpty())
        editor.setText("  水彩山谷  "); submit.tap()
        verifyClosed("水彩山谷" to true)
    }
    Form(initial = "").apply { editor.setText("新问题"); submit.tap(); verifyClosed("新问题" to false) }
    println("PASS editable drafts, clear, blank rejection, ask/draw, explicit single submit, themes and IME flags")

    Form().apply { cancel.tap(); verifyClosed() }
    Form().apply { dialog.dismiss(); submit.tap(); verifyClosed() }
    Form().apply { handle.close(); verifyClosed() }
    Form().apply {
        Activity(host.application).destroy(); check(dialog.isShowing)
        host.destroy(); verifyClosed()
    }
    Form().apply { host.isFinishing = true; submit.tap(); verifyClosed() }
    Form().apply { host.window.decorView.windowToken = null; submit.tap(); verifyClosed() }
    Form().apply {
        thread { handle.close() }.join()
        check(dialog.isShowing && host.queue.isNotEmpty())
        submit.tap(); verifyClosed()
    }
    println("PASS cancel/back, stale taps, activity ownership, destruction, background close vs queued tap")

    fun neverOpen(host: Activity) {
        AskXiaoweiDialog.show(host, "原文") { _, _ -> error("unexpected submit") }.close()
        host.drain(); check(host.latest == null && host.application.listeners.isEmpty())
    }
    neverOpen(Activity().apply { isFinishing = true })
    neverOpen(Activity().apply { destroy() })
    neverOpen(Activity().apply { window.decorView.isAttachedToWindow = false })
    val queued = Activity()
    thread { AskXiaoweiDialog.show(queued, "") { _, _ -> error("unexpected submit") }.close() }.join()
    queued.drain(); check(queued.latest == null && queued.application.listeners.isEmpty())
    val failure = IllegalStateException("bad token")
    neverOpen(Activity().apply { showError = failure })
    check(HLog.errors.single() === failure)
    println("PASS invalid hosts, cancellation before open, failed show and weak handle ownership")
}
'''


def main() -> None:
    tools = next((p / ".toolchain" for p in (ROOT.parent, ROOT) if (p / ".toolchain/folded-kotlin").is_dir()),
                 ROOT.parent / ".toolchain")
    exe = "java.exe" if os.name == "nt" else "java"
    java = os.getenv("JAVA") or (str(Path(os.environ["JAVA_HOME"]) / "bin" / exe) if os.getenv("JAVA_HOME")
                              else str(next(tools.glob(f"jdk-*/bin/{exe}"), "java")))
    libs = Path(os.getenv("KOTLIN_LIB_DIR") or os.getenv("PL_KOTLIN_LIBS") or tools / "folded-kotlin").resolve()
    sdk = Path(os.getenv("ANDROID_SDK_ROOT") or os.getenv("ANDROID_HOME") or tools / "android-sdk")
    android = Path(os.getenv("ANDROID_JAR") or sdk / "platforms/android-36/android.jar").resolve()
    std = next(libs.glob("kotlin-stdlib-[0-9]*.jar"), None)
    if not std or not android.is_file():
        raise SystemExit("Set KOTLIN_LIB_DIR to the Kotlin compiler jars and ANDROID_JAR to Android 36 android.jar")
    jvm = [java, "-Xmx384m", "-Dfile.encoding=UTF-8", "-cp"]
    compiler = [*jvm, str(libs / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                "-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn"]
    with tempfile.TemporaryDirectory(prefix=".ask-xiaowei-", dir=ROOT) as temp:
        work = Path(temp)
        (work / "HLog.kt").write_text(LOG, encoding="utf-8")
        subprocess.run([*compiler, "-classpath", os.pathsep.join(map(str, [std, android])), "-d", str(work / "sdk"),
                        str(SOURCE), "HLog.kt"], cwd=work, check=True, timeout=120)
        print("PASS production AskXiaoweiDialog.kt compiled against Android 36", flush=True)
        for name, body in {**STUBS, "Main.kt": SCENARIOS}.items():
            (work / name).write_text(body, encoding="utf-8")
        subprocess.run([*compiler, "-classpath", str(std), "-d", str(work / "classes"), str(SOURCE), "HLog.kt",
                        *STUBS, "Main.kt"], cwd=work, check=True, timeout=120)
        subprocess.run([*jvm, os.pathsep.join(["classes", str(std)]), f"{PKG}.MainKt"], cwd=work, check=True, timeout=30)


if __name__ == "__main__":
    main()
