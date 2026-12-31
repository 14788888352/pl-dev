#!/usr/bin/env python3
"""Run production background/owner/storage code on a deterministic JVM window and task queue."""
import os
import subprocess
import tempfile
from pathlib import Path

from check_folded_header_sdk import compile_kotlin, write_stubs


ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'app/src/main/java/t/mma'
BG = SRC / 'hooks/items/globalbackground'
SOURCES = [BG / f'{name}.kt' for name in (
    'BackgroundPolicy', 'GlobalBackgroundSettings', 'GlobalBackgroundFeature',
    'GlobalBackgroundRuntime', 'TransparentStatusBar', 'DisableChatBackgroundDimmingFeature',
    'ChatBackgroundInit',
)] + [SRC / 'hooks/items/backgroundbeauty/BackgroundBeautySettings.kt',
      SRC / 'hooks/core/FeatureResourceScope.kt', SRC / 'hooks/core/PreferenceRuntimeOwner.kt']

# Only platform boundaries (including decode results and native entry dispatch) are faked.
STUBS = {
    'Resources': '''package android
object R { object id { const val statusBarBackground = 1; const val navigationBarBackground = 2 } }
''',
    'Os': '''package android.os
class Bundle
object Build { object VERSION { var SDK_INT = 29 } }
object Looper { fun myLooper() = this; fun getMainLooper() = this }
class Handler(val looper: Looper) {
    fun post(r: Runnable) = r.run()
    fun removeCallbacksAndMessages(token: Any?) {}
}
''',
    'Configuration': 'package android.content.res\nclass Configuration',
    'Uri': 'package android.net\nclass Uri(val scheme: String, val bytes: ByteArray)',
    'Context': '''package android.content
import android.content.res.Configuration
open class Context {
    val applicationContext: Context get() = this
    val contentResolver = Resolver()
    class Resolver { fun openInputStream(uri: android.net.Uri) = uri.bytes.inputStream() }
}
open class ContextWrapper(val baseContext: Context) : Context()
interface ComponentCallbacks2 {
    fun onConfigurationChanged(config: Configuration)
    fun onLowMemory()
    fun onTrimMemory(level: Int)
}
class SharedPreferences {
    fun interface OnSharedPreferenceChangeListener { fun changed(prefs: SharedPreferences, key: String?) }
    val listeners = mutableSetOf<OnSharedPreferenceChangeListener>()
    fun registerOnSharedPreferenceChangeListener(l: OnSharedPreferenceChangeListener) { listeners.add(l) }
    fun unregisterOnSharedPreferenceChangeListener(l: OnSharedPreferenceChangeListener) { listeners.remove(l) }
    private val values = mutableMapOf<String, Any?>()
    fun getString(k:String, d:String?) = values[k] as? String ?: d
    fun getBoolean(k:String, d:Boolean) = values[k] as? Boolean ?: d
    fun getInt(k:String, d:Int) = values[k] as? Int ?: d
    fun edit() = Editor()
    inner class Editor {
        private val changes = mutableMapOf<String, Any?>()
        fun putString(k:String, v:String) = apply { changes[k] = v }
        fun putInt(k:String, v:Int) = apply { changes[k] = v }
        fun putBoolean(k:String, v:Boolean) = apply { changes[k] = v }
        fun remove(k:String) = apply { changes[k] = null }
        fun apply() {
            values.putAll(changes)
            for (key in changes.keys) listeners.toList().forEach { it.changed(this@SharedPreferences, key) }
        }
    }
}
''',
    'Application': '''package android.app
import android.content.*
import android.os.Bundle
open class Activity : Context() {
    val isFinishing = false; val isDestroyed = false; val window = android.view.Window(this)
}
class Application : Context() {
    interface ActivityLifecycleCallbacks {
        fun onActivityCreated(activity: Activity, state: Bundle?)
        fun onActivityStarted(activity: Activity)
        fun onActivityResumed(activity: Activity)
        fun onActivityPaused(activity: Activity)
        fun onActivityStopped(activity: Activity)
        fun onActivityDestroyed(activity: Activity)
        fun onActivitySaveInstanceState(activity: Activity, state: Bundle)
    }
    val callbacks = mutableSetOf<ActivityLifecycleCallbacks>()
    val components = mutableSetOf<ComponentCallbacks2>()
    fun registerActivityLifecycleCallbacks(c: ActivityLifecycleCallbacks) { callbacks.add(c) }
    fun unregisterActivityLifecycleCallbacks(c: ActivityLifecycleCallbacks) { callbacks.remove(c) }
    fun registerComponentCallbacks(c: ComponentCallbacks2) { components.add(c) }
    fun unregisterComponentCallbacks(c: ComponentCallbacks2) { components.remove(c) }
}
''',
    'Scanner': 'package com.tencent.mm.plugin.scanner.ui\nclass BaseScanUI : android.app.Activity()',
    'Graphics': '''package android.graphics
object Color { const val TRANSPARENT = 0 }
class Bitmap(val allocationByteCount: Int) {
    enum class Config { ARGB_8888 }
    var recycled = false; fun recycle() { recycled = true }
}
object BitmapFactory {
    var invalid = false; var size = 400; val results = mutableListOf<Bitmap>()
    class Options {
        var inJustDecodeBounds = false; var outWidth = 10; var outHeight = 10; var inSampleSize = 1
        var inScaled = true; var inPreferredConfig: Bitmap.Config? = null
    }
    fun decodeFileDescriptor(fd: java.io.FileDescriptor, rect: Any?, options: Options): Bitmap? =
        if (invalid || options.inJustDecodeBounds) null else Bitmap(size).also { results.add(it) }
}
''',
    'Drawable': '''package android.graphics.drawable
class ColorDrawable(var color: Int)
class BitmapDrawable(val bitmap: android.graphics.Bitmap)
''',
    'View': '''package android.view
import android.content.Context
class ViewTreeObserver {
    interface OnWindowFocusChangeListener { fun onWindowFocusChanged(hasFocus: Boolean) }
    interface OnPreDrawListener { fun onPreDraw(): Boolean }
    val isAlive = true; val callbacks = mutableSetOf<OnWindowFocusChangeListener>()
    val preDraw = mutableSetOf<OnPreDrawListener>()
    fun addOnWindowFocusChangeListener(c: OnWindowFocusChangeListener) { callbacks.add(c) }
    fun removeOnWindowFocusChangeListener(c: OnWindowFocusChangeListener) { callbacks.remove(c) }
    fun addOnPreDrawListener(c: OnPreDrawListener) { preDraw.add(c) }
    fun removeOnPreDrawListener(c: OnPreDrawListener) { preDraw.remove(c) }
}
open class View(val context: Context) {
    companion object {
        const val VISIBLE = 0; const val GONE = 8; const val IMPORTANT_FOR_ACCESSIBILITY_NO = 2
        const val SYSTEM_UI_FLAG_LAYOUT_STABLE = 256; const val SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN = 1024
    }
    interface OnAttachStateChangeListener { fun onViewAttachedToWindow(v: View); fun onViewDetachedFromWindow(v: View) }
    val listeners = mutableListOf<OnAttachStateChangeListener>()
    fun addOnAttachStateChangeListener(c: OnAttachStateChangeListener) { listeners.add(c) }
    fun removeOnAttachStateChangeListener(c: OnAttachStateChangeListener) { listeners.remove(c) }
    class Metrics { val density = 1f; val displayMetrics get() = this; val systemWindowInsetTop = 24 }
    val resources = Metrics(); val rootWindowInsets: Metrics? = null
    var id = 0; var top = 0; var width = 600; var height = 800; var background: Any? = null
    var systemUiVisibility = 0; var isClickable = false; var isFocusable = false; var visibility = VISIBLE
    val viewTreeObserver = ViewTreeObserver(); var isAttachedToWindow = false
    fun hasWindowFocus() = isAttachedToWindow
    var parent: ViewGroup? = null; val rootView: View get() = parent ?: this
    var alpha = 1f; var elevation = 0f; var importantForAccessibility = 0
    fun bringToFront() { parent?.let { it.children.remove(this); it.children.add(this) } }
    fun animate() = this; fun cancel() {}; fun start() {}; fun setDuration(ms: Long) = this
    fun alpha(value: Float) = apply { alpha = value }
}
class ViewGroup(c: Context) : View(c) {
    object LayoutParams { const val MATCH_PARENT = -1 }
    val children = mutableListOf<View>(); val childCount get() = children.size
    fun getChildAt(i:Int) = children[i]
    fun addView(v: View, w: Int = 0, h: Int = 0) { v.parent = this; children.add(v) }
    fun removeView(v: View) { children.remove(v); v.parent = null }
    fun <T : View> findViewById(id:Int) = children.firstOrNull { it.id == id } as? T
}
class Window(context: Context) {
    val decorView = ViewGroup(context); fun peekDecorView() = decorView
    var statusBarColor = 123; var isStatusBarContrastEnforced = true
    var fit = true; fun setDecorFitsSystemWindows(v:Boolean) { fit = v }
    fun decorFitsSystemWindows() = fit
}
''',
    'ImageView': '''package android.widget
import android.graphics.drawable.BitmapDrawable
open class ImageView(c: android.content.Context) : android.view.View(c) {
    enum class ScaleType { CENTER_CROP }
    var scaleType: ScaleType? = null; var drawable: Any? = null
    fun setImageBitmap(image: android.graphics.Bitmap) { drawable = BitmapDrawable(image) }
    fun setImageDrawable(target: BitmapDrawable?) { drawable = target }
}
''',
    'Storage': '''package t.mma.preferences
import android.content.*
object HchatStorage {
    val stores = mutableMapOf<String, SharedPreferences>()
    fun preferences(c: Context, name: String) = stores.getOrPut(name) { SharedPreferences() }
    fun resourceDirectory(c: Context, name: String) = java.io.File(name)
}
''',
    'Beauty': '''package t.mma.hooks.items.backgroundbeauty
object BackgroundBeautyStore {
    var image = false
    fun hasImage(c: android.content.Context, slot: BackgroundBeautySettings.Slot) = image
}
''',
    'Host': '''package t.mma.hooks.api.core
object WeChatApis { fun currentActivity() = Current(); fun version() = Version() }
class Version { fun versionName() = "8.0.79"; fun versionCode() = 3200L }
class Current { fun currentActivity(): android.app.Activity? = null }
''',
    'Ui': '''package t.mma.ui
object FeatureSettingsProvider { const val CATEGORY_PRACTICAL = 1 }
open class SimpleFeatureSettingsProvider(vararg args: Any)
''',
    'Platform': '''package t.mma.utils
import java.lang.reflect.*
object HLog { fun e(msg: String, t: Throwable) { throw AssertionError(msg, t) }; fun i(msg: String) {} }
object KavaReflector {
    var nativeLookups = 0
    class NativeLauncher { companion object { @JvmStatic fun getInstance(): android.app.Activity? = null } }
    fun loadClass(name: String, loader: ClassLoader): Class<*>? {
        nativeLookups++
        // These legacy tests exercise unrelated lifecycle paths; native accessor
        // is a legal null boundary, not a missing class or synthetic exception.
        return if (name == "com.tencent.mm.ui.LauncherUI") NativeLauncher::class.java else null
    }
    fun findMethod(c: Class<*>, key: String) = c.methods.firstOrNull { it.name == key }
    fun isStatic(m: Method) = Modifier.isStatic(m.modifiers)
    fun invokeOrThrow(m: Method, obj: Any?): Any? = m.invoke(obj)
    fun declaredFields(c: Class<*>) = c.declaredFields.toList()
    fun isStatic(f: Field) = Modifier.isStatic(f.modifiers)
    fun readField(f: Field, obj: Any): Any? { f.isAccessible = true; return f.get(obj) }
    fun findMethodRecursive(c: Class<*>, key: String) = c.methods.firstOrNull { it.name == key }
    fun invoke(m: Method, obj: Any) = m.invoke(obj)
}
''',
    'Core': '''package t.mma.hooks.core
class FeatureContext(val app: android.app.Application, val loader: ClassLoader = FeatureContext::class.java.classLoader) {
    val processName = "app"; val packageName = "app"
    fun loadPackageParam() = this; fun hostContext() = app; fun hostClassLoader() = loader
}
abstract class BaseFeature {
    abstract fun featureId(): String; abstract fun name(): String; abstract fun isEnabled(context: FeatureContext): Boolean
    abstract fun onFeatureInit(context: FeatureContext); abstract fun onFeatureInstall(context: FeatureContext)
    fun registerSettingsProvider(provider: Any) {}; fun logError(msg: String, t: Throwable) { throw AssertionError(msg, t) }
    private val owned = FeatureResourceScope { throw it }
    fun trackResource(release: () -> Unit) = owned.register(release)
    fun close() = owned.close()
}
object Queue {
    val workers = mutableListOf<Runnable>(); val ui = mutableListOf<Runnable>(); val delayed = mutableListOf<Runnable>()
    fun drain() { while (ui.isNotEmpty()) ui.removeAt(0).run() }
    fun decode() { workers.removeAt(0).run(); drain() }
}
class OwnedHandler(onError: (Throwable) -> Unit) {
    var closed = false
    fun post(r: Runnable) = !closed && Queue.ui.add(r)
    fun postDelayed(r: Runnable, ms: Long): Boolean { check(ms == 80L || ms == 250L); return !closed && Queue.delayed.add(r) }
    fun remove(r: Runnable): Boolean { Queue.ui.removeAll { it === r }; return Queue.delayed.removeAll { it === r } }
    fun close() { closed = true }
}
class OwnedExecutor(name:String, onError: (Throwable) -> Unit, cap:Int) {
    var closed = false
    fun submit(r: Runnable) = !closed && Queue.workers.add(r)
    fun close() { closed = true }
}
''',
    'Entry': '''package t.mma.hooks.items.globalbackground
class BackgroundEntry(c: t.mma.hooks.core.FeatureContext, val target: Target, val emit: (Any) -> Unit) {
    enum class Target { CHAT, PREVIEW }
    companion object {
        val active = mutableSetOf<BackgroundEntry>(); var fail = false
        fun chat() = active.single { it.target == Target.CHAT }
        fun preview() = active.single { it.target == Target.PREVIEW }
    }
    fun start() { check(!fail); active.add(this) }
    fun close() { active.remove(this) }
}
''',
}


