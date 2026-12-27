#!/usr/bin/env python3
"""Exercise unchanged UI image loading with real JVM coroutines and local HTTP IO.

No Gradle, downloads, hooks or device execution. AvatarImageLoader is compiled
byte-for-byte; the real existing AvatarMemoryCache and portrait draw/Crown View
blocks are extracted unchanged. Android Bitmap/Canvas/View and Compose image
wrappers are explicit JVM fixtures. These fixtures record requested decode sizes,
thread/IO counts, crop geometry and draw allocations, not Android pixel rendering.
Two isolated negative mutations must compile and fail their specific assertions.
--sdk additionally compiles the full loader plus the real cache against cached
Android/Compose APIs. The separate check_branch_authors_sdk.py covers the full View.
Evidence and all generated files stay outside the repository by default.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import zipfile

sys.dont_write_bytecode = True
import check_native_jump_bar_sdk as tools
import check_voice_panel_ui_sdk as sdk
import test_branch_authors_ui as fragments

ROOT = Path(__file__).resolve().parents[1]
UI = ROOT / "app/src/main/java/t/mma/ui/miuix"
LOADER = UI / "AvatarImageLoader.kt"
VIEW = UI / "BranchAuthorsView.kt"
CACHE = UI / "MiuixSettingsPage.kt"
CALLERS = [UI / "MiuixSettingsPagePart22.kt", UI / "MiuixSettingsPagePart23.kt"]

BOUNDARIES = {
    "Graphics.kt": r'''package android.graphics
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
class Rect(var left:Int=0,var top:Int=0,var right:Int=0,var bottom:Int=0) {
    init { constructed++ }
    fun set(l:Int,t:Int,r:Int,b:Int) {left=l;top=t;right=r;bottom=b}
    companion object {var constructed=0}
}
class RectF(var left:Float=0f,var top:Float=0f,var right:Float=0f,var bottom:Float=0f) {
    fun set(l:Float,t:Float,r:Float,b:Float) {left=l;top=t;right=r;bottom=b}
}
class Path {
    enum class Direction {CW}
    fun rewind() {};fun addCircle(x:Float,y:Float,r:Float,d:Direction) {}
    fun moveTo(x:Float,y:Float) {};fun lineTo(x:Float,y:Float) {};fun close() {}
}
open class Shader
class Matrix {
    var degrees=0f;var x=0f;var y=0f
    init {constructed++}
    fun setRotate(value:Float) {degrees=value;x=0f;y=0f}
    fun postTranslate(dx:Float,dy:Float) {x+=dx;y+=dy}
    companion object {var constructed=0}
}
class SweepGradient(val x:Float,val y:Float,val colors:IntArray,positions:FloatArray?):Shader() {
    var degrees=0f;var tx=0f;var ty=0f
    init {constructed++}
    fun setLocalMatrix(m:Matrix) {degrees=m.degrees;tx=m.x;ty=m.y}
    companion object {var constructed=0}
}
class Paint(flags:Int=0) {
    enum class Style {FILL,STROKE};enum class Align {CENTER}
    var style=Style.FILL;var shader:Shader?=null;var color=0;var strokeWidth=0f
    var textAlign=Align.CENTER;var textSize=0f;var alpha=255
    fun ascent()=-10f;fun descent()=2f
    companion object {const val ANTI_ALIAS_FLAG=1;const val FILTER_BITMAP_FLAG=2}
}
class Bitmap(val width:Int,val height:Int,val tag:String="") {
    val allocationByteCount=width*height*4
    var isRecycled=false
    fun recycle() {isRecycled=true}
    enum class Config {ARGB_8888}
}
object BitmapFactory {
    class Options {
        var inJustDecodeBounds=false;var outWidth=0;var outHeight=0;var inSampleSize=1
        var inPreferredConfig=Bitmap.Config.ARGB_8888
    }
    data class Decode(val source:String,val bounds:Boolean,val sample:Int,val thread:String)
    val calls=CopyOnWriteArrayList<Decode>()
    val pixels=AtomicInteger()
    @Volatile var beforePixels:((String)->Unit)?=null
    fun decodeFile(path:String,options:Options):Bitmap? = decode(
        File(path).inputStream().bufferedReader().use {it.readLine().orEmpty()},path,options)
    fun decodeByteArray(data:ByteArray,offset:Int,size:Int,options:Options):Bitmap? = decode(
        String(data,offset,minOf(size,256)).substringBefore('\n'),"http",options)
    private fun decode(header:String,source:String,o:Options):Bitmap? {
        calls.add(Decode(source,o.inJustDecodeBounds,o.inSampleSize,Thread.currentThread().name))
        val m=Regex("IMG:(\\d+):(\\d+):([^\\n]+)").matchEntire(header)
        if(m==null) {o.outWidth=-1;o.outHeight=-1;return null}
        val width=m.groupValues[1].toInt();val height=m.groupValues[2].toInt()
        o.outWidth=width;o.outHeight=height
        if(o.inJustDecodeBounds)return null
        beforePixels?.invoke(source)
        pixels.incrementAndGet()
        return Bitmap((width-1)/o.inSampleSize+1,(height-1)/o.inSampleSize+1,m.groupValues[3])
    }
    fun clear() {calls.clear();pixels.set(0);beforePixels=null}
}
class Canvas {
    var imageCalls=0;var textCalls=0;var crop=listOf<Int>();var destination=listOf<Float>()
    var rim:SweepGradient?=null
    fun save() {};fun restore() {};fun clipPath(path:Path) {}
    fun drawCircle(x:Float,y:Float,r:Float,p:Paint) {if(p.shader is SweepGradient)rim=p.shader as SweepGradient}
    fun drawBitmap(b:Bitmap,s:Rect,d:RectF,p:Paint) {
        imageCalls++;crop=listOf(s.left,s.top,s.right,s.bottom)
        destination=listOf(d.left,d.top,d.right,d.bottom)
    }
    fun drawText(text:String,x:Float,y:Float,p:Paint) {textCalls++}
    fun drawPath(path:Path,p:Paint) {};fun drawLine(x:Float,y:Float,x2:Float,y2:Float,p:Paint) {}
    fun drawRoundRect(l:Float,t:Float,r:Float,b:Float,rx:Float,ry:Float,p:Paint) {}
}
''',
    "ImageBitmap.kt": '''package androidx.compose.ui.graphics
import android.graphics.Bitmap
class ImageBitmap(val bitmap:Bitmap) {val width get()=bitmap.width;val height get()=bitmap.height}
fun Bitmap.asImageBitmap()=ImageBitmap(this)
fun ImageBitmap.asAndroidBitmap()=bitmap
''',
    "Context.kt": '''package android.content
class Context
''',
    "View.kt": '''package android.view
import android.content.Context
import android.graphics.Canvas
open class View(val context:Context) {
    var width=240;var height=260;var contentDescription:String?=null
    var isAttachedToWindow=false;var isShown=true;var windowVisibility=VISIBLE;var focused=true
    fun hasWindowFocus()=focused
    fun invalidate() {}
    open fun onDraw(canvas:Canvas) {}
    open fun onAttachedToWindow() {isAttachedToWindow=true}
    open fun onDetachedFromWindow() {isAttachedToWindow=false}
    open fun onWindowVisibilityChanged(value:Int) {windowVisibility=value}
    open fun onWindowFocusChanged(value:Boolean) {focused=value}
    open fun onVisibilityChanged(view:View,value:Int) {isShown=value==VISIBLE}
    companion object {const val VISIBLE=0}
}
''',
    "Animator.kt": fragments.BOUNDARIES["Animator.kt"],
}

HARNESS = r'''
private var assertions=0
private var cases=0
private fun verify(value:Boolean,message:String) {assertions++;check(value){message}}
private suspend fun test(name:String,body:suspend ()->Unit) {body();cases++;println("PASS CASE: $name")}
private fun portraitFile(root:File,name:String,w:Int,h:Int,bytes:Long=0):File = File(root,name).apply {
    writeText("IMG:$w:$h:$name\n")
    if(bytes>0)java.io.RandomAccessFile(this,"rw").use {it.setLength(bytes)}
}
private fun reset() {AvatarMemoryCache.trimMemory();BitmapFactory.clear()}
private fun assertSmall(image:ImageBitmap?) {
    verify(image!=null && image.width<=512 && image.height<=512,"sampling limits decoded longest edge")
}
private fun await(latch:CountDownLatch) {check(latch.await(5,TimeUnit.SECONDS)){"fixture latch timeout"}}

fun main(args:Array<String>)=runBlocking {
    val root=File(args[0]).apply {mkdirs()}
    val small=portraitFile(root,"small",96,64)
    val large=portraitFile(root,"large",4096,3072,9L*1024*1024)
    val panorama=portraitFile(root,"panorama",16384,1)
    val invalid=File(root,"invalid").apply {writeText("invalid image")}
    val calls=ConcurrentHashMap<String,AtomicInteger>()
    val order=CopyOnWriteArrayList<String>()
    val streamEntered=CountDownLatch(1);val streamRelease=CountDownLatch(1)
    val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
    val executor=Executors.newFixedThreadPool(6)
    server.executor=executor
    server.createContext("/") { exchange ->
        val path=exchange.requestURI.path
        calls.computeIfAbsent(path){AtomicInteger()}.incrementAndGet();order.add(path)
        try {
            if(path=="/failed") {exchange.sendResponseHeaders(500,-1)}
            else {
                val header=if(path=="/invalid")"bad image\n" else "IMG:4096:3072:$path\n"
                exchange.sendResponseHeaders(200,0)
                exchange.responseBody.use { output ->
                    if(path=="/shared")Thread.sleep(60)
                    output.write(header.toByteArray());output.flush()
                    if(path=="/slow") {streamEntered.countDown();await(streamRelease);output.write(ByteArray(4096))}
                    if(path=="/large")repeat(9) {output.write(ByteArray(1024*1024))}
                }
            }
        } finally {exchange.close()}
    }
    server.start()
    val base="http://127.0.0.1:${server.address.port}"
    fun count(path:String)=calls[path]?.get() ?: 0
    try {
        test("local sampling preserves small images and accepts encoded files above 8 MiB") {
            reset()
            val original=AvatarImageLoader.load(listOf(small.path))
            verify(original?.width==96 && original.height==64,"small source remains native size")
            val sampled=AvatarImageLoader.load(listOf(large.path));assertSmall(sampled)
            verify(sampled?.bitmap?.tag=="large","local source identity preserved")
            verify(BitmapFactory.calls.none {it.thread=="main"},"all shared decode work off caller thread")
            verify(BitmapFactory.calls.count {!it.bounds}==2,"one pixel decode for each local source")
            assertSmall(AvatarImageLoader.load(listOf(panorama.path)))
        }
        test("same-key concurrent HTTP loads share one GET and decoded cache entry") {
            reset();val before=count("/shared")
            val images=coroutineScope {List(32){async {AvatarImageLoader.load(listOf("$base/shared"))}}.awaitAll()}
            assertSmall(images.first())
            verify(count("/shared")-before==1,"same-key duplicate HTTP IO eliminated")
            verify(images.all {it===images.first()},"same-key requests reuse image identity")
            verify(BitmapFactory.pixels.get()==1,"same-key duplicate pixel decoding eliminated")
        }
        test("HTTP body above former proposed cap remains valid and uses one request") {
            reset();val before=count("/large")
            assertSmall(AvatarImageLoader.load(listOf("$base/large")))
            verify(count("/large")-before==1,"large remote body uses one GET")
        }
        test("production shared wrapper resolves host avatar sources on IO") {
            reset();SourceThread.name=""
            val image=loadAvatarBitmap("id",small.path,"")
            verify(image?.width==96 && SourceThread.name.isNotEmpty() && SourceThread.name!="main","host avatar source arguments evaluated on IO")
        }
        test("original source fallback order and successful cache hits remain intact") {
            reset();order.clear()
            val sources=listOf("$base/failed","$base/invalid",small.path,large.path)
            val image=AvatarImageLoader.load(sources)
            verify(image?.bitmap?.tag=="small","primary failure keeps local fallback semantics")
            verify(order==listOf("/failed","/invalid"),"primary/backup network order unchanged")
            verify(BitmapFactory.calls.none {it.source==large.path},"stop after first valid source")
            val before=BitmapFactory.calls.size
            verify(AvatarImageLoader.load(sources)===image,"successful result cached")
            verify(BitmapFactory.calls.size==before,"cache hit avoids source IO/decode")
            val failed=listOf(invalid.path)
            verify(AvatarImageLoader.load(failed)==null,"failed source remains null")
            val after=BitmapFactory.calls.size
            verify(AvatarImageLoader.load(failed)==null && BitmapFactory.calls.size>after,"failures remain retryable, no negative cache")
            verify(AvatarImageLoader.load(emptyList())==null,"empty input remains empty")
        }
        test("independent sources have at most two simultaneous pixel decodes") {
            reset();val active=AtomicInteger();val maximum=AtomicInteger()
            BitmapFactory.beforePixels={
                val now=active.incrementAndGet();maximum.accumulateAndGet(now,::maxOf)
                try {Thread.sleep(40)}finally {active.decrementAndGet()}
            }
            val files=List(12){portraitFile(root,"batch$it",4096,3072)}
            coroutineScope {files.map {file->async {AvatarImageLoader.load(listOf(file.path))}}.awaitAll()}
            verify(maximum.get()==2,"global decode concurrency is exactly two under load")
            verify(active.get()==0,"all decode slots released")
            BitmapFactory.beforePixels=null
        }
        test("cancelled owner publishes neither cache nor UI result, next row can retry") {
            reset();val entered=CountDownLatch(1);val blocked=CountDownLatch(1)
            BitmapFactory.beforePixels={entered.countDown();blocked.await()}
            var delivered=false
            val job=launch {AvatarImageLoader.load(listOf(large.path));delivered=true}
            withContext(Dispatchers.IO){await(entered)}
            withTimeout(5000){job.cancelAndJoin()}
            verify(!delivered && !AvatarMemoryCache.cached(large.path).first,"cancelled owner result isolated")
            BitmapFactory.beforePixels=null
            assertSmall(AvatarImageLoader.load(listOf(large.path)))
        }
        test("source cancellation is rethrown, while ordinary decode failure falls back") {
            reset();BitmapFactory.beforePixels={throw java.util.concurrent.CancellationException("fixture cancellation")}
            var cancelled=false
            try {AvatarImageLoader.load(listOf(large.path,small.path))}
            catch(cause:java.util.concurrent.CancellationException) {cancelled=true}
            verify(cancelled && BitmapFactory.calls.none {it.source==small.path},"source CancellationException rethrown instead of fallback")
            verify(!AvatarMemoryCache.cached(listOf(large.path,small.path).joinToString("|")).first,"source cancellation not cached")
            reset();BitmapFactory.beforePixels={if(it==large.path)throw java.io.IOException("decode fixture")}
            verify(AvatarImageLoader.load(listOf(large.path,small.path))?.bitmap?.tag=="small","ordinary source exception preserves backup fallback")
            BitmapFactory.beforePixels=null
        }
        test("cancelled waiter leaves active load intact and releases its wait") {
            reset();val entered=CountDownLatch(1);val release=CountDownLatch(1)
            BitmapFactory.beforePixels={entered.countDown();await(release)}
            val owner=async {AvatarImageLoader.load(listOf(small.path))}
            withContext(Dispatchers.IO){await(entered)}
            val waiter=async {AvatarImageLoader.load(listOf(small.path))}
            waiter.cancelAndJoin();release.countDown()
            val result=owner.await()
            verify(result?.width==96 && BitmapFactory.pixels.get()==1,"waiter cancellation preserves live owner")
            BitmapFactory.beforePixels=null
        }
        test("remote transfer cancellation prevents fallback and late cached result") {
            reset();var delivered=false
            val sources=listOf("$base/slow",small.path)
            val job=launch {AvatarImageLoader.load(sources);delivered=true}
            withContext(Dispatchers.IO){await(streamEntered)}
            job.cancel();withTimeout(5000){job.join()};streamRelease.countDown()
            verify(!delivered && !AvatarMemoryCache.cached(sources.joinToString("|")).first,"remote cancellation result isolated")
            verify(BitmapFactory.calls.none {it.source==small.path},"cancel does not try unrelated fallback")
            verify(AvatarImageLoader.load(listOf(small.path))!=null,"cancel releases decode semaphore")
        }
        test("existing 8 MiB cache and 64-entry limits still evict by access order") {
            reset()
            repeat(65){AvatarMemoryCache.put("key$it",ImageBitmap(Bitmap(1,1)))}
            verify(!AvatarMemoryCache.cached("key0").first && AvatarMemoryCache.cached("key64").first,"64 entry budget")
            AvatarMemoryCache.trimMemory()
            repeat(9){AvatarMemoryCache.put("big$it",ImageBitmap(Bitmap(512,512)))}
            verify(!AvatarMemoryCache.cached("big0").first && AvatarMemoryCache.cached("big8").first,"8 MiB bitmap budget")
        }
        test("portrait crop and placeholder geometry reuse caller-owned source Rect") {
            val canvas=Canvas();val source=Rect();val destination=RectF();val paint=Paint();val path=Path()
            val author=BranchAuthor("id","作者","portrait",Bitmap(400,200))
            val before=Rect.constructed
            repeat(1000){drawPortrait(canvas,paint,path,source,destination,author,100f,120f,30f)}
            verify(Rect.constructed==before,"portrait draw allocates no new Rect")
            verify(canvas.crop==listOf(100,0,300,200),"same center square crop")
            verify(canvas.destination==listOf(70f,90f,130f,150f),"same portrait destination")
            verify(!author.bitmap!!.isRecycled,"published bitmap remains live")
            drawPortrait(canvas,paint,path,source,destination,author.copy(bitmap=null),100f,120f,30f)
            verify(canvas.textCalls==1,"missing portrait placeholder preserved")
        }
        test("crown frames reuse one native shader/matrix/Rect across resize and phase") {
            val rectangles=Rect.constructed;val matrices=Matrix.constructed;val gradients=SweepGradient.constructed
            val crown=CrownPortrait(Context(),BranchAuthor("id","作者","portrait",Bitmap(512,512)))
            val canvas=Canvas()
            repeat(500){crown.onDraw(canvas)}
            val phase=CrownPortrait::class.java.getDeclaredField("phase").apply {isAccessible=true}
            phase.setFloat(crown,.25f);crown.width=300;crown.height=320;crown.onDraw(canvas)
            verify(Rect.constructed-rectangles==1 && Matrix.constructed-matrices==1 && SweepGradient.constructed-gradients==1,"one drawing object per View, no per-frame allocation")
            val rim=requireNotNull(canvas.rim)
            verify(rim.tx==150f && rim.ty==320f*.58f && rim.degrees==90f,"same center and rotation after resize")
            verify(rim.colors.contentEquals(intArrayOf(0xFF9E6B31.toInt(),0xFFFFE3A5.toInt(),0xFFBF8B48.toInt(),0xFFFFEBC2.toInt(),0xFF9E6B31.toInt())),"original rim palette")
            crown.onAttachedToWindow();verify(ValueAnimator.active.size==1,"visible crown still animates")
            crown.onDetachedFromWindow();verify(ValueAnimator.active.isEmpty(),"detached crown releases animator")
        }
    } finally {
        streamRelease.countDown();server.stop(0);executor.shutdownNow()
    }
    println("PASS UI IMAGE: $cases cases, $assertions assertions; real local HTTP/coroutines; explicit Android graphics fixtures")
}
'''


def body(text: str, marker: str) -> str:
    start = text.index(marker)
    end = fragments.closed_brace(text, text.index("{", start))
    return text[start:end]


def cache_fragment() -> str:
    return body(CACHE.read_text(encoding="utf-8"), "internal object AvatarMemoryCache")


def verify_callers() -> None:
    loading = body(CALLERS[0].read_text(encoding="utf-8"), "suspend fun loadAvatarBitmap")
    if "AvatarImageLoader.load(avatarSources(wxId, primary, backup))" not in loading:
        raise ValueError("Shared avatar API must delegate the original ordered sources")
    if "withContext(Dispatchers.IO)" not in loading:
        raise ValueError("Host path resolution must stay off the caller/UI thread")
    if "AvatarImageLoader.loadSource(value)" not in CALLERS[1].read_text(encoding="utf-8"):
        raise ValueError("Blocking source compatibility wrapper must use the sampled loader")


def image_sdk_classpath(toolchains: list[Path], runtime: list[Path], compiler: list[Path],
                        folder: Path) -> list[Path]:
    """Only the real Android graphics Compose ABI is needed; no local layout assumptions."""
    android, _ = tools.discover_android(toolchains, None)
    configured = [Path(value) for key in ("UI_IMAGE_SDK_CLASSPATH", "COMPOSE_CLASSPATH")
                  for value in os.environ.get(key, "").split(os.pathsep) if value]
    homes = [tc / "gradle-home" for tc in toolchains]
    homes.append(Path(os.environ.get("GRADLE_USER_HOME", str(Path.home() / ".gradle"))))
    candidates = [*configured, *compiler]
    for home in homes:
        modules = home / "caches/modules-2/files-2.1/androidx.compose.ui"
        for artifact in ("ui-graphics-android", "ui-graphics"):
            candidates += sorted((modules / artifact).glob("*/*/*.aar"), reverse=True)
            candidates += sorted((modules / artifact).glob("*/*/*.jar"), reverse=True)
    required = {"androidx/compose/ui/graphics/ImageBitmap.class",
                "androidx/compose/ui/graphics/AndroidImageBitmap_androidKt.class"}
    for index, candidate in enumerate(dict.fromkeys(candidates)):
        if not candidate.is_file():
            continue
        with zipfile.ZipFile(sdk.native_path(candidate)) as archive:
            if candidate.suffix == ".aar":
                if "classes.jar" not in archive.namelist():
                    continue
                target = folder / f"compose-graphics-{index}.jar"
                target.write_bytes(archive.read("classes.jar"))
                with zipfile.ZipFile(target) as classes:
                    valid = required.issubset(classes.namelist())
            else:
                target = candidate
                valid = required.issubset(archive.namelist())
        if valid:
            return list(dict.fromkeys([android, *runtime, *configured, target]))
    raise FileNotFoundError("Cached real Compose ui-graphics required; set UI_IMAGE_SDK_CLASSPATH or COMPOSE_CLASSPATH")


def compile_and_run(java: Path, compiler_cp: list[Path], runtime_cp: list[Path],
                    sources: list[Path], folder: Path, timeout: int, run: bool = True) -> int:
    output = folder / "classes"
    output.mkdir()
    args = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn", "-classpath",
            os.pathsep.join(map(str, runtime_cp)), "-d", str(output), *map(str, sources)]
    argfile = folder / "compiler.args"
    argfile.write_text("\n".join(sdk.arg_quote(a) for a in args) + "\n", encoding="utf-8")
    command = [str(java), "-Xmx512m", "-Dfile.encoding=UTF-8", "-cp",
               os.pathsep.join(map(str, compiler_cp)), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)]
    (folder / "command.json").write_text(json.dumps(command, indent=2), encoding="utf-8")
    code = tools.run_logged(command, folder / "compiler.log", timeout)
    if code or not run:
        return code
    command = [str(java), "-Xmx256m", "--add-modules=jdk.httpserver", "-cp",
               os.pathsep.join(map(str, [output, *runtime_cp])),
               "t.mma.ui.miuix.HarnessKt", str(folder / "data")]
    (folder / "runtime-command.json").write_text(json.dumps(command, indent=2), encoding="utf-8")
    return tools.run_logged(command, folder / "runtime.log", timeout)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--toolchain", type=Path)
    parser.add_argument("--report-dir", type=Path, default=ROOT.parent / "ui-image-performance")
    parser.add_argument("--sdk", action="store_true")
    parser.add_argument("--timeout", type=int, default=120)
    args = parser.parse_args()
    report = args.report_dir.resolve()
    if report == ROOT or ROOT in report.parents or args.timeout <= 0:
        parser.error("Use a positive timeout and report directory outside the repository")
    report.mkdir(parents=True, exist_ok=True)
    run = Path(tempfile.mkdtemp(prefix="run-", dir=report))
    monitored = [LOADER, VIEW, CACHE, *CALLERS]
    before = {str(p.relative_to(ROOT)): sdk.digest(p) for p in monitored}
    result = {"status": "setup", "run_dir": str(run), "gradle_invoked": False,
              "external_network": False, "local_http_executed": False, "device_tested": False,
              "graphics_boundary": "Explicit Bitmap/Canvas/View/Compose image JVM fixtures",
              "transient_remote_encoded_memory": "At most two shared bodies and their transient byte-array copies; no new encoded-size limit",
              "source_sha256_before": before, "negative_controls": []}
    code = 2
    try:
        verify_callers()
        toolchains = tools.existing_toolchains(args.toolchain)
        java, _ = tools.discover_jdk(toolchains)
        compiler_cp, compiler, version, stdlib, annotations = tools.discover_compiler(toolchains)
        coroutines = next(p for p in compiler_cp if p.name.startswith("kotlinx-coroutines-core-jvm-"))
        runtime_cp = [stdlib, annotations, coroutines]
        evidence = []
        view = VIEW.read_text(encoding="utf-8")
        draw = fragments.extract(view, "private fun drawPortrait", evidence, VIEW.name)
        crown = fragments.extract(view, "private class CrownPortrait", evidence, VIEW.name)
        cache = cache_fragment()
        wrapper = fragments.extract(CALLERS[0].read_text(encoding="utf-8"),
            "suspend fun loadAvatarBitmap", evidence, CALLERS[0].name)
        result.update({"kotlin_version": version, "compiler": str(compiler), "java": str(java),
                       "coroutines": str(coroutines), "unchanged_draw_fragments": evidence,
                       "unchanged_cache_fragment_sha256": hashlib.sha256(cache.encode()).hexdigest()})
        imports = '''package t.mma.ui.miuix
import android.content.Context
import android.view.View
import android.animation.ValueAnimator
import android.graphics.*
import androidx.compose.ui.graphics.*
import kotlin.math.*
import java.io.File
import java.net.InetSocketAddress
import com.sun.net.httpserver.HttpServer
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
'''
        model = "internal data class BranchAuthor(val id:String,val nickname:String,val avatar:String,val bitmap:Bitmap?)\n"
        source_boundary = '''private object SourceThread {var name=""}
internal fun avatarSources(wxId:String,primary:String,backup:String):List<String> {
    SourceThread.name=Thread.currentThread().name
    check(SourceThread.name!="main") {"host source resolver ran on caller thread"}
    return listOf(primary,backup).filter {it.isNotBlank()}
}
'''
        harness = imports + model + cache + "\n" + wrapper + "\n" + source_boundary + draw + "\n" + crown + "\n" + HARNESS
        production = LOADER.read_text(encoding="utf-8")
        variants = [("positive", production, None),
                    ("negative-sampling", production.replace(
                        "while ((longest - 1) / sample + 1 > MAX_DIMENSION)", "while (false)"),
                     "sampling limits decoded longest edge"),
                    ("negative-duplicate-io", production.replace(
                        "val lock = sourceLocks[(cacheKey.hashCode() and Int.MAX_VALUE) % sourceLocks.size]",
                        "val lock = Mutex()"), "same-key duplicate HTTP IO eliminated")]
        for name, source, expected_failure in variants:
            folder = run / name
            folder.mkdir()
            copied = folder / LOADER.name
            if name == "positive":
                copied.write_bytes(LOADER.read_bytes())
            else:
                copied.write_text(source, encoding="utf-8")
            if name == "positive" and sdk.digest(copied) != before[str(LOADER.relative_to(ROOT))]:
                raise ValueError("Production loader copy changed")
            inputs = [copied]
            for filename, content in {**BOUNDARIES, "Harness.kt": harness}.items():
                target = folder / filename
                target.write_text(content, encoding="utf-8")
                inputs.append(target)
            status = compile_and_run(java, compiler_cp, runtime_cp, inputs, folder, args.timeout)
            if expected_failure is None:
                if status:
                    raise ValueError("Positive production JVM test failed")
                positive_log = folder / "runtime.log"
                positive_text = positive_log.read_text(encoding="utf-8")
                metrics = re.search(r"PASS UI IMAGE: (\d+) cases, (\d+) assertions", positive_text)
                if metrics is None:
                    raise ValueError("Production JVM run omitted assertion metrics")
                result["local_http_executed"] = True
                result["positive_log"] = str(positive_log)
                result["cases"] = int(metrics[1])
                result["assertions"] = int(metrics[2])
                result["passed_cases"] = re.findall(r"^PASS CASE: (.+)$", positive_text, re.MULTILINE)
            else:
                log = (folder / "runtime.log").read_text(encoding="utf-8") if (folder / "runtime.log").is_file() else ""
                if status == 0 or expected_failure not in log:
                    raise ValueError(f"Negative mutation did not fail intended assertion: {name}")
                result["negative_controls"].append({"name": name, "compiled": True,
                    "intended_assertion_failed": expected_failure, "runtime_exit_code": status})
        if args.sdk:
            folder = run / "real-sdk"
            folder.mkdir()
            classpath = image_sdk_classpath(toolchains, runtime_cp, compiler_cp, folder)
            cache_file = folder / "AvatarMemoryCache.kt"
            cache_file.write_text("package t.mma.ui.miuix\nimport androidx.compose.ui.graphics.*\n" + cache, encoding="utf-8")
            source = folder / LOADER.name
            source.write_bytes(LOADER.read_bytes())
            if compile_and_run(java, compiler_cp, classpath, [source, cache_file], folder, args.timeout, run=False):
                raise ValueError("Full loader real Android/Compose SDK compilation failed")
            result["real_sdk_compiled"] = True
            result["android_sdk_jar"] = str(classpath[0])
        result["status"] = "passed"
        code = 0
    except (OSError, ValueError, StopIteration, subprocess.TimeoutExpired) as error:
        result.update({"status": "failed", "error": f"{type(error).__name__}: {error}"})
        print(result["error"], file=sys.stderr)
    finally:
        after = {str(p.relative_to(ROOT)): sdk.digest(p) for p in monitored}
        result["source_sha256_after"] = after
        result["production_inputs_unchanged"] = before == after
        if before != after:
            code = 2
            result.update({"status": "sources_changed", "error": "Rerun settled production snapshot"})
        result["exit_code"] = code
        (report / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"Evidence: {report / 'result.json'}")
    return code


if __name__ == "__main__":
    raise SystemExit(main())
