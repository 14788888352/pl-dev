"""Execute the real dialog-local media preview against deterministic Android JVM fixtures.

Covers bounded background work, generation/instance ownership, sampling/EXIF,
API27 scaled video extraction, emoji decodeData wiring, detach and bitmap disposal.
Fixtures model API contracts, not device codec behavior or the actual WeChat UI.
Run only in GitHub CI: python3 scripts/test_friend_direct_media_preview.py
"""
from __future__ import annotations

import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
PRODUCTION = ROOT / "app/src/main/java/t/mma/hooks/items/floatingchat/FriendDirectMediaPreview.kt"
FIXTURES = {
    "Context.kt": r'''package android.content
class Metrics { var widthPixels = 800; var heightPixels = 1000; var density = 1f }
class Resources { val displayMetrics = Metrics() }
open class Context { val resources = Resources() }
''',
    "Build.kt": r'''package android.os
import java.util.concurrent.ConcurrentLinkedQueue
object Build { object VERSION { var SDK_INT = 33 } }
class Looper { companion object { fun getMainLooper() = Looper() } }
class Handler(looper: Looper) {
    fun post(job: Runnable): Boolean { jobs.add(job); return true }
    companion object {
        val jobs = ConcurrentLinkedQueue<Runnable>()
        fun drain() { while (true) { val job = jobs.poll() ?: return; job.run() } }
    }
}
''',
    "View.kt": r'''package android.view
import android.content.Context
open class View(val context: Context) {
    val resources get() = context.resources
    var width = 600
    var paddingLeft = 0
    var paddingRight = 0
    var visibility = VISIBLE
    var contentDescription: CharSequence? = null
    var background: Any? = null
    var layoutParams: ViewGroup.LayoutParams = ViewGroup.LayoutParams(-1, -2)
    private val listeners = mutableListOf<OnAttachStateChangeListener>()
    interface OnAttachStateChangeListener {
        fun onViewAttachedToWindow(view: View)
        fun onViewDetachedFromWindow(view: View)
    }
    fun addOnAttachStateChangeListener(listener: OnAttachStateChangeListener) { listeners.add(listener) }
    fun removeOnAttachStateChangeListener(listener: OnAttachStateChangeListener) { listeners.remove(listener) }
    fun detachForTest() { listeners.toList().forEach { it.onViewDetachedFromWindow(this) } }
    fun setPadding(left: Int, top: Int, right: Int, bottom: Int) { paddingLeft = left; paddingRight = right }
    protected open fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) { }
    companion object { const val VISIBLE = 0; const val GONE = 8 }
}
open class ViewGroup(context: Context) : View(context) {
    open class LayoutParams(var width: Int, var height: Int)
    val children = mutableListOf<View>()
    fun addView(view: View, params: LayoutParams) { view.layoutParams = params; children.add(view) }
}
''',
    "Widgets.kt": r'''package android.widget
import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
open class LinearLayout(context: Context) : ViewGroup(context) {
    var orientation = 0
    class LayoutParams(width: Int, height: Int) : ViewGroup.LayoutParams(width, height)
    companion object { const val VERTICAL = 1 }
}
class ImageView(context: Context) : View(context) {
    enum class ScaleType { FIT_CENTER }
    var scaleType = ScaleType.FIT_CENTER
    var adjustViewBounds = false
    var maxHeight = Int.MAX_VALUE
    var shown: Bitmap? = null
    fun setImageBitmap(bitmap: Bitmap?) { check(bitmap?.isRecycled != true); shown = bitmap }
    fun setImageDrawable(drawable: Any?) { shown = null }
}
class TextView(context: Context) : View(context) {
    var text: CharSequence = ""
    var textSize = 0f
    fun setTextColor(value: Int) { }
}
''',
    "Drawable.kt": r'''package android.graphics.drawable
class GradientDrawable { var cornerRadius = 0f; fun setColor(value: Int) { } }
''',
    "Graphics.kt": r'''package android.graphics
import fixture.Decodes
import java.io.File
import java.nio.ByteBuffer
class Bitmap(val width: Int, val height: Int, val key: String) {
    @Volatile var isRecycled = false
    fun recycle() { check(!isRecycled) { "double recycle $key" }; isRecycled = true }
    init { Decodes.bitmaps.add(this) }
    companion object {
        fun createScaledBitmap(source: Bitmap, width: Int, height: Int, filter: Boolean) = Bitmap(width, height, source.key + ":scale")
        fun createBitmap(source: Bitmap, x: Int, y: Int, width: Int, height: Int, matrix: Matrix, filter: Boolean): Bitmap =
            if (kotlin.math.abs(matrix.rotation.toInt()) % 180 == 90) Bitmap(height, width, source.key + ":rotate")
            else Bitmap(width, height, source.key + ":flip")
    }
}
class Matrix {
    var rotation = 0f
    fun setScale(x: Float, y: Float) { }
    fun setRotate(value: Float) { rotation = value }
    fun postScale(x: Float, y: Float) { }
}
object BitmapFactory {
    class Options { var inJustDecodeBounds = false; var outWidth = 0; var outHeight = 0; var inSampleSize = 1 }
    fun decodeFile(path: String, options: Options): Bitmap? = decode(File(path).name, options)
    fun decodeByteArray(bytes: ByteArray, offset: Int, size: Int, options: Options): Bitmap? = decode("emoji_${bytes[0]}", options)
    private fun decode(key: String, options: Options): Bitmap? {
        val dimensions = Decodes.dimensions(key)
        if (options.inJustDecodeBounds) { options.outWidth = dimensions.first; options.outHeight = dimensions.second; return null }
        Decodes.samples.add(options.inSampleSize)
        return Decodes.render(key, dimensions.first / options.inSampleSize, dimensions.second / options.inSampleSize)
    }
}
class ImageDecoder {
    class Source(val key: String)
    class Size(val width: Int, val height: Int)
    class ImageInfo(val size: Size)
    var allocator = 0
    private var width = 0
    private var height = 0
    fun setTargetSize(w: Int, h: Int) { width = w; height = h }
    companion object {
        const val ALLOCATOR_SOFTWARE = 1
        fun createSource(file: File) = Source(file.name)
        fun createSource(bytes: ByteBuffer) = Source("emoji_${bytes.get(0)}")
        fun decodeBitmap(source: Source, listener: (ImageDecoder, ImageInfo, Source) -> Unit): Bitmap {
            val dimensions = Decodes.dimensions(source.key)
            val decoder = ImageDecoder()
            listener(decoder, ImageInfo(Size(dimensions.first, dimensions.second)), source)
            check(decoder.allocator == ALLOCATOR_SOFTWARE)
            return Decodes.render(source.key, decoder.width, decoder.height)
        }
    }
}
''',
    "Media.kt": r'''package android.media
import android.graphics.Bitmap
import fixture.Decodes
import java.io.File
class ExifInterface(path: String) {
    private val key = File(path).name
    fun getAttributeInt(tag: String, fallback: Int) = Decodes.orientations[key] ?: fallback
    companion object { const val TAG_ORIENTATION = "Orientation"; const val ORIENTATION_NORMAL = 1 }
}
class MediaMetadataRetriever {
    private var key = ""
    fun setDataSource(path: String) { key = File(path).name }
    fun extractMetadata(tag: Int): String? = when (tag) {
        METADATA_KEY_VIDEO_WIDTH -> "3840"
        METADATA_KEY_VIDEO_HEIGHT -> "2160"
        METADATA_KEY_VIDEO_ROTATION -> "0"
        else -> null
    }
    fun getScaledFrameAtTime(time: Long, option: Int, width: Int, height: Int): Bitmap {
        check(time == 0L && option == OPTION_CLOSEST_SYNC)
        Decodes.scaled.incrementAndGet()
        return Decodes.render(key, width, height)
    }
    fun getFrameAtTime(time: Long, option: Int): Bitmap {
        Decodes.unscaled.incrementAndGet()
        return Decodes.render(key, 3840, 2160)
    }
    fun release() { Decodes.releases.incrementAndGet() }
    companion object {
        const val METADATA_KEY_VIDEO_WIDTH = 1
        const val METADATA_KEY_VIDEO_HEIGHT = 2
        const val METADATA_KEY_VIDEO_ROTATION = 3
        const val OPTION_CLOSEST_SYNC = 2
    }
}
''',
    "Apis.kt": r'''package t.mma.hooks.api.core
object WeChatApis { fun media() = MediaApi() }
class MediaApi { fun emojis() = EmojiApi() }
class EmojiApi {
    fun decodeData(md5: String): ByteArray? {
        fixture.Decodes.lastMd5 = md5
        return if (md5 == "missing") null else byteArrayOf(7)
    }
}
''',
    "Boundary.kt": r'''package t.mma.hooks.items.floatingchat
object FriendDirectDialogs {
    val failures = java.util.concurrent.ConcurrentLinkedQueue<String>()
    fun report(stage: String, error: Throwable) { failures.add(stage) }
}
class FriendDirectPickerBridge {
    enum class Kind { IMAGE, VIDEO }
    class Media(val path: String, val mimeType: String, val kind: Kind)
}
''',
    "Fixture.kt": r'''package fixture
import android.graphics.Bitmap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
object Decodes {
    class Gate { val entered = CountDownLatch(1); val release = CountDownLatch(1) }
    val gates = ConcurrentHashMap<String, Gate>()
    val bitmaps = ConcurrentLinkedQueue<Bitmap>()
    val samples = ConcurrentLinkedQueue<Int>()
    val orientations = ConcurrentHashMap<String, Int>()
    val scaled = AtomicInteger()
    val unscaled = AtomicInteger()
    val releases = AtomicInteger()
    val active = AtomicInteger()
    val maximum = AtomicInteger()
    @Volatile var lastMd5 = ""
    fun dimensions(key: String): Pair<Int, Int> = if (key.startsWith("tall")) 1000 to 4000 else 4000 to 2000
    fun render(key: String, width: Int, height: Int): Bitmap {
        val running = active.incrementAndGet()
        maximum.updateAndGet { maxOf(it, running) }
        try {
            gates[key]?.let { gate ->
                gate.entered.countDown()
                // Simulate a native codec which ignores interruption and returns a bitmap anyway.
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
                while (gate.release.count != 0L) {
                    check(System.nanoTime() < deadline) { "codec fixture was never released: $key" }
                    try { gate.release.await(10, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { }
                }
            }
            return Bitmap(width, height, key)
        } finally { active.decrementAndGet() }
    }
}
''',
    "Main.kt": r'''package t.mma.hooks.items.floatingchat
import android.content.Context
import android.os.Build
import android.os.Handler
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import fixture.Decodes as D
import java.io.File
import java.util.concurrent.TimeUnit
private var cases = 0
private val files = mutableListOf<File>()
private val previews = mutableListOf<FriendDirectMediaPreview>()
private fun owner() = FriendDirectMediaPreview(Context()).also { previews.add(it) }
private fun media(name: String, video: Boolean = false): FriendDirectPickerBridge.Media {
    val directory = java.nio.file.Files.createTempDirectory("pl-preview-").toFile()
    files.add(directory)
    val file = File(directory, name).apply { writeBytes(byteArrayOf(1, 2, 3)) }
    return FriendDirectPickerBridge.Media(file.absolutePath, if (video) "video/mp4" else "image/jpeg",
        if (video) FriendDirectPickerBridge.Kind.VIDEO else FriendDirectPickerBridge.Kind.IMAGE)
}
private fun image(view: FriendDirectMediaPreview) = view.children[0] as ImageView
private fun status(view: FriendDirectMediaPreview) = (view.children[1] as TextView).text.toString()
private fun await(drain: Boolean = true, predicate: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
    while (!predicate()) {
        if (drain) Handler.drain()
        check(System.nanoTime() < deadline) { "preview fixture timed out" }
        Thread.yield()
    }
    if (drain) Handler.drain()
}
private fun pass(label: String) { cases++; println("PASS $label") }
fun main() {
    try {
        run {
            val view = owner(); check(view.visibility == View.GONE)
            view.clearSelection(); check(view.visibility == View.GONE)
            view.showMedia(media("wide.jpg"))
            await { image(view).shown != null }
            val bitmap = image(view).shown!!
            check(bitmap.width <= 1024 && bitmap.height <= 240)
            check(image(view).scaleType == ImageView.ScaleType.FIT_CENTER && image(view).adjustViewBounds)
            check(view.visibility == View.VISIBLE && status(view).contains("图片"))
            view.showMedia(media("tall.jpg")); await { image(view).shown?.key == "tall.jpg" }
            check(bitmap.isRecycled)
            check(image(view).shown!!.height > image(view).shown!!.width)
            check(image(view).layoutParams.height <= 240)
            view.close(); check(image(view).shown == null && view.visibility == View.GONE)
            pass("no-selection GONE, bounded FIT_CENTER image and tall-image replacement own their bitmaps")
        }
        run {
            val view = owner(); val md5 = "0123456789abcdef0123456789abcdef"
            view.showEmoji(md5); await { image(view).shown != null }
            check(D.lastMd5 == md5 && image(view).shown!!.key == "emoji_7")
            view.close(); pass("emoji uses the existing media().emojis().decodeData(md5) byte API")
        }
        for (sdk in listOf(27, 28, 33)) {
            Build.VERSION.SDK_INT = sdk
            val view = owner(); val before = D.releases.get()
            view.showMedia(media("video_$sdk.mp4", true)); await { image(view).shown != null }
            check(image(view).shown!!.width <= 1024 && image(view).shown!!.height <= 240)
            check(D.releases.get() == before + 1 && D.unscaled.get() == 0)
            view.close(); pass("API$sdk uses scaled first-sync video frame and releases retriever")
        }
        Build.VERSION.SDK_INT = 27
        run {
            val view = owner(); val input = media("rotated.jpg")
            D.orientations["rotated.jpg"] = 6
            view.showMedia(input); await { image(view).shown != null }
            check(D.samples.any { it > 1 })
            check(image(view).shown!!.key.contains(":rotate"))
            check(image(view).shown!!.height > image(view).shown!!.width)
            check(File(input.path).isFile) { "preview must never own the send input" }
            view.close(); view.close()
            pass("API27 sampled BitmapFactory image applies EXIF rotation and preserves send input")
        }
        Build.VERSION.SDK_INT = 33
        run {
            val view = owner(); val gate = D.Gate(); D.gates["old.jpg"] = gate
            view.showMedia(media("old.jpg")); check(gate.entered.await(5, TimeUnit.SECONDS))
            view.showMedia(media("new.jpg")); await { image(view).shown?.key == "new.jpg" }
            gate.release.countDown()
            await { D.bitmaps.any { it.key == "old.jpg" && it.isRecycled } }
            check(image(view).shown?.key == "new.jpg")
            view.close(); pass("late uninterruptible decode cannot overwrite a newer selection")
        }
        run {
            val view = owner(); val gate = D.Gate(); D.gates["clear.jpg"] = gate
            view.showMedia(media("clear.jpg")); check(gate.entered.await(5, TimeUnit.SECONDS))
            view.clearSelection(); check(view.visibility == View.GONE)
            gate.release.countDown(); await { D.bitmaps.any { it.key == "clear.jpg" && it.isRecycled } }
            check(image(view).shown == null); view.close()
            pass("clearing selection cancels work and recycles output from interruption-ignoring codec")
        }
        run {
            val view = owner(); view.showMedia(media("queued_ui.jpg"))
            await(drain = false) { Handler.jobs.isNotEmpty() }
            view.close(); Handler.drain()
            check(D.bitmaps.filter { it.key == "queued_ui.jpg" }.all { it.isRecycled })
            check(image(view).shown == null)
            pass("close between decode and UI delivery recycles the undelivered bitmap")
        }
        run {
            val view = owner(); val gate = D.Gate(); D.gates["detach.jpg"] = gate
            view.showMedia(media("detach.jpg")); check(gate.entered.await(5, TimeUnit.SECONDS))
            view.detachForTest(); view.showMedia(media("after_detach.jpg"))
            gate.release.countDown(); await { D.bitmaps.any { it.key == "detach.jpg" && it.isRecycled } }
            check(D.bitmaps.none { it.key == "after_detach.jpg" } && view.visibility == View.GONE)
            pass("detach closes the instance, rejects future selection and disposes in-flight output")
        }
        run {
            val old = owner(); val gate = D.Gate(); D.gates["instance.jpg"] = gate
            old.showMedia(media("instance.jpg")); check(gate.entered.await(5, TimeUnit.SECONDS)); old.close()
            val current = owner(); current.showMedia(media("current.jpg")); await { image(current).shown != null }
            gate.release.countDown(); await { D.bitmaps.any { it.key == "instance.jpg" && it.isRecycled } }
            check(image(current).shown?.key == "current.jpg"); current.close()
            pass("a closed dialog instance cannot deliver into a later dialog")
        }
        run {
            val view = owner(); view.showEmoji("missing")
            await { status(view).contains("预览暂不可用") }
            check(image(view).visibility == View.GONE && view.visibility == View.VISIBLE)
            view.close(); pass("decode failure keeps a visible status without inventing a preview bitmap")
        }
        run {
            val first = owner(); val second = owner()
            val gate1 = D.Gate(); val gate2 = D.Gate()
            D.gates["busy1.jpg"] = gate1; D.gates["busy2.jpg"] = gate2
            first.showMedia(media("busy1.jpg")); second.showMedia(media("busy2.jpg"))
            check(gate1.entered.await(5, TimeUnit.SECONDS) && gate2.entered.await(5, TimeUnit.SECONDS))
            val waiting = (0..4).map { n -> owner().also { it.showMedia(media("waiting$n.jpg")) } }
            check(status(waiting.last()).contains("预览暂不可用"))
            check(FriendDirectDialogs.failures.contains("媒体预览入队"))
            waiting.forEach { it.close() }; first.close(); second.close()
            gate1.release.countDown(); gate2.release.countDown()
            await { D.active.get() == 0 }
            check(D.maximum.get() <= 2)
            pass("shared pool bounds all dialog instances to two decoders/four queued jobs; rejection stays contained")
        }
        await { D.bitmaps.all { it.isRecycled } }
        Handler.drain()
        check(D.bitmaps.all { it.isRecycled }) { "owned/stale bitmap leaked" }
        println("PASS $cases executed production media-preview fixture cases")
    } finally {
        D.gates.values.forEach { it.release.countDown() }
        previews.forEach { it.close() }
        Handler.drain()
        files.forEach { it.deleteRecursively() }
    }
}
''',
}


