"""Execute the production photo-picker bridge on Kotlin/JVM Android/Xposed fixtures.

Exercises the real pickImage()/pickMedia(), registered onActivityResult hooks, lifecycle,
consumption and stream-copy paths. Intent setters model Android data/type reset
semantics, so a gallery URI accidentally cleared by setType is caught. This is
not a phone, full-APK or R8 test and does not launch an actual Android activity.

Usage: python3 scripts/test_friend_direct_photo_picker.py
Optional: KOTLIN_LIB_DIR=/path/to/compiler/jars
"""
from __future__ import annotations

import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
PRODUCTION = ROOT / "app/src/main/java/t/mma/hooks/items/floatingchat/FriendDirectPickerBridge.kt"
CACHE_PRODUCTION = PRODUCTION.with_name("FriendDirectMediaCache.kt")

FIXTURES = {
    "Build.kt": r'''package android.os
object Build { object VERSION { var SDK_INT = 33 } }
''',
    "Uri.kt": r'''package android.net
data class Uri private constructor(private val value: String) {
    override fun toString() = value
    companion object { @JvmStatic fun parse(value: String) = Uri(value) }
}
''',
    "Intent.kt": r'''package android.content
import android.net.Uri
open class Intent(var action: String? = null) {
    private var dataValue: Uri? = null
    private var typeValue: String? = null
    var data: Uri?
        get() = dataValue
        set(value) { dataValue = value; typeValue = null }
    var type: String?
        get() = typeValue
        set(value) { typeValue = value; dataValue = null }
    var flags: Int = 0
    val categories = linkedSetOf<String>()
    val extras = linkedMapOf<String, Array<String>>()
    fun putExtra(key: String, value: Array<String>): Intent { extras[key] = value; return this }
    fun setDataAndType(value: Uri?, mime: String?): Intent {
        dataValue = value; typeValue = mime; return this
    }
    fun addFlags(value: Int): Intent { flags = flags or value; return this }
    fun addCategory(value: String): Intent { categories.add(value); return this }
    companion object {
        const val ACTION_PICK = "android.intent.action.PICK"
        const val EXTRA_MIME_TYPES = "android.intent.extra.MIME_TYPES"
        const val FLAG_GRANT_READ_URI_PERMISSION = 1
    }
}
class ActivityNotFoundException(message: String) : RuntimeException(message)
''',
    "MimeTypeMap.kt": r'''package android.webkit
class MimeTypeMap {
    fun getMimeTypeFromExtension(extension: String): String? = when (extension) {
        "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "gif" -> "image/gif"
        "webp" -> "image/webp"; "mp4" -> "video/mp4"; "mov" -> "video/quicktime"
        else -> null
    }
    fun getExtensionFromMimeType(mime: String): String? = when (mime) {
        "image/jpeg" -> "jpg"; "image/png" -> "png"; "image/gif" -> "gif"
        "image/webp" -> "webp"; "video/mp4" -> "mp4"; "video/quicktime" -> "mov"
        "image/heic" -> "heic"; "image/avif" -> "avif"
        else -> null
    }
    companion object { fun getSingleton() = MimeTypeMap() }
}
''',
    "MediaStore.kt": r'''package android.provider
import android.net.Uri
object MediaStore {
    const val ACTION_PICK_IMAGES = "android.provider.action.PICK_IMAGES"
    object Images { object Media {
        @JvmField val EXTERNAL_CONTENT_URI = Uri.parse("content://media/external/images/media")
    } }
}
''',
    "Resolver.kt": r'''package android.content
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
class ContentResolver {
    val opens = AtomicInteger()
    val closes = AtomicInteger()
    val payloads = ConcurrentHashMap<Uri, ByteArray>()
    val types = ConcurrentHashMap<Uri, String>()
    fun getType(uri: Uri): String? = types[uri] ?: if (payloads.containsKey(uri)) "image/jpeg" else null
    @Volatile var readEntered: CountDownLatch? = null
    @Volatile var readRelease: CountDownLatch? = null
    fun openInputStream(uri: Uri): InputStream? {
        opens.incrementAndGet()
        val bytes = payloads[uri] ?: return null
        return object : ByteArrayInputStream(bytes) {
            private var blocked = false
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (!blocked) {
                    blocked = true
                    readEntered?.countDown()
                    val release = readRelease
                    if (release != null) {
                        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                        while (release.count != 0L) {
                            check(System.nanoTime() < deadline) { "test stream release timed out" }
                            try { release.await(10, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { }
                        }
                    }
                }
                return super.read(buffer, offset, length)
            }
            override fun close() { closes.incrementAndGet(); super.close() }
        }
    }
}
''',
    "Activity.kt": r'''package android.app
import android.content.ContentResolver
import android.content.Intent
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
open class Activity {
    data class Launch(val intent: Intent, val code: Int)
    val launches = mutableListOf<Launch>()
    val uiTasks = ConcurrentLinkedQueue<Runnable>()
    var isFinishing = false
    var isDestroyed = false
    var attached = true
    var tokenPresent = true
    var failPhoto = false
    var failGallery = false
    var failMixed = false
    var afterLaunch: ((Intent) -> Unit)? = null
    val contentResolver = ContentResolver()
    val cacheDir: File = java.nio.file.Files.createTempDirectory("pl-photo-cache-").toFile()
    fun startActivityForResult(intent: Intent, code: Int) {
        launches.add(Launch(intent, code))
        afterLaunch?.invoke(intent)
        if ((intent.action == android.provider.MediaStore.ACTION_PICK_IMAGES && failPhoto) ||
            (intent.action == Intent.ACTION_PICK && (failGallery || (failMixed && intent.type == "*/*")))) {
            throw android.content.ActivityNotFoundException("no picker for ${intent.action}")
        }
    }
    fun runOnUiThread(job: Runnable) { uiTasks.add(job) }
    fun drainUi() { while (true) { val job = uiTasks.poll() ?: return; job.run() } }
    companion object { const val RESULT_OK = -1; const val RESULT_CANCELED = 0 }
}
class HostActivity : Activity()
''',
    "Xposed.kt": r'''package de.robv.android.xposed
import android.app.Activity
import android.content.Intent
open class XC_MethodHook {
    class MethodHookParam(var args: Array<Any?>, var thisObject: Any?)
    class Unhook(private val action: () -> Unit) {
        var calls = 0
        fun unhook() { calls++; action() }
    }
    protected open fun afterHookedMethod(param: MethodHookParam) { }
    fun dispatch(param: MethodHookParam) { afterHookedMethod(param) }
}
object XposedBridge {
    data class Registration(val type: Class<*>, val name: String, val callback: XC_MethodHook,
                            var active: Boolean = true, var handle: XC_MethodHook.Unhook? = null)
    val registrations = mutableListOf<Registration>()
    @JvmStatic fun hookAllMethods(type: Class<*>, name: String, callback: XC_MethodHook): Set<XC_MethodHook.Unhook> {
        val registration = Registration(type, name, callback)
        val handle = XC_MethodHook.Unhook { registration.active = false }
        registration.handle = handle
        registrations.add(registration)
        return setOf(handle)
    }
    fun result(owner: Activity, requestCode: Int, resultCode: Int, data: Intent?) {
        registrations.toList().filter { it.active && it.name == "onActivityResult" && it.type.isInstance(owner) }
            .forEach { it.callback.dispatch(XC_MethodHook.MethodHookParam(arrayOf(requestCode, resultCode, data), owner)) }
    }
    fun reset() { registrations.clear() }
}
''',
    "Boundary.kt": r'''package t.mma.hooks.items.floatingchat
import android.app.Activity
object FriendDirectDialogs {
    data class Failure(val stage: String, val error: Throwable)
    val failures = mutableListOf<Failure>()
    fun isUsable(activity: Activity) = !activity.isFinishing && !activity.isDestroyed &&
        activity.attached && activity.tokenPresent
    fun report(stage: String, error: Throwable) { failures.add(Failure(stage, error)) }
    fun <T> guard(stage: String, action: () -> T): T? = try { action() }
        catch (error: Throwable) { report(stage, error); null }
    fun reset() { failures.clear() }
}
''',
    "Main.kt": r'''package t.mma.hooks.items.floatingchat
import android.app.Activity
import android.app.HostActivity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import de.robv.android.xposed.XposedBridge as Hooks
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private var cases = 0
private val owners = mutableListOf<HostActivity>()
private fun owner() = HostActivity().also { owners.add(it) }
private fun reset() { Hooks.reset(); FriendDirectDialogs.reset(); Build.VERSION.SDK_INT = 33 }
private fun pass(name: String) { cases++; println("PASS $name") }
private fun checkIntent(intent: Intent, photo: Boolean) {
    check(intent.action == if (photo) MediaStore.ACTION_PICK_IMAGES else Intent.ACTION_PICK)
    check(intent.type == "image/*")
    check(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    check(intent.categories.isEmpty()) { "Image/gallery picker must not get a documents category" }
    if (photo) check(intent.data == null)
    else check(intent.data == MediaStore.Images.Media.EXTERNAL_CONTENT_URI) { "setType cleared gallery data" }
    check(intent.action !in listOf("android.intent.action.OPEN_DOCUMENT", "android.intent.action.GET_CONTENT",
                                 "android.intent.action.CHOOSER"))
}
private fun cacheFiles(activity: HostActivity) = FriendDirectMediaCache.directory(activity.cacheDir).listFiles().orEmpty()
private fun resultUri(value: String) = Intent().apply { data = Uri.parse(value) }
private fun awaitUi(activity: HostActivity, predicate: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
    while (!predicate()) {
        activity.drainUi()
        check(System.nanoTime() < deadline) { "asynchronous result timed out" }
        Thread.yield()
    }
    activity.drainUi()
}
private fun awaitClosedStream(activity: HostActivity) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
    while (activity.contentResolver.closes.get() == 0) {
        check(System.nanoTime() < deadline)
        Thread.yield()
    }
}

fun main() {
    try {
        for (sdk in listOf(33, 34, 36)) {
            reset(); Build.VERSION.SDK_INT = sdk
            val a = owner(); val bridge = FriendDirectPickerBridge()
            bridge.pickImage(a) { error("no result expected") }
            check(a.launches.size == 1); checkIntent(a.launches.single().intent, true)
            bridge.close(); pass("API $sdk selects Android system Photo Picker with images-only MIME")
        }
        for (sdk in listOf(27, 30, 32)) {
            reset(); Build.VERSION.SDK_INT = sdk
            val a = owner(); val bridge = FriendDirectPickerBridge()
            bridge.pickImage(a) { error("no result expected") }
            check(a.launches.size == 1); checkIntent(a.launches.single().intent, false)
            bridge.close(); pass("API $sdk selects image gallery ACTION_PICK with external image URI")
        }
        reset()
        run {
            val a = owner().apply { failPhoto = true }; val bridge = FriendDirectPickerBridge()
            val results = mutableListOf<String?>()
            bridge.pickImage(a) { results.add(it) }
            check(a.launches.size == 2)
            checkIntent(a.launches[0].intent, true); checkIntent(a.launches[1].intent, false)
            check(a.launches[0].code == a.launches[1].code)
            check(FriendDirectDialogs.failures.single().stage == "启动系统相册")
            // The same pending request survives the fallback; only one cancel is delivered.
            val code = a.launches.last().code
            Hooks.result(a, code, Activity.RESULT_CANCELED, null)
            Hooks.result(a, code, Activity.RESULT_CANCELED, null)
            a.drainUi(); check(results == listOf<String?>(null))
            bridge.close()
            pass("missing modern Photo Picker handler falls back only to image gallery")
        }
        reset()
        run {
            val a = owner().apply { failPhoto = true; failGallery = true }
            val bridge = FriendDirectPickerBridge(); val results = mutableListOf<String?>()
            bridge.pickImage(a) { results.add(it) }; a.drainUi()
            check(results == listOf<String?>(null)); check(a.launches.size == 2)
            val code = a.launches.last().code
            Hooks.result(a, code, Activity.RESULT_CANCELED, null); a.drainUi()
            check(results.size == 1); check(a.contentResolver.opens.get() == 0)
            bridge.close(); pass("both picker launches fail: pending request removed and callback delivered once")
        }
        reset(); Build.VERSION.SDK_INT = 32
        run {
            val a = owner().apply { failGallery = true }; val bridge = FriendDirectPickerBridge()
            val results = mutableListOf<String?>(); bridge.pickImage(a) { results.add(it) }; a.drainUi()
            check(a.launches.size == 1 && results == listOf<String?>(null))
            bridge.close(); pass("legacy gallery launch failure does not retry documents or generic content")
        }
        reset()
        run {
            val a = owner(); val bridge = FriendDirectPickerBridge(); val results = mutableListOf<String?>()
            bridge.pickImage(a) { results.add(it) }; val launch = a.launches.single()
            val data = resultUri("content://media/picker/photo/42")
            val bytes = byteArrayOf(0, 1, 2, 7, 11, -1, 0, 9)
            a.contentResolver.payloads[data.data!!] = bytes
            Hooks.result(a, launch.code, Activity.RESULT_OK, data)
            Hooks.result(a, launch.code, Activity.RESULT_OK, data)
            awaitUi(a) { results.size == 1 }
            check(a.contentResolver.opens.get() == 1 && a.contentResolver.closes.get() == 1)
            val file = File(results.single()!!)
            check(file.parentFile.name.startsWith("session_") && file.parentFile.parentFile.name == "hchat_friend_direct_v2" && file.readBytes().contentEquals(bytes))
            check(Hooks.registrations.count { it.active } >= 2) // child and base both receive result
            bridge.close(); pass("success is consumed once across duplicate child/base hooks and stream bytes copied exactly")
        }
        reset()
        run {
            val a = owner(); val bridge = FriendDirectPickerBridge(); val results = mutableListOf<String?>()
            bridge.pickImage(a) { results.add(it) }; val code = a.launches.single().code
            Hooks.result(a, code, Activity.RESULT_CANCELED, null)
            Hooks.result(a, code, Activity.RESULT_CANCELED, resultUri("content://cancelled"))
            a.drainUi(); check(results == listOf<String?>(null)); check(a.contentResolver.opens.get() == 0)
            bridge.close(); pass("cancel result is consumed once and never materializes a supplied URI")
        }
        reset()
        run {
            val a = owner(); val bridge = FriendDirectPickerBridge(); val results = mutableListOf<String?>()
            bridge.pickImage(a) { results.add(it) }; val code = a.launches.single().code
            Hooks.result(a, code, Activity.RESULT_OK, Intent()); a.drainUi()
            Hooks.result(a, code, Activity.RESULT_OK, resultUri("content://late")); a.drainUi()
            check(results == listOf<String?>(null) && a.contentResolver.opens.get() == 0)
            bridge.close(); pass("OK without URI becomes one cancel result; late duplicate is ignored")
        }
        reset()
        run {
            val a = owner(); val other = owner(); val bridge = FriendDirectPickerBridge(); val results = mutableListOf<String?>()
            bridge.pickImage(a) { results.add(it) }; val code = a.launches.single().code
            Hooks.result(other, code, Activity.RESULT_CANCELED, null)
            Hooks.result(a, code + 1000, Activity.RESULT_CANCELED, null); a.drainUi()
            check(results.isEmpty())
            Hooks.result(a, code, Activity.RESULT_CANCELED, null); a.drainUi()
            check(results == listOf<String?>(null))
            bridge.close(); pass("unrelated activity and request code leave the owning pending request intact")
        }
        reset()
        run {
            val a = owner(); val bridge = FriendDirectPickerBridge(); val results = mutableListOf<String?>()
            bridge.pickImage(a) { results.add(it) }; val code = a.launches.single().code
            val count = Hooks.registrations.size
            bridge.pickImage(a) { results.add(it) }
            check(Hooks.registrations.size == count)
            bridge.close(); bridge.close()
            check(Hooks.registrations.none { it.active })
            check(Hooks.registrations.all { it.handle!!.calls == 1 })
            Hooks.result(a, code, Activity.RESULT_CANCELED, null); a.drainUi()
            bridge.pickImage(a) { results.add(it) }
            check(results.isEmpty() && a.launches.size == 2)
            pass("close clears pending requests, unhooks once, and blocks new picker work")
        }
        for (invalidate in listOf<(HostActivity) -> Unit>(
            { it.isFinishing = true }, { it.isDestroyed = true }, { it.attached = false }, { it.tokenPresent = false }
        )) {
            reset(); val a = owner(); invalidate(a); val bridge = FriendDirectPickerBridge()
            bridge.pickImage(a) { error("invalid owner result") }
            check(a.launches.isEmpty() && Hooks.registrations.isEmpty())
            bridge.close()
        }
        pass("finishing/destroyed/detached/tokenless activity cannot launch a picker")
        reset()
        run {
            val a = owner().apply {
                failPhoto = true
                afterLaunch = { isFinishing = true }
            }
            val bridge = FriendDirectPickerBridge(); val results = mutableListOf<String?>()
            bridge.pickImage(a) { results.add(it) }; a.drainUi()
            check(a.launches.size == 1 && results.isEmpty())
            a.isFinishing = false
            Hooks.result(a, a.launches.single().code, Activity.RESULT_CANCELED, null); a.drainUi()
            check(results.isEmpty())
            bridge.close(); pass("owner invalidated during modern launch skips fallback and removes pending work")
        }
        reset()
        run {
            val a = owner(); val bridge = FriendDirectPickerBridge(); val results = mutableListOf<String?>()
            bridge.pickImage(a) { results.add(it) }; val code = a.launches.single().code
            Hooks.result(a, code, Activity.RESULT_CANCELED, null)
            a.isDestroyed = true; a.drainUi()
            check(results.isEmpty())
            bridge.close(); pass("cancel callback queued before Activity destruction is discarded")
        }
        reset()
        run {
            val a = owner(); val bridge = FriendDirectPickerBridge(); var calls = 0
            bridge.pickImage(a) { calls++; error("consumer throws") }; val code = a.launches.single().code
            Hooks.result(a, code, Activity.RESULT_CANCELED, null); a.drainUi()
            check(calls == 1 && FriendDirectDialogs.failures.single().stage == "取消相册回调")
            bridge.close(); pass("cancel callback exception stays inside existing guard")
        }
        reset()
        run {
            val a = owner(); val bridge = FriendDirectPickerBridge(); val results = mutableListOf<String?>()
            bridge.pickImage(a) { results.add(it) }; val code = a.launches.single().code
            val data = resultUri("content://media/picker/slow")
            a.contentResolver.payloads[data.data!!] = byteArrayOf(42, 43)
            val entered = CountDownLatch(1); val release = CountDownLatch(1)
            a.contentResolver.readEntered = entered; a.contentResolver.readRelease = release
            Hooks.result(a, code, Activity.RESULT_OK, data)
            check(entered.await(5, TimeUnit.SECONDS))
            a.isDestroyed = true; release.countDown(); awaitClosedStream(a)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (a.uiTasks.isEmpty()) { check(System.nanoTime() < deadline); Thread.yield() }
            a.drainUi(); check(results.isEmpty())
            bridge.close(); pass("activity destroyed during stream materialization suppresses stale UI callback")
        }
        reset()
        run {
            val a = owner(); val bridge = FriendDirectPickerBridge(); val results = mutableListOf<String?>()
            bridge.pickImage(a) { results.add(it) }; val code = a.launches.single().code
            val data = resultUri("content://media/picker/closed")
            a.contentResolver.payloads[data.data!!] = byteArrayOf(44, 45)
            val entered = CountDownLatch(1); val release = CountDownLatch(1)
            a.contentResolver.readEntered = entered; a.contentResolver.readRelease = release
            Hooks.result(a, code, Activity.RESULT_OK, data)
            check(entered.await(5, TimeUnit.SECONDS)); bridge.close(); release.countDown(); awaitClosedStream(a)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (a.uiTasks.isEmpty()) { check(System.nanoTime() < deadline); Thread.yield() }
            a.drainUi(); check(results.isEmpty())
            pass("close during stream materialization suppresses stale result callback")
        }
        for (sdk in listOf(33, 34, 36)) {
            reset(); Build.VERSION.SDK_INT = sdk
            val a = owner(); val bridge = FriendDirectPickerBridge()
            bridge.pickMedia(a) { error("unexpected media result") }
            val intent = a.launches.single().intent
            check(intent.action == MediaStore.ACTION_PICK_IMAGES && intent.type == null && intent.data == null)
            check(intent.extras.isEmpty() && intent.categories.isEmpty())
            bridge.close(); pass("API$sdk mixed Photo Picker leaves type unset for images plus videos")
        }
        for (sdk in listOf(27, 30, 32)) {
            reset(); Build.VERSION.SDK_INT = sdk
            val a = owner(); val bridge = FriendDirectPickerBridge()
            bridge.pickMedia(a) { error("unexpected media result") }
            val intent = a.launches.single().intent
            check(intent.action == Intent.ACTION_PICK && intent.type == "*/*")
            check(intent.data == MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
            check(intent.extras[Intent.EXTRA_MIME_TYPES]!!.contentEquals(arrayOf("image/*", "video/*")))
            check(intent.categories.isEmpty())
            bridge.close(); pass("API$sdk mixed legacy contract remains ACTION_PICK gallery, never documents")
        }
        reset()
        run {
            val a = owner().apply { failPhoto = true; failMixed = true }
            val bridge = FriendDirectPickerBridge(); val results = mutableListOf<FriendDirectPickerBridge.Media?>()
            bridge.pickMedia(a) { results.add(it) }
            check(a.launches.size == 3 && a.launches.map { it.code }.distinct().size == 1)
            check(a.launches.map { it.intent.action } == listOf(MediaStore.ACTION_PICK_IMAGES, Intent.ACTION_PICK, Intent.ACTION_PICK))
            check(a.launches.last().intent.type == "image/*")
            Hooks.result(a, a.launches.last().code, Activity.RESULT_CANCELED, null); a.drainUi()
            check(results == listOf<FriendDirectPickerBridge.Media?>(null)); bridge.close()
            pass("missing modern and mixed handlers preserve image-only OEM gallery fallback")
        }
        reset()
        run {
            val a = owner(); val bridge = FriendDirectPickerBridge(); val results = mutableListOf<FriendDirectPickerBridge.Media?>()
            bridge.pickMedia(a) { results.add(it) }; val code = a.launches.single().code
            val data = resultUri("content://picker/typed_video")
            // Magic wins over a stale image MIME from an OEM content provider.
            val bytes = byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray() + ByteArray(16)
            a.contentResolver.payloads[data.data!!] = bytes
            Hooks.result(a, code, Activity.RESULT_OK, data); Hooks.result(a, code, Activity.RESULT_OK, data)
            awaitUi(a) { results.isNotEmpty() }
            val selected = results.single()!!
            check(selected.kind == FriendDirectPickerBridge.Kind.VIDEO && selected.mimeType == "video/mp4")
            check(File(selected.path).extension == "mp4" && File(selected.path).readBytes().contentEquals(bytes))
            check(a.contentResolver.opens.get() == 1 && a.contentResolver.closes.get() == 1)
            selected.discard(); check(!File(selected.path).exists()); selected.discard()
            bridge.close(); pass("typed video MIME/suffix uses content signature, duplicates consume once, discard is idempotent")
        }
        reset()
        run {
            val a = owner(); val bridge = FriendDirectPickerBridge(); val results = mutableListOf<FriendDirectPickerBridge.Media?>()
            val data = resultUri("content://picker/png")
            val bytes = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10, 1)
            a.contentResolver.payloads[data.data!!] = bytes
            repeat(2) {
                bridge.pickMedia(a) { results.add(it) }
                Hooks.result(a, a.launches.last().code, Activity.RESULT_OK, data)
            }
            awaitUi(a) { results.size == 2 }
            val selected = results.filterNotNull(); check(selected.map { it.path }.distinct().size == 2)
            check(selected.all { it.kind == FriendDirectPickerBridge.Kind.IMAGE && it.mimeType == "image/png" && File(it.path).extension == "png" })
            selected[0].retainForSend(); selected.forEach { it.discard() }; bridge.close()
            check(File(selected[0].path).isFile && !File(selected[1].path).exists())
            pass("rapid results create unique MIME-matched files and submitted async-send input survives discard/close")
        }
        reset()
        run {
            val a = owner(); val bridge = FriendDirectPickerBridge(); val results = mutableListOf<FriendDirectPickerBridge.Media?>()
            val token = bridge.pickMedia(a) { results.add(it) }; val code = a.launches.single().code
            token.close(); token.close()
            Hooks.result(a, code, Activity.RESULT_OK, resultUri("content://late/cancelled")); a.drainUi()
            check(results.isEmpty() && a.contentResolver.opens.get() == 0)
            bridge.close(); pass("dialog-owned request token cancels before result and ignores duplicate late delivery")
        }
        reset()
        run {
            val a = owner(); val bridge = FriendDirectPickerBridge(); val results = mutableListOf<FriendDirectPickerBridge.Media?>()
            val token = bridge.pickMedia(a) { results.add(it) }; val code = a.launches.single().code
            val data = resultUri("content://picker/cancelcopy"); a.contentResolver.payloads[data.data!!] = ByteArray(128) { 9 }
            val entered = CountDownLatch(1); val release = CountDownLatch(1)
            a.contentResolver.readEntered = entered; a.contentResolver.readRelease = release
            Hooks.result(a, code, Activity.RESULT_OK, data); check(entered.await(5, TimeUnit.SECONDS))
            token.close(); release.countDown(); awaitClosedStream(a)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (a.uiTasks.isEmpty()) { check(System.nanoTime() < deadline); Thread.yield() }
            a.drainUi(); check(results.isEmpty())
            check(cacheFiles(a).isEmpty())
            bridge.close(); pass("cancelling during copy suppresses callback and deletes incomplete/unowned cache output")
        }
        reset()
        run {
            val a = owner(); val bridge = FriendDirectPickerBridge(); val results = mutableListOf<FriendDirectPickerBridge.Media?>()
            bridge.pickMedia(a) { results.add(it) }; val code = a.launches.single().code
            val data = resultUri("content://picker/queued"); a.contentResolver.payloads[data.data!!] = ByteArray(40) { 8 }
            Hooks.result(a, code, Activity.RESULT_OK, data)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (a.uiTasks.isEmpty()) { check(System.nanoTime() < deadline); Thread.yield() }
            bridge.close(); a.drainUi(); check(results.isEmpty())
            check(cacheFiles(a).isEmpty())
            pass("close between completed materialization and UI result reclaims undelivered cache file")
        }
        reset()
        run {
            val a = owner(); val bridge = FriendDirectPickerBridge(); val results = mutableListOf<String?>()
            bridge.pickImage(a) { results.add(it) }
            val data = resultUri("content://picker/not_image")
            a.contentResolver.payloads[data.data!!] = byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray() + ByteArray(16)
            Hooks.result(a, a.launches.single().code, Activity.RESULT_OK, data); awaitUi(a) { results.isNotEmpty() }
            check(results.single() == null && cacheFiles(a).isEmpty())
            bridge.close(); pass("pickImage compatibility rejects accidental video without leaving a cache artifact")
        }
        reset()
        run {
            val a = owner(); val bridge = FriendDirectPickerBridge(); val results = mutableListOf<FriendDirectPickerBridge.Media?>()
            val data = resultUri("content://picker/oversize")
            a.contentResolver.payloads[data.data!!] = ByteArray(32 * 1024 * 1024 + 1) { 1 }
            bridge.pickMedia(a) { results.add(it) }
            Hooks.result(a, a.launches.single().code, Activity.RESULT_OK, data); awaitUi(a) { results.isNotEmpty() }
            check(results.single() == null && cacheFiles(a).isEmpty())
            bridge.close(); pass("oversize image is bounded during copy and partial cache output is removed")
        }
        reset()
        run {
            val a = owner(); val bridge = FriendDirectPickerBridge(); val results = mutableListOf<FriendDirectPickerBridge.Media?>()
            bridge.pickMedia(a) { results.add(it) }; val code = a.launches.single().code
            Hooks.result(a, code, Activity.RESULT_CANCELED, resultUri("content://cancel_with_uri"))
            Hooks.result(a, code, Activity.RESULT_CANCELED, null); a.drainUi()
            check(results == listOf<FriendDirectPickerBridge.Media?>(null) && a.contentResolver.opens.get() == 0)
            bridge.close(); pass("typed media cancel is consumed once without opening even a supplied URI")
        }
        reset()
        run {
            val a = owner(); val bridge = FriendDirectPickerBridge()
            val directory = FriendDirectMediaCache.directory(a.cacheDir)
            repeat(129) { File(directory, "already_submitted_$it.jpg").writeBytes(byteArrayOf(1)) }
            val large = File(directory, "already_submitted.mp4")
            java.io.RandomAccessFile(large, "rw").use { it.setLength(512L * 1024 * 1024) }
            val results = mutableListOf<FriendDirectPickerBridge.Media?>()
            val data = resultUri("content://picker/after_former_quota")
            a.contentResolver.payloads[data.data!!] = byteArrayOf(7, 8, 9)
            bridge.pickMedia(a) { results.add(it) }
            Hooks.result(a, a.launches.single().code, Activity.RESULT_OK, data)
            awaitUi(a) { results.isNotEmpty() }
            val selected = results.single()!!
            selected.retainForSend(); selected.discard(); bridge.close()
            check(FriendDirectMediaCache.cleanInactive(a.cacheDir) == 0)
            val nextBridge = FriendDirectPickerBridge()
            check(FriendDirectMediaCache.directory(a.cacheDir) == directory)
            check(File(selected.path).isFile && large.length() == 512L * 1024 * 1024)
            check(directory.listFiles().orEmpty().count { it.name.startsWith("already_submitted_") } == 129)
            nextBridge.close()
            pass("more than former 128-file/512MiB cumulative quota remains usable; bridge close preserves process lease and submitted input")
        }
        println("PASS $cases executed production photo/media-picker bridge cases")
    } finally {
        owners.forEach { it.cacheDir.deleteRecursively() }
    }
}
''',
}


