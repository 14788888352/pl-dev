"""Run the production 天天动听 DocumentsUI bridge against Android/Xposed JVM doubles.

The fixture covers successful import, cancellation before/while copying, Activity
 destruction, rejected results, size limits, UI-dispatch failure and callback
failure cleanup. No Gradle, network, protected source or device is used.
"""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
LIB = Path(os.environ.get("KOTLIN_LIB_DIR", "/tmp/pl-kotlin-libs"))
STD = next(LIB.glob("kotlin-stdlib-[0-9]*.jar"))
MAIN = ROOT / "app/src/main/java/t/mma/hooks/items/tiantianmusic/TiantianMusicFilePicker.kt"

STUBS = {
    "Context.kt": r'''package android.content

import java.io.Closeable
import java.io.InputStream

open class Context {
    open val cacheDir: java.io.File get() = error("cacheDir")
    open val contentResolver: ContentResolver get() = error("contentResolver")
}

abstract class Cursor : Closeable {
    abstract fun moveToFirst(): Boolean
    abstract fun getString(index: Int): String
}

open class ContentResolver {
    open fun query(uri: android.net.Uri, columns: Array<String>, a: String?, b: Array<String>?, c: String?): Cursor? = null
    open fun getType(uri: android.net.Uri): String? = null
    open fun openInputStream(uri: android.net.Uri): InputStream? = null
}
''',
    "Intent.kt": r'''package android.content

class Intent(val action: String) {
    var data: android.net.Uri? = null
    var type: String? = null
    fun addCategory(value: String): Intent = this
    fun putExtra(key: String, value: Boolean): Intent = this
    fun addFlags(value: Int): Intent = this
    companion object {
        const val ACTION_OPEN_DOCUMENT = "android.intent.action.OPEN_DOCUMENT"
        const val CATEGORY_OPENABLE = "android.intent.category.OPENABLE"
        const val EXTRA_ALLOW_MULTIPLE = "android.intent.extra.ALLOW_MULTIPLE"
        const val FLAG_GRANT_READ_URI_PERMISSION = 1
    }
}
''',
    "Uri.kt": r'''package android.net

class Uri private constructor(private val raw: String) {
    val scheme: String? get() = raw.substringBefore(":", "").ifBlank { null }
    val lastPathSegment: String? get() = raw.substringAfterLast('/').substringBefore('?').ifBlank { null }
    override fun toString(): String = raw
    companion object { fun parse(raw: String) = Uri(raw) }
}
''',
    "Activity.kt": r'''package android.app

import android.content.ContentResolver
import android.content.Context
import android.content.Intent

open class Activity(
    override val cacheDir: java.io.File,
    override val contentResolver: ContentResolver
) : Context() {
    var isFinishing: Boolean = false
    var isDestroyed: Boolean = false
    var uiThrows: Boolean = false
    var lastRequestCode: Int = -1
    fun startActivityForResult(intent: Intent, requestCode: Int) { lastRequestCode = requestCode }
    fun runOnUiThread(action: () -> Unit) { if (uiThrows) error("ui unavailable") else action() }
    companion object { const val RESULT_OK = -1; const val RESULT_CANCELED = 0 }
}
''',
    "Columns.kt": r'''package android.provider
object OpenableColumns { const val DISPLAY_NAME = "_display_name" }
''',
    "Xposed.kt": r'''package de.robv.android.xposed

import java.util.concurrent.ConcurrentHashMap

open class XC_MethodHook {
    class MethodHookParam(val thisObject: Any, val args: Array<Any?>)
    protected open fun afterHookedMethod(param: MethodHookParam) = Unit
    internal fun invokeAfter(param: MethodHookParam) = afterHookedMethod(param)
    class Unhook
}

object XposedBridge {
    private val hooks = ConcurrentHashMap<Pair<Class<*>, String>, MutableList<XC_MethodHook>>()
    @JvmStatic fun hookAllMethods(clazz: Class<*>, name: String, hook: XC_MethodHook): Set<XC_MethodHook.Unhook> {
        hooks.computeIfAbsent(clazz to name) { mutableListOf() }.add(hook)
        return setOf(XC_MethodHook.Unhook())
    }
    fun dispatch(instance: Any, name: String, vararg args: Any?) {
        var clazz: Class<*>? = instance.javaClass
        while (clazz != null) {
            hooks[clazz to name]?.toList()?.forEach { it.invokeAfter(XC_MethodHook.MethodHookParam(instance, arrayOf(*args))) }
            clazz = clazz.superclass
        }
    }
}
''',
    "Build.kt": r'''package android.os
object Build { object VERSION { const val SDK_INT = 36 } }
''',
    "Log.kt": r'''package t.mma.utils
object HLog { @JvmStatic fun e(message: String, error: Throwable) {} }
''',
    "Main.kt": r'''package t.mma.hooks.items.tiantianmusic

import android.app.Activity
import android.content.ContentResolver
import android.content.Cursor
import android.net.Uri
import de.robv.android.xposed.XposedBridge
import java.io.File
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private class TestCursor(private val name: String) : Cursor() {
    override fun moveToFirst() = true
    override fun getString(index: Int) = name
    override fun close() = Unit
}

private class TestResolver(var bytes: Long = 128) : ContentResolver() {
    var mime: String? = "audio/mpeg"
    var beforeRead: () -> Unit = {}
    override fun query(uri: Uri, columns: Array<String>, a: String?, b: Array<String>?, c: String?) = TestCursor("picked.mp3")
    override fun getType(uri: Uri) = mime
    override fun openInputStream(uri: Uri): InputStream = object : InputStream() {
        private var left = bytes
        override fun read(): Int { if (left <= 0) return -1; left--; return 7 }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            beforeRead()
            if (left <= 0) return -1
            val count = minOf(left, length.toLong()).toInt()
            java.util.Arrays.fill(buffer, offset, offset + count, 7)
            left -= count
            return count
        }
    }
}

private fun clean(root: File): Boolean {
    val pickerRoot = File(root, "hchat_tiantian_music_picker")
    return !pickerRoot.exists() || pickerRoot.listFiles().orEmpty().none { it.isFile }
}

private fun waitFor(check: () -> Boolean) {
    repeat(500) { if (check()) return; Thread.sleep(10) }
    check(check())
}

private fun checkClean(root: File) = waitFor { clean(root) }

fun main(args: Array<String>) {
    val root = File(args[0]).apply { mkdirs() }
    val uri = Uri.parse("content://fixture/audio.mp3")
    val resolver = TestResolver()
    val activity = Activity(root, resolver)

    val success = AtomicInteger()
    var selectedPath: String? = null
    TiantianMusicFilePicker.launch(activity) { result ->
        check(result is TiantianMusicFilePicker.Result.Selected)
        selectedPath = result.path; success.incrementAndGet()
    }
    XposedBridge.dispatch(activity, "onActivityResult", activity.lastRequestCode, Activity.RESULT_OK, android.content.Intent("result").also { it.data = uri })
    waitFor { success.get() == 1 }
    check(selectedPath != null && File(selectedPath!!).isFile)
    File(selectedPath!!).delete(); checkClean(root)

    var cancelled = 0
    val ticket = TiantianMusicFilePicker.launch(activity) { result -> check(result === TiantianMusicFilePicker.Result.Cancelled); cancelled++ }
    ticket.cancel()
    XposedBridge.dispatch(activity, "onActivityResult", activity.lastRequestCode, Activity.RESULT_OK, android.content.Intent("result").also { it.data = uri })
    check(cancelled == 1); checkClean(root)

    // Keep a cancelled system picker reserved until its delayed result arrives;
    // filling the whole lower-16-bit pool must fail closed, never recycle oldCode.
    val oldCallbackCalls = AtomicInteger()
    val old = TiantianMusicFilePicker.launch(activity) { oldCallbackCalls.incrementAndGet() }
    val oldCode = activity.lastRequestCode
    old.cancel()
    var lastReservedCode = oldCode
    repeat(0x7FFF - 0x6F30) {
        val currentTicket = TiantianMusicFilePicker.launch(activity) {}
        val code = activity.lastRequestCode
        check(code != oldCode)
        lastReservedCode = code
        currentTicket.cancel()
    }
    val exhausted = AtomicInteger()
    TiantianMusicFilePicker.launch(activity) { result ->
        check(result is TiantianMusicFilePicker.Result.Failed)
        exhausted.incrementAndGet()
    }
    check(exhausted.get() == 1 && activity.lastRequestCode == lastReservedCode)
    XposedBridge.dispatch(activity, "onActivityResult", oldCode, Activity.RESULT_CANCELED, null)
    check(oldCallbackCalls.get() == 1)
    val newest = AtomicInteger()
    val newestTicket = TiantianMusicFilePicker.launch(activity) { newest.incrementAndGet() }
    val newestCode = activity.lastRequestCode
    check(newestCode == oldCode)
    newestTicket.cancel()
    XposedBridge.dispatch(activity, "onActivityResult", newestCode, Activity.RESULT_CANCELED, null)
    check(newest.get() == 1)

    val entered = CountDownLatch(1)
    val proceed = CountDownLatch(1)
    val readExited = CountDownLatch(1)
    resolver.beforeRead = {
        entered.countDown()
        check(proceed.await(5, TimeUnit.SECONDS))
        readExited.countDown()
    }
    val duringCopy = AtomicInteger()
    val copying = TiantianMusicFilePicker.launch(activity) { result ->
        check(result === TiantianMusicFilePicker.Result.Cancelled)
        duringCopy.incrementAndGet()
    }
    XposedBridge.dispatch(activity, "onActivityResult", activity.lastRequestCode, Activity.RESULT_OK, android.content.Intent("result").also { it.data = uri })
    check(entered.await(5, TimeUnit.SECONDS))
    copying.cancel(); proceed.countDown()
    check(readExited.await(5, TimeUnit.SECONDS))
    check(duringCopy.get() == 1); checkClean(root)
    resolver.beforeRead = {}

    var rejected = 0
    TiantianMusicFilePicker.launch(activity) { result -> check(result === TiantianMusicFilePicker.Result.Cancelled); rejected++ }
    XposedBridge.dispatch(activity, "onActivityResult", activity.lastRequestCode, Activity.RESULT_CANCELED, null)
    check(rejected == 1)

    var destroyed = 0
    TiantianMusicFilePicker.launch(activity) { result -> check(result === TiantianMusicFilePicker.Result.Cancelled); destroyed++ }
    XposedBridge.dispatch(activity, "onDestroy")
    XposedBridge.dispatch(activity, "onActivityResult", activity.lastRequestCode, Activity.RESULT_OK, android.content.Intent("result").also { it.data = uri })
    check(destroyed == 1)

    resolver.bytes = 64L * 1024 * 1024 + 1
    val oversized = AtomicInteger()
    TiantianMusicFilePicker.launch(activity) { result ->
        check(result is TiantianMusicFilePicker.Result.Failed && result.message.contains("64 MiB")); oversized.incrementAndGet()
    }
    XposedBridge.dispatch(activity, "onActivityResult", activity.lastRequestCode, Activity.RESULT_OK, android.content.Intent("result").also { it.data = uri })
    waitFor { oversized.get() == 1 }; checkClean(root)

    resolver.bytes = 128
    activity.uiThrows = true
    val uiFailed = AtomicInteger()
    TiantianMusicFilePicker.launch(activity) { result -> check(result === TiantianMusicFilePicker.Result.Cancelled); uiFailed.incrementAndGet() }
    XposedBridge.dispatch(activity, "onActivityResult", activity.lastRequestCode, Activity.RESULT_OK, android.content.Intent("result").also { it.data = uri })
    waitFor { uiFailed.get() == 1 }; checkClean(root)

    val callbackFailure = AtomicInteger()
    TiantianMusicFilePicker.launch(activity) { callbackFailure.incrementAndGet(); error("callback boom") }
    activity.uiThrows = false
    XposedBridge.dispatch(activity, "onActivityResult", activity.lastRequestCode, Activity.RESULT_OK, android.content.Intent("result").also { it.data = uri })
    waitFor { callbackFailure.get() == 1 }; checkClean(root)

    println("PASS production picker: selected/cancel/result-cancel/destroy/64MiB/UI-failure/callback-failure; exhausted 4,304 cancelled requests fail closed; cancellation during copy; cleanup")
}
''',
}

with tempfile.TemporaryDirectory(prefix="tiantian-picker-") as directory:
    work = Path(directory)
    for name, source in STUBS.items():
        (work / name).write_text(source, encoding="utf-8")
    classes = work / "classes"
    command = [shutil.which("java"), "-Xmx384m", "-cp", str(LIB / "*"),
               "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-nowarn",
               "-classpath", str(STD), "-d", str(classes), *map(str, work.glob("*.kt")), str(MAIN)]
    subprocess.run(command, check=True, timeout=120)
    subprocess.run([shutil.which("java"), "-Xmx256m", "-cp", os.pathsep.join([str(classes), str(STD)]),
                    "t.mma.hooks.items.tiantianmusic.MainKt", str(work / "cache")], check=True, timeout=120)