def main() -> None:
    libraries = Path(os.environ.get("KOTLIN_LIB_DIR", "/tmp/pl-kotlin-libs"))
    jars = sorted(libraries.glob("*.jar"))
    stdlib = [p for p in jars if p.name.startswith("kotlin-stdlib-")]
    if not stdlib or not any(p.name.startswith("kotlin-compiler-embeddable-") for p in jars):
        raise SystemExit(f"Missing compiler/stdlib in {libraries}; no preview regression executed")
    for jar in jars:
        if not zipfile.is_zipfile(jar):
            raise SystemExit(f"Invalid compiler dependency: {jar}")
    classpath = os.pathsep.join(map(str, jars))
    with tempfile.TemporaryDirectory(prefix="pl-friend-preview-") as temporary:
        directory = Path(temporary)
        sources = []
        for name, content in FIXTURES.items():
            path = directory / name
            path.write_text(content, encoding="utf-8")
            sources.append(path)
        out = directory / "classes"
        subprocess.run([
            "java", "-Xmx512m", "-cp", classpath,
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-jvm-target", "17",
            "-nowarn", "-no-stdlib", "-no-reflect", "-classpath", str(stdlib[0]),
            "-d", str(out), *map(str, sources), str(PRODUCTION),
        ], cwd=ROOT, check=True, timeout=120)
        subprocess.run([
            "java", "-cp", str(out) + os.pathsep + classpath,
            "t.mma.hooks.items.floatingchat.MainKt",
        ], cwd=ROOT, check=True, timeout=60)


if __name__ == "__main__":
    main()