def main() -> None:
    libraries = Path(os.environ.get("KOTLIN_LIB_DIR", "/tmp/pl-kotlin-libs"))
    jars = sorted(libraries.glob("*.jar"))
    compiler = [p for p in jars if p.name.startswith("kotlin-compiler-embeddable-")]
    stdlib = [p for p in jars if p.name.startswith("kotlin-stdlib-")]
    if not compiler or not stdlib:
        raise SystemExit(f"Missing Kotlin compiler/stdlib in {libraries}; no regression executed")
    for jar in jars:
        if not zipfile.is_zipfile(jar):
            raise SystemExit(f"Invalid/incomplete dependency: {jar}")
    if not PRODUCTION.is_file():
        raise SystemExit(f"Missing production bridge: {PRODUCTION}")
    compiler_classpath = os.pathsep.join(map(str, jars))
    with tempfile.TemporaryDirectory(prefix="pl-friend-photo-picker-") as temporary:
        root = Path(temporary)
        sources = []
        for name, content in FIXTURES.items():
            path = root / name
            path.write_text(content, encoding="utf-8")
            sources.append(path)
        out = root / "classes"
        subprocess.run([
            "java", "-Xmx512m", "-cp", compiler_classpath,
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-jvm-target", "17",
            "-nowarn", "-no-stdlib", "-no-reflect", "-classpath", str(stdlib[0]),
            "-d", str(out), *map(str, sources), str(PRODUCTION), str(CACHE_PRODUCTION),
        ], cwd=ROOT, check=True, timeout=120)
        subprocess.run([
            "java", "-cp", str(out) + os.pathsep + compiler_classpath,
            "t.mma.hooks.items.floatingchat.MainKt",
        ], cwd=ROOT, check=True, timeout=45)


if __name__ == "__main__":
    main()