PROBE = r'''package t.mma.hooks.items.globalbackground

import android.app.Activity
import android.app.Application
import android.content.ContextWrapper
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.ImageView
import com.tencent.mm.plugin.scanner.ui.BaseScanUI
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.Queue
import t.mma.hooks.items.backgroundbeauty.BackgroundBeautySettings as Immersion
import t.mma.hooks.items.backgroundbeauty.BackgroundBeautyStore
import t.mma.preferences.HchatStorage

private val app = Application()
private val context = FeatureContext(app)
private val settings = GlobalBackgroundSettings
private val store = GlobalBackgroundStore
private val prefs = settings.preferences(app)
private val immersive = HchatStorage.preferences(app, Immersion.PREFS_NAME)
private val image = File(settings.DIRECTORY, settings.FILE_NAME)
private fun toggle(key: String, value: Boolean) { prefs.edit().putBoolean(key, value).apply(); Queue.drain() }
private fun revision() = settings.revision(prefs)
private fun content(n: Int) = Uri("content", byteArrayOf(n.toByte(), 2, 3))
private fun replace(n: Int) { store.replace(app, content(n), revision()) {}; Queue.drain() }
private fun rejected(action: () -> Unit) { check(runCatching(action).isFailure) { "invalid write accepted" } }

private fun policyAndStorage() {
    check(!settings.enabled(app) && !settings.dimmingDisabled(app) && !store.hasImage(app))
    check(settings.opacity(prefs) == 10 && revision() == 0)
    check(BackgroundPolicy.DIM_OVERLAY_COLOR == 0x99000000.toInt())
    for (name in listOf("plugin.sns.ui.SnsBrowseUI", "ui.chatting.gallery.ImageGalleryUI",
        "plugin.scanner.ui.BaseScanUI", "plugin.voip.ui.VideoActivity", "plugin.finder.ui.FinderHomeAffinityUI")) {
        check(!BackgroundPolicy.acceptsImage("com.tencent.mm.$name"))
        check(BackgroundPolicy.acceptsImage("com.tencent.mm.${name}2"))
    }
    for (name in listOf("ui.LauncherUI", "plugin.sns.ui.SnsTimeLineUI", "plugin.finder.ui.FinderHomeUI"))
        check(BackgroundPolicy.acceptsImage("com.tencent.mm.$name"))
    check(BackgroundPolicy.sampleSize(2048, 2048) == 1)
    check(BackgroundPolicy.sampleSize(2049, 2048) == 2)
    check(BackgroundPolicy.sampleSize(3073, 20) == 2)
    check(BackgroundPolicy.sampleSize(8192, 4096) == 4)
    check(BackgroundPolicy.sampleSize(8192, 4097) == null)
    check(BackgroundPolicy.sampleSize(8193, 1) == null && BackgroundPolicy.sampleSize(0, 1) == null)
    // Generate bytes without materializing a 32 MiB fixture or writing that much to disk.
    fun stream(length: Int) = object : InputStream() {
        var left = length
        override fun read() = error("bulk reads expected")
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left == 0) return -1
            return minOf(left, len).also { left -= it }
        }
    }
    val limit = 32 * 1024 * 1024
    BackgroundPolicy.copyImage(stream(limit), OutputStream.nullOutputStream()) {}
    rejected { BackgroundPolicy.copyImage(stream(limit + 1), OutputStream.nullOutputStream()) {} }
    prefs.edit().putString(settings.KEY_IMAGE, "../other.png").apply()
    check(!settings.configured(prefs))
    replace(1)
    check(revision() == 1 && store.hasImage(app) && BitmapFactory.results.single().recycled)
    val original = image.readBytes()
    check(original.contentEquals(content(1).bytes))
    rejected { store.replace(app, Uri("file", original), 1) {} }
    rejected { store.replace(app, Uri("content", byteArrayOf()), 1) {} }
    var probes = 0
    rejected { store.replace(app, content(2), 1) { if (++probes == 3) error("cancelled") } }
    check(probes == 3)
    BitmapFactory.invalid = true
    rejected { replace(2) }
    BitmapFactory.invalid = false
    BitmapFactory.size = 16 * 1024 * 1024 + 1
    rejected { replace(2) }
    check(BitmapFactory.results.last().recycled)
    BitmapFactory.size = 400
    rejected { store.replace(app, content(2), 0) {} }
    rejected { store.clear(app, 0) {} }
    rejected { store.clear(app, 1) { error("cancelled") } }
    check(revision() == 1 && image.readBytes().contentEquals(original))
    check(image.parentFile.listFiles()!!.single() == image)
    replace(2)
    check(revision() == 2 && image.readBytes().contentEquals(content(2).bytes))
    store.clear(app, 2) {}
    check(revision() == 3 && !settings.configured(prefs) && !image.exists() && store.load(app) == null)
}

private class Chat(val picture: ImageView?, val mask: ImageView?, val other: Any? = null)
private fun mask() = ImageView(app).apply { background = ColorDrawable(0x99000000.toInt()) }

private fun subscriptionsAndDimming() {
    BackgroundEntry.fail = true
    rejected { ChatBackgroundInit.observe(context) { error("failed listener retained") } }
    BackgroundEntry.fail = false
    check(BackgroundEntry.active.isEmpty())
    val dim = DisableChatBackgroundDimmingFeature()
    dim.onFeatureInstall(context)
    check(BackgroundEntry.active.isEmpty())
    var immersiveCalls = 0
    var otherCalls = 0
    val chatSlot = ChatBackgroundInit.observe(context) { immersiveCalls++ }
    val native = BackgroundEntry.chat()
    toggle(settings.KEY_DIMMING, true)
    check(settings.dimmingDisabled(app) && !settings.enabled(app) && BackgroundEntry.chat() === native)
    val outside = ChatBackgroundInit.observe(FeatureContext(app, object : ClassLoader() {})) { otherCalls++ }
    check(BackgroundEntry.active.size == 2)
    BackgroundEntry.active.single { it !== native }.emit(Any())
    check(otherCalls == 1 && immersiveCalls == 0)
    outside.close()
    val picture = ImageView(app).apply { background = ColorDrawable(0x98000000.toInt()) }
    val shade = mask()
    val ignored = mask()
    val component = Chat(picture, shade, ignored)
    repeat(2) { native.emit(component) }
    check(shade.visibility == View.GONE && picture.visibility == View.VISIBLE && ignored.visibility == View.VISIBLE)
    check(immersiveCalls == 2)
    val replaced = mask()
    native.emit(Chat(null, replaced))
    replaced.background = ColorDrawable(0x99000000.toInt())
    val changed = mask()
    native.emit(Chat(null, changed))
    changed.visibility = 4
    val gone = mask().apply { visibility = View.GONE }
    native.emit(Chat(null, gone))
    toggle(settings.KEY_DIMMING, false)
    check(shade.visibility == View.VISIBLE && replaced.visibility == View.GONE && changed.visibility == 4)
    check(gone.visibility == View.GONE && BackgroundEntry.chat() === native)
    native.emit(component)
    check(immersiveCalls == 6 && shade.visibility == View.VISIBLE)
    toggle(settings.KEY_DIMMING, true)
    chatSlot.close(); chatSlot.close()
    check(BackgroundEntry.chat() === native)
    native.emit(component)
    check(shade.visibility == View.GONE && immersiveCalls == 6)
    dim.close(); dim.close()
    check(BackgroundEntry.active.isEmpty() && shade.visibility == View.VISIBLE && prefs.listeners.isEmpty())
    native.emit(component)
    check(shade.visibility == View.VISIBLE && immersiveCalls == 6)
    toggle(settings.KEY_DIMMING, false)
}

private fun Activity.overlay() = window.decorView.children.filterIsInstance<ImageView>().single()
private fun Activity.isClean() = window.decorView.children.none { it is ImageView } &&
    window.decorView.viewTreeObserver.callbacks.isEmpty()
private fun View.detach() { isAttachedToWindow = false; listeners.single().onViewDetachedFromWindow(this) }
private fun View.attach() { isAttachedToWindow = true; listeners.single().onViewAttachedToWindow(this) }

private fun windowsAndResources() {
    val feature = GlobalBackgroundFeature()
    feature.onFeatureInstall(context)
    toggle(settings.KEY_ENABLE, true)
    check(settings.enabled(app) && !settings.dimmingDisabled(app) && app.callbacks.isEmpty())
    toggle(settings.KEY_STATUS, true)
    val lifecycle = app.callbacks.single()
    val first = Activity()
    val root = first.window.decorView
    val old = ColorDrawable(101)
    val status = View(first).apply { id = android.R.id.statusBarBackground; background = old }
    val bottom = View(first).apply { id = android.R.id.navigationBarBackground; height = 12; background = old }
    root.addView(status); root.addView(bottom)
    root.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or 4
    lifecycle.onActivityCreated(first, null); lifecycle.onActivityStarted(first); lifecycle.onActivityResumed(first)
    check(first.window.statusBarColor == 0 && !first.window.isStatusBarContrastEnforced)
    check((status.background as ColorDrawable).color == 0 && bottom.background === old)
    check(root.systemUiVisibility == (256 or 1024 or 4))
    check(Queue.workers.isEmpty() && BackgroundEntry.active.isEmpty())
    val oem = View(first).apply { height = 18; background = old }
    root.addView(oem); Queue.delayed.single().run()
    check((oem.background as ColorDrawable).color == 0)
    val hostChanged = ColorDrawable(303)
    oem.background = hostChanged
    immersive.edit().putBoolean(Immersion.KEY_ENABLE, true).apply()
    check(first.window.statusBarColor == 0)
    BackgroundBeautyStore.image = true
    immersive.edit().putInt(Immersion.KEY_REVISION, 1).apply()
    check(first.window.statusBarColor == 123 && first.window.isStatusBarContrastEnforced)
    check(root.systemUiVisibility == (256 or 4) && status.background === old && oem.background === hostChanged)
    check(Queue.delayed.isEmpty())
    immersive.edit().putBoolean(Immersion.KEY_ENABLE, false).apply()
    check(first.window.statusBarColor == 0)
    first.window.statusBarColor = 555
    root.viewTreeObserver.callbacks.single().onWindowFocusChanged(true)
    check(first.window.statusBarColor == 0)
    val scanner = BaseScanUI()
    lifecycle.onActivityResumed(scanner)
    check(scanner.window.statusBarColor == 0)
    replace(3)
    val second = Activity()
    lifecycle.onActivityResumed(second)
    check(Queue.workers.size == 1)
    // Complete an old decode after a newer revision. It must never reach either decor.
    replace(4)
    Queue.decode()
    check(root.children.none { it is ImageView } && second.window.decorView.childCount == 0)
    check(Queue.workers.size == 1)
    Queue.decode()
    val layer = first.overlay()
    val shared = (layer.drawable as BitmapDrawable).bitmap
    check((second.overlay().drawable as BitmapDrawable).bitmap === shared && !shared.recycled)
    check(scanner.window.decorView.childCount == 0 && Queue.workers.isEmpty())
    check(!layer.isClickable && !layer.isFocusable && layer.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO)
    check(layer.elevation == 100f && layer.scaleType == ImageView.ScaleType.CENTER_CROP && layer.alpha == .1f)
    root.addView(View(first)); lifecycle.onActivityResumed(first)
    check(root.children.last() === layer && first.overlay() === layer)
    for ((raw, expected) in listOf(0 to .01f, 81 to .8f, 42 to .42f)) {
        prefs.edit().putInt(settings.KEY_OPACITY, raw).apply(); Queue.drain()
        check(layer.alpha == expected && second.overlay().alpha == expected && Queue.workers.isEmpty())
    }
    val preview = BackgroundEntry.preview()
    val a = ImageView(ContextWrapper(first)).apply { isAttachedToWindow = true }
    val b = ImageView(first)
    preview.emit(a); preview.emit(a); preview.emit(b); b.attach()
    check(a.listeners.size == 1 && layer.visibility == View.GONE && second.overlay().visibility == View.VISIBLE)
    a.detach(); check(layer.visibility == View.GONE)
    b.detach(); check(layer.visibility == View.VISIBLE)
    a.attach(); check(layer.visibility == View.GONE)
    lifecycle.onActivityStopped(second); lifecycle.onActivityDestroyed(second)
    check(second.isClean() && !shared.recycled)
    lifecycle.onActivityStopped(first)
    check(first.isClean() && layer.drawable == null && first.window.statusBarColor == 555)
    app.components.single().onLowMemory()
    lifecycle.onActivityResumed(first); check(Queue.workers.size == 1); Queue.decode()
    check(first.overlay().visibility == View.GONE)
    store.clear(app, revision()) {}; Queue.drain()
    check(BackgroundEntry.active.isEmpty() && a.listeners.isEmpty() && b.listeners.isEmpty())
    check(root.children.none { it is ImageView } && first.window.statusBarColor == 0)
    replace(5); preview.emit(a)
    check(a.listeners.isEmpty() && BackgroundEntry.preview() !== preview)
    // Leave a queued worker and stale native callbacks behind when closing this generation.
    toggle(settings.KEY_ENABLE, false)
    Queue.decode(); lifecycle.onActivityResumed(first)
    check(first.isClean() && scanner.isClean() && first.window.statusBarColor == 555 && scanner.window.statusBarColor == 123)
    check(Queue.delayed.isEmpty() && app.callbacks.isEmpty() && app.components.isEmpty() && immersive.listeners.isEmpty())
    check(BackgroundEntry.active.isEmpty() && store.hasImage(app) && !shared.recycled)
    Build.VERSION.SDK_INT = 33
    toggle(settings.KEY_ENABLE, true)
    val next = app.callbacks.single()
    check(next !== lifecycle)
    next.onActivityResumed(first); Queue.decode()
    check(!first.window.fit && first.overlay().visibility == View.VISIBLE)
    val late = ImageView(first).apply { isAttachedToWindow = true }
    BackgroundEntry.preview().emit(late)
    check(first.overlay().visibility == View.GONE)
    first.window.statusBarColor = 777
    next.onActivityDestroyed(first)
    check(first.isClean() && late.listeners.isEmpty() && first.window.fit && first.window.statusBarColor == 777)
    feature.close(); feature.close()
    check(prefs.listeners.isEmpty() && immersive.listeners.isEmpty() && app.callbacks.isEmpty() && app.components.isEmpty())
    check(BackgroundEntry.active.isEmpty() && Queue.delayed.isEmpty() && Queue.workers.isEmpty() && Queue.ui.isEmpty())
}

fun main() {
    policyAndStorage()
    println("PASS globalbackground: exact exclusions, sample/copy limits, atomic replace, cancellation, stale revisions and clear")
    subscriptionsAndDimming()
    println("PASS globalbackground: shared chat subscriptions, loader isolation, failure cleanup, independent dimming and conditional restore")
    windowsAndResources()
    check(t.mma.utils.KavaReflector.nativeLookups == 0) { "non-3220 host called native startup accessor" }
    println("PASS globalbackground: shared decode, overlay, preview isolation, immersive handoff, bar restore, teardown and restart")
}
'''


def main():
    # Keep generated owner/subscription class paths below Windows MAX_PATH on CI mirrors.
    with tempfile.TemporaryDirectory(prefix='bg') as temp:
        folder = Path(temp)
        harness = {f'{name}.kt': source for name, source in STUBS.items()}
        harness['Probe.kt'] = PROBE
        fixtures = write_stubs(folder, harness)
        java, stdlib, output = compile_kotlin(folder, [*SOURCES, *fixtures])
        subprocess.run([java, '-Xmx128m', '-cp', os.pathsep.join(map(str, (output, stdlib))),
                        't.mma.hooks.items.globalbackground.ProbeKt'], cwd=folder, check=True, timeout=30)


if __name__ == '__main__':
    main()
