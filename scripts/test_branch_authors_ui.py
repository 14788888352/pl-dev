"""Execute unchanged branch-author UI methods with explicit JVM boundary fixtures.

Python 3.10+: python scripts/test_branch_authors_ui.py
Full production Catalog/Layout/Viewport files compile unchanged. Actual root Back,
release and setMembers, wall arrange/touch/listener/detach, Crown lifecycle methods,
and Dialog Back/Dispose/LaunchedEffect bodies are extracted without rewriting them.
Real cached coroutines execute loading and cancellation; four temporary source
mutations must compile and fail their named runtime assertions.
Only Android View/detector/animator/bitmap/context and JSON decoding boundaries are
fixtures: this is logical branch coverage, not real Android input dispatch, Compose
scheduling, org.json parser compatibility, Canvas rendering, or device acceptance.
The separate check_branch_authors_sdk.py supplies real SDK/Compose compilation.
Everything is offline, outside the repository; no Gradle, downloads or APK.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import sys
import tempfile

sys.dont_write_bytecode = True
import check_native_jump_bar_sdk as tools
import check_voice_panel_ui_sdk as sdk

ROOT = Path(__file__).resolve().parents[1]
UI = ROOT / "app/src/main/java/t/mma/ui/miuix"
PRODUCTION = [UI / name for name in ("BranchAuthorsView.kt", "BranchAuthorsDialog.kt",
              "BranchAuthorCatalog.kt", "BranchAuthorLayout.kt", "BranchAuthorViewport.kt")]


def closed_brace(text: str, opening: int) -> int:
    """Locate a Kotlin block, ignoring comment/string braces (including interpolation)."""
    depth, index, mode = 0, opening, "code"
    while index < len(text):
        char = text[index]
        following = text[index:index + 2]
        if mode == "line":
            if char == "\n":
                mode = "code"
        elif mode == "comment":
            if following == "*/":
                mode = "code"
                index += 1
        elif mode in ('"', "'"):
            if char == "\\":
                index += 1
            elif char == mode:
                mode = "code"
        elif mode == "triple":
            if text[index:index + 3] == '"""':
                mode = "code"
                index += 2
        elif following == "//":
            mode = "line"
            index += 1
        elif following == "/*":
            mode = "comment"
            index += 1
        elif text[index:index + 3] == '"""':
            mode = "triple"
            index += 2
        elif char in ('"', "'"):
            mode = char
        elif char == "{":
            depth += 1
        elif char == "}":
            depth -= 1
            if depth == 0:
                return index + 1
        index += 1
    raise ValueError("Unclosed production Kotlin block")


def extract(text: str, marker: str, evidence: list, filename: str, suffix: str = "",
            complete: str | None = None) -> str:
    if text.count(marker) != 1:
        raise ValueError(f"Extraction boundary changed: {filename}: {marker}")
    start = text.index(marker)
    opening = text.index("{", start)
    finish = closed_brace(text, opening)
    if suffix:
        if text[finish:finish + len(suffix)] != suffix:
            raise ValueError(f"Extraction suffix changed: {marker}")
        finish += len(suffix)
    block = text[start:finish]
    if complete is None:
        complete = (UI / filename).read_text(encoding="utf-8")
    if complete.count(block) != 1:
        raise ValueError(f"Extracted fragment is not unique in complete source: {filename}: {marker}")
    evidence.append({"source": filename, "line": complete.count("\n", 0, complete.index(block)) + 1,
                     "marker": marker, "sha256": hashlib.sha256(block.encode()).hexdigest(),
                     "body_unchanged": True, "source_fragment": block})
    return block


BOUNDARIES = {
"View.kt": r'''package android.view
import android.content.Context
open class View(val context: Context = Context()) {
    var width = 420; var height = 800
    var importantForAccessibility = 0
    var isAttachedToWindow = false
    var isShown = true
    var windowVisibility = VISIBLE
    var focused = true
    var clicks = 0; var invalidations = 0
    val removed = mutableListOf<View>()
    var parent: Parent? = Parent()
    fun hasWindowFocus() = focused
    fun invalidate() { invalidations++ }
    fun announceForAccessibility(value: String) {}
    fun removeView(value: View) { removed.add(value) }
    open fun performClick(): Boolean { clicks++; return true }
    open fun onTouchEvent(event: MotionEvent): Boolean = false
    open fun onSizeChanged(w: Int,h: Int,ow: Int,oh: Int) { width=w; height=h }
    open fun onAttachedToWindow() { isAttachedToWindow=true }
    open fun onDetachedFromWindow() { isAttachedToWindow=false }
    open fun onWindowVisibilityChanged(value: Int) { windowVisibility=value }
    open fun onWindowFocusChanged(value: Boolean) { focused=value }
    open fun onVisibilityChanged(view: View,value: Int) { isShown=value==VISIBLE }
    companion object { const val VISIBLE=0; const val GONE=8; const val IMPORTANT_FOR_ACCESSIBILITY_YES=1 }
}
class Parent { var disallowed=false; fun requestDisallowInterceptTouchEvent(value:Boolean) { disallowed=value } }
class MotionEvent(val actionMasked:Int,val x:Float,val y:Float) {
    var recycled=false
    fun recycle() { recycled=true }
    companion object {
        const val ACTION_DOWN=0; const val ACTION_UP=1; const val ACTION_MOVE=2
        const val ACTION_CANCEL=3; const val ACTION_POINTER_DOWN=5
        fun obtain(down:Long,now:Long,action:Int,x:Float,y:Float,meta:Int) = MotionEvent(action,x,y)
    }
}
class ScaleGestureDetector(context:Context,val listener:SimpleOnScaleGestureListener) {
    var scaleFactor=1f; var focusX=0f; var focusY=0f; var isInProgress=false
    val events=mutableListOf<Int>()
    fun onTouchEvent(event:MotionEvent) { events.add(event.actionMasked) }
    open class SimpleOnScaleGestureListener { open fun onScale(detector:ScaleGestureDetector):Boolean=false }
}
class GestureDetector(context:Context,val listener:SimpleOnGestureListener) {
    val events=mutableListOf<Int>()
    fun onTouchEvent(event:MotionEvent) { events.add(event.actionMasked) }
    open class SimpleOnGestureListener {
        open fun onDown(event:MotionEvent):Boolean=false
        open fun onScroll(first:MotionEvent?,current:MotionEvent,dx:Float,dy:Float):Boolean=false
        open fun onDoubleTap(event:MotionEvent):Boolean=false
        open fun onSingleTapConfirmed(event:MotionEvent):Boolean=false
    }
}
''',
"Graphics.kt": r'''package android.graphics
class Rect(val left:Int,val top:Int,val right:Int,val bottom:Int)
class RectF(var left:Float=0f,var top:Float=0f,var right:Float=0f,var bottom:Float=0f) {
    fun set(l:Float,t:Float,r:Float,b:Float) {left=l; top=t; right=r; bottom=b}
    fun contains(x:Float,y:Float) = x>=left && x<right && y>=top && y<bottom
}
class Path { fun rewind() {}; fun moveTo(x:Float,y:Float) {}; fun lineTo(x:Float,y:Float) {}; fun close() {} }
class Paint(flags:Int=0) { companion object { const val ANTI_ALIAS_FLAG=1; const val FILTER_BITMAP_FLAG=2 } }
class Bitmap(val width:Int,val height:Int) {
    var isRecycled=false
    fun recycle() { isRecycled=true }
    enum class Config { ARGB_8888 }
    companion object {
        val outputs=mutableListOf<Bitmap>()
        fun createBitmap(w:Int,h:Int,config:Config) = Bitmap(w,h).also { outputs.add(it) }
    }
}
object BitmapFactory {
    class Options { var inJustDecodeBounds=false; var outWidth=0; var outHeight=0; var inSampleSize=1; var inPreferredConfig=Bitmap.Config.ARGB_8888 }
    var lastSample=0; var lastSource:Bitmap?=null
    fun decodeByteArray(bytes:ByteArray,start:Int,size:Int,options:Options):Bitmap? {
        val match=Regex("^(\\d+)x(\\d+)").find(String(bytes)) ?: run { options.outWidth=-1; options.outHeight=-1; return null }
        val w=match.groupValues[1].toInt(); val h=match.groupValues[2].toInt()
        options.outWidth=w; options.outHeight=h
        if(options.inJustDecodeBounds) return null
        lastSample=options.inSampleSize
        return Bitmap(w/options.inSampleSize,h/options.inSampleSize).also { lastSource=it }
    }
}
class Canvas(val bitmap:Bitmap) {
    fun drawBitmap(source:Bitmap,src:Rect,dst:Rect,paint:Paint) { lastCrop=src; lastDestination=dst }
    companion object { var lastCrop:Rect?=null; var lastDestination:Rect?=null }
}
''',
"Context.kt": r'''package android.content
import android.content.res.AssetManager
open class Context(val assets:AssetManager=AssetManager()) {
    var packageName="com.tencent.mm"
    var module:Context?=null
    var requestedPackage:String?=null; var requestedFlags:Int?=null
    fun createPackageContext(name:String,flags:Int):Context {
        requestedPackage=name; requestedFlags=flags
        return module ?: error("Module package unavailable")
    }
    companion object { const val CONTEXT_IGNORE_SECURITY=2 }
}
''',
"Assets.kt": r'''package android.content.res
class AssetManager(val files:MutableMap<String,ByteArray> = mutableMapOf()) {
    val opened=mutableListOf<String>()
    val factories=mutableMapOf<String,()->java.io.InputStream>()
    fun open(path:String):java.io.InputStream { opened.add(path); return factories[path]?.invoke() ?: files[path]?.inputStream() ?: throw java.io.FileNotFoundException(path) }
}
''',
"Animator.kt": r'''package android.animation
class ValueAnimator {
    var duration=0L; var repeatCount=0; var animatedValue:Any=0f
    val listeners=mutableListOf<(ValueAnimator)->Unit>()
    var cancelled=false; var running=false
    fun addUpdateListener(block:(ValueAnimator)->Unit) { listeners.add(block) }
    fun start() { running=true; active.add(this) }
    fun cancel() { cancelled=true; running=false; active.remove(this) }
    fun removeAllUpdateListeners() { listeners.clear() }
    fun tick() { listeners.toList().forEach { it(this) } }
    companion object {
        const val INFINITE=-1; var enabled=true; val active=mutableSetOf<ValueAnimator>()
        fun ofFloat(vararg values:Float) = ValueAnimator()
        fun areAnimatorsEnabled() = enabled
    }
}
''',
"Clock.kt": '''package android.os\nobject SystemClock { fun uptimeMillis()=10L }\n''',
"Project.kt": '''package t.mma\nobject BuildConfig { const val APPLICATION_ID="t.mma" }\n''',
"Log.kt": '''package t.mma.utils\nobject HLog { val failures=mutableListOf<String>(); fun e(message:String,cause:Throwable) { failures.add(message) } }\n''',
# Deliberately only a decoding boundary. Tests register typed JSON documents, not a
# Python translation of validation logic; Android's real org.json is compiled by SDK.
"Json.kt": r'''package org.json
object Documents { val values=mutableMapOf<String,Map<String,Any?>>() }
class JSONObject(private val fields:Map<String,Any?>) {
    constructor(text:String):this(Documents.values[text] ?: error("JSON decoding boundary failure"))
    fun get(key:String):Any = fields[key] ?: error("Missing $key")
    fun getInt(key:String):Int = (get(key) as Number).toInt()
    fun getString(key:String):String = get(key).toString()
    fun getJSONArray(key:String):JSONArray = JSONArray(get(key) as List<Map<String,Any?>>)
}
class JSONArray(private val rows:List<Map<String,Any?>>) {
    fun length()=rows.size
    fun getJSONObject(index:Int)=JSONObject(rows[index])
}
''',
}

HARNESS = r'''
package t.mma.ui.miuix
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.AssetManager
import android.graphics.*
import android.view.*
import org.json.Documents
import t.mma.utils.HLog
import kotlinx.coroutines.*

private var assertions=0
private fun verify(value:Boolean,message:String="behavior assertion") { assertions++; check(value){message} }
private fun fails(block:()->Unit) { assertions++; check(runCatching(block).isFailure) }
private fun close(a:Float,b:Float) = kotlin.math.abs(a-b)<0.001f
private fun event(action:Int,x:Float=0f,y:Float=0f)=MotionEvent(action,x,y)
private fun catalog(rows:List<Map<String,Any?>>,schema:Any=1,images:Map<String,ByteArray> = emptyMap()):Context {
    Documents.values["catalog"] = mapOf("schemaVersion" to schema,"members" to rows)
    val assets=AssetManager(mutableMapOf("branch_authors/members.json" to "catalog".toByteArray()))
    images.forEach { (name,bytes)->assets.files["branch_authors/$name"]=bytes }
    return Context().also { it.module=Context(assets).apply { packageName="t.mma" } }
}
private fun row(id:String="member",nickname:String="浪浪",avatar:String="$id.webp") =
    mapOf<String,Any?>("id" to id,"nickname" to nickname,"avatar" to avatar)
fun main() {
    val selected=mutableListOf<String>()
    val wall=WallFixture(Context()) { selected.add(it.id) }
    val authors=listOf(BranchAuthor("a","甲","a.webp",null),BranchAuthor("b","乙","b.webp",null))
    wall.setMembers(authors); wall.onSizeChanged(420,800,0,0)
    val slots=wall.testSlots(); val stage=wall.testStage()
    val firstSlot=slots.minBy { it.x }
    verify(slots.map {it.memberIndex}.sorted()==listOf(0,1))
    verify(stage.left>=0 && stage.top>=0 && stage.right<=wall.width && stage.bottom<=wall.height)
    fun click(slot:BranchAuthorLayout.AvatarSlot) = event(MotionEvent.ACTION_UP,stage.left+slot.x,stage.top+slot.y)
    val tap=click(firstSlot)
    wall.onTouchEvent(event(MotionEvent.ACTION_DOWN,tap.x,tap.y)); wall.onTouchEvent(tap); wall.confirm(tap)
    verify(selected.single()==authors[firstSlot.memberIndex].id,"memberIndex identity mapping")
    verify(wall.clicks==1)
    selected.clear()
    for(action in listOf(MotionEvent.ACTION_POINTER_DOWN,MotionEvent.ACTION_CANCEL)) {
        wall.onTouchEvent(event(MotionEvent.ACTION_DOWN,tap.x,tap.y))
        wall.onTouchEvent(event(action,tap.x,tap.y)); wall.onTouchEvent(tap); wall.confirm(tap)
        verify(selected.isEmpty(),"multi/cancel must exclude selection")
    }
    wall.onTouchEvent(event(MotionEvent.ACTION_DOWN,tap.x,tap.y))
    wall.onTouchEvent(event(MotionEvent.ACTION_MOVE,tap.x+100f,tap.y)); wall.onTouchEvent(tap); wall.confirm(tap)
    verify(selected.isEmpty(),"drag must exclude selection")
    wall.onTouchEvent(event(MotionEvent.ACTION_DOWN,tap.x,tap.y)); wall.onTouchEvent(tap)
    wall.confirm(event(MotionEvent.ACTION_UP,stage.left-1,stage.top-1))
    verify(selected.isEmpty(),"out of stage")
    val corner=event(MotionEvent.ACTION_UP,stage.left+firstSlot.x+firstSlot.radius*0.9f,
        stage.top+firstSlot.y+firstSlot.radius*0.9f)
    wall.onTouchEvent(event(MotionEvent.ACTION_DOWN,corner.x,corner.y)); wall.onTouchEvent(corner); wall.confirm(corner)
    verify(selected.isEmpty(),"circular target rejects bounding-box corner")
    val v=wall.testViewport(); v.zoom(4f,firstSlot.x,firstSlot.y)
    val edge=stage.right-stage.left
    val desired=(1..19).flatMap { x -> (1..19).map { y -> Pair(edge*x/20f,edge*y/20f) } }.first { p ->
        p.first-firstSlot.x*v.scale in -edge*(v.scale-1)..0f &&
        p.second-firstSlot.y*v.scale in -edge*(v.scale-1)..0f &&
        slots.none { val dx=p.first-it.x; val dy=p.second-it.y; dx*dx+dy*dy<=it.radius*it.radius }
    }
    v.pan(desired.first-(firstSlot.x*v.scale+v.offsetX),desired.second-(firstSlot.y*v.scale+v.offsetY))
    val zoomed=event(MotionEvent.ACTION_UP,stage.left+firstSlot.x*v.scale+v.offsetX,
        stage.top+firstSlot.y*v.scale+v.offsetY)
    verify(stage.contains(zoomed.x,zoomed.y),"inverse hit fixture stays in stage")
    wall.onTouchEvent(event(MotionEvent.ACTION_DOWN,zoomed.x,zoomed.y)); wall.onTouchEvent(zoomed); wall.confirm(zoomed)
    verify(selected==listOf(authors[firstSlot.memberIndex].id),"actual listener inverse zoom hit")
    wall.doubleTap(tap); verify(v.scale==1f && v.offsetX==0f && v.offsetY==0f)
    wall.zoom(2f,stage.left+100f,stage.top+120f); verify(v.scale==2f)
    val oldOffset=v.offsetX; wall.scroll(tap,10f,10f,true); verify(v.offsetX==oldOffset,"scroll blocked while scaling")
    wall.scroll(tap,10f,10f,false); verify(close(v.offsetX,oldOffset-10f))
    verify(wall.testSlots()==slots,"gesture transform cannot reshuffle members")
    wall.onDetachedFromWindow()
    verify(wall.cancelledBoth(),"detach forwards cancel to both detectors")
    wall.clear(); selected.clear(); wall.confirm(tap); verify(selected.isEmpty(),"clear drops click references")

    val root=RootFixture(Context()); var exits=0; root.onExit={exits++}
    val actualEmpty=BranchAuthorCatalog.load(catalog(emptyList()))
    println("INFO actual Catalog empty list shares singleton="+(actualEmpty===emptyList<BranchAuthor>()))
    root.setMembers(actualEmpty); verify(root.status.text=="暂无分支作者","initial actual Catalog empty result exits loading state")
    val singletonRoot=RootFixture(Context()); singletonRoot.setMembers(emptyList())
    verify(singletonRoot.status.text=="暂无分支作者","public binding accepts singleton empty list")
    root.setMembers(authors); verify(root.authors===authors)
    val arranged=root.wall.arrangements; root.setMembers(authors); verify(root.wall.arrangements==arranged,"same-list no recompute")
    verify(!root.handleBack(),"wall Back falls through")
    val crown=CrownFixture(Context()); crown.onAttachedToWindow()
    verify(ValueAnimator.active.size==1)
    val oldTicker=ValueAnimator.active.single(); crown.testUpdate(); verify(ValueAnimator.active.size==1,"no duplicate animator")
    crown.onWindowFocusChanged(false)
    verify(ValueAnimator.active.isEmpty() && oldTicker.listeners.isEmpty() && oldTicker.cancelled,
        "focus loss stops animator and releases listeners")
    crown.onWindowFocusChanged(true); verify(ValueAnimator.active.size==1)
    crown.onWindowVisibilityChanged(4); verify(ValueAnimator.active.isEmpty())
    crown.onWindowVisibilityChanged(0); verify(ValueAnimator.active.size==1)
    crown.onVisibilityChanged(crown,4); verify(ValueAnimator.active.isEmpty())
    crown.onVisibilityChanged(crown,0); verify(ValueAnimator.active.size==1)
    ValueAnimator.enabled=false; crown.testUpdate(); verify(ValueAnimator.active.isEmpty())
    ValueAnimator.enabled=true; crown.testUpdate(); verify(ValueAnimator.active.size==1)
    root.crown=crown; root.onDetachedFromWindow()
    verify(ValueAnimator.active.isEmpty(),"root detach stops crown")
    crown.onAttachedToWindow(); verify(ValueAnimator.active.size==1)
    root.profile=View(); root.crown=crown
    dialogBack(root){exits++}; verify(root.profile==null && exits==0 && ValueAnimator.active.isEmpty(),"Back closes profile first")
    dialogBack(root){exits++}; verify(exits==1,"second Back closes wall")
    crown.onAttachedToWindow(); root.profile=View(); root.crown=crown
    root.release(); verify(root.profile==null && root.authors.isEmpty() && root.wall.empty() && ValueAnimator.active.isEmpty())
    root.onExit(); verify(exits==1,"release clears callback")
    root.release(); verify(ValueAnimator.active.isEmpty(),"release idempotence")
    var retries=0; root.onRetry={retries++}
    root.setMembers(authors); root.showError()
    verify(root.authors.isEmpty() && root.wall.empty() && !root.memberPicker.isEnabled,"failed load clears stale portraits")
    verify(root.status.text=="合影加载失败\n点击重试" && root.status.isClickable,"failure exposes retry action")
    root.status.click()
    verify(retries==1 && root.status.text=="正在加载合影…" && !root.status.isClickable,"retry enters loading once")
    root.status.click(); verify(retries==1,"loading excludes duplicate retry taps")
    root.setMembers(authors)
    verify(root.memberPicker.isEnabled && root.status.visibility==View.GONE && !root.status.isClickable,"successful retry restores portraits")
    root.showError(); root.release(); root.status.click(); root.onRetry()
    verify(retries==1 && !root.status.isClickable,"release drops retry callback")
    crown.onDetachedFromWindow(); verify(ValueAnimator.active.isEmpty())
    actualDispose({ root }, { authors })
    verify(root.authors.isEmpty() && root.wall.empty())

    val context=catalog(listOf(row()),images=mapOf("member.webp" to "1000x600".toByteArray()))
    val loaded=BranchAuthorCatalog.load(context)
    verify(context.requestedPackage=="t.mma" && context.requestedFlags==Context.CONTEXT_IGNORE_SECURITY,"module context, never host assets")
    verify(context.assets.opened.isEmpty())
    verify(context.module!!.assets.opened==listOf("branch_authors/members.json","branch_authors/member.webp"))
    verify(loaded.single().nickname=="浪浪" && loaded.single().bitmap!!.width==512)
    val crop=Canvas.lastCrop!!; verify(crop.left==200 && crop.top==0 && crop.right==800 && crop.bottom==600)
    verify(BitmapFactory.lastSource!!.isRecycled,"private decode temporary released")
    verify(!loaded.single().bitmap!!.isRecycled,"published portrait stays drawable")
    for(schema in listOf<Any>(true,1.0,"1",2)) fails { BranchAuthorCatalog.load(catalog(emptyList(),schema)) }
    for(key in listOf("id","nickname","avatar")) {
        fails { BranchAuthorCatalog.load(catalog(listOf(row().toMutableMap().apply { this[key]=123 }))) }
    }
    fails { BranchAuthorCatalog.load(catalog(listOf(row("../escape")))) }
    fails { BranchAuthorCatalog.load(catalog(listOf(row(avatar="../image.webp")))) }
    fails { BranchAuthorCatalog.load(catalog(listOf(row(nickname="x".repeat(81))))) }
    fails { BranchAuthorCatalog.load(catalog(listOf(row(nickname="x\ny")))) }
    fails { BranchAuthorCatalog.load(catalog(listOf(row(),row()))) }
    fails { BranchAuthorCatalog.load(catalog(List(500){row("a-$it")})) }
    val emoji="🌫".repeat(80)
    verify(BranchAuthorCatalog.load(catalog(listOf(row(nickname=emoji)))).single().nickname==emoji,"Unicode codepoint limit")
    val missing=BranchAuthorCatalog.load(catalog(listOf(row("missing"))))
    verify(missing.size==1 && missing.single().bitmap==null,"missing image preserves identity")
    for(bytes in listOf("bad".toByteArray(),"4097x2".toByteArray(),ByteArray(128*1024+1))) {
        verify(BranchAuthorCatalog.load(catalog(listOf(row()),images=mapOf("member.webp" to bytes))).single().bitmap==null)
    }
    val oversized=catalog(emptyList()); oversized.module!!.assets.files["branch_authors/members.json"]=ByteArray(2*1024*1024+1)
    fails { BranchAuthorCatalog.load(oversized) }
    var closed=false
    val brokenStream=catalog(emptyList())
    brokenStream.module!!.assets.factories["branch_authors/members.json"]={ object:java.io.InputStream() {
        override fun read():Int=throw java.io.IOException("injected stream failure")
        override fun close() { closed=true }
    } }
    fails { BranchAuthorCatalog.load(brokenStream) }; verify(closed,"manifest stream closes on failure")
    fails { BranchAuthorCatalog.load(Context()) }
    Thread.currentThread().interrupt()
    try { fails { BranchAuthorCatalog.load(catalog(listOf(row()))) } } finally { Thread.interrupted() }
    val crowd=List(499){row("a-$it")}
    val pictures=(0 until 499).associate { "a-$it.webp" to "512x512".toByteArray() }
    val many=BranchAuthorCatalog.load(catalog(crowd,images=pictures))
    verify(many.size==499 && many.all{it.bitmap!=null})
    verify(many.sumOf { it.bitmap!!.width.toLong()*it.bitmap.height*4 } <=16L*1024*1024,"bounded published portrait memory")
    verify(BitmapFactory.lastSample==4,"decode sampling for dense wall")
    verify(HLog.failures.isNotEmpty(),"image failures recorded")
    runBlocking {
        val successful=LoadFixture(catalog(listOf(row())))
        successful.load()
        verify(successful.members?.single()?.id=="member" && !successful.failed,"Dialog load publishes result")
        val failure=LoadFixture(Context()); failure.load()
        verify(failure.failed && failure.members==null,"Dialog load reports non-cancellation failure")
        val entered=java.util.concurrent.CountDownLatch(1)
        val release=java.util.concurrent.CountDownLatch(1)
        val finished=java.util.concurrent.CountDownLatch(1)
        val interrupted=java.util.concurrent.atomic.AtomicBoolean(false)
        val blocked=catalog(emptyList())
        blocked.module!!.assets.factories["branch_authors/members.json"]={ object:java.io.InputStream() {
            override fun read():Int {
                entered.countDown()
                try { release.await(5,java.util.concurrent.TimeUnit.SECONDS); return -1 }
                catch(cause:InterruptedException) { interrupted.set(true); throw cause }
            }
            override fun close() { finished.countDown() }
        } }
        val cancelled=LoadFixture(blocked)
        val logsBefore=HLog.failures.size
        val job=launch(Dispatchers.Default) { cancelled.load() }
        try {
            verify(entered.await(5,java.util.concurrent.TimeUnit.SECONDS),"Dialog load started IO stream")
            job.cancelAndJoin()
            verify(interrupted.get(),"runInterruptible cancels blocked Catalog stream")
            verify(finished.await(5,java.util.concurrent.TimeUnit.SECONDS),"cancelled stream closes")
            verify(cancelled.members==null && !cancelled.failed,"cancelled load suppresses stale state")
            verify(HLog.failures.size==logsBefore,"cancellation rethrows without error state")
        } finally { release.countDown(); job.cancelAndJoin() }
    }
    println("PASS unchanged UI method fixtures: $assertions assertions; actual listeners/touch/Back/"+
        "animator lifecycle/Catalog context, stream bounds, image fallback, crop, memory budget and real coroutine cancellation")
}
'''


def fixture_sources(evidence: list, overrides: dict[str, str] | None = None) -> dict[str, str]:
    overrides = overrides or {}
    view = overrides.get(PRODUCTION[0].name, PRODUCTION[0].read_text(encoding="utf-8"))
    root, wall, crown = (view.split("private class HeartWall", 1)[0],
                        view.split("private class HeartWall", 1)[1].split("private fun drawPortrait", 1)[0],
                        view.split("private class CrownPortrait", 1)[1])
    root_methods = [extract(root, marker, evidence, PRODUCTION[0].name, complete=view) for marker in (
        "fun setMembers(", "fun showLoading(", "fun showError(", "fun handleBack(", "fun release(", "override fun onDetachedFromWindow(")]
    wall_methods = [extract(wall, marker, evidence, PRODUCTION[0].name, complete=view) for marker in (
        "fun setMembers(", "fun clear(", "fun reset(", "private fun arrange(",
        "override fun onSizeChanged(", "override fun onTouchEvent(",
        "override fun performClick(", "override fun onDetachedFromWindow(")]
    listeners = [extract(wall, marker, evidence, PRODUCTION[0].name, ")", complete=view) for marker in (
        "private val scale =", "private val taps =")]
    crown_methods = [extract(crown, marker, evidence, PRODUCTION[0].name, complete=view) for marker in (
        "private fun updateAnimation(", "fun stop(", "override fun onAttachedToWindow(",
        "override fun onWindowVisibilityChanged(", "override fun onWindowFocusChanged(",
        "override fun onVisibilityChanged(", "override fun onDetachedFromWindow(")]
    dialog = overrides.get(PRODUCTION[1].name, PRODUCTION[1].read_text(encoding="utf-8"))
    back = extract(dialog, "val dismissLayerOrDialog =", evidence, PRODUCTION[1].name, complete=dialog)
    dispose = extract(dialog, "onDispose { surface?.release()", evidence, PRODUCTION[1].name, complete=dialog)
    load = extract(dialog, "LaunchedEffect(application, loadAttempt)", evidence, PRODUCTION[1].name, complete=dialog)
    bound = re.search(r"^    private var membersLoaded = false$", root, re.MULTILINE)
    if bound is None:
        raise ValueError("Review actual root initial-binding state before fixture update")
    loaded_field = bound.group(0)
    back_body = back[back.index("{"):]
    dispose_body = dispose[dispose.index("{"):]
    load_body = load[load.index("{"):]
    generated = '''package t.mma.ui.miuix
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.view.*
import kotlin.math.*
import kotlinx.coroutines.*
import t.mma.utils.HLog
internal class Label {
    var visibility=0; var text=""; var contentDescription=""; var isClickable=false;var isEnabled=true
    private var listener:((Label)->Unit)?=null
    fun setOnClickListener(value:((Label)->Unit)?) {listener=value;isClickable=value!=null}
    fun click() {if(isClickable) listener?.invoke(this)}
}
internal class RootFixture(context:Context):View(context) {
    var authors=emptyList<BranchAuthor>(); var profile:View?=null; var crown:CrownFixture?=null
    var onExit:()->Unit={}; var onRetry:()->Unit={}; private var loading=true
    val wall=WallFixture(context) {}; val status=Label(); val memberPicker=Label()
''' + loaded_field + "\n" + "\n".join(root_methods) + '''
}
internal class WallFixture(context:Context,private val selected:(BranchAuthor)->Unit):View(context) {
    private val density=1f; private val heart=Path(); private val stage=RectF(); private val frame=RectF()
    private val viewport=BranchAuthorViewport(); private val seed=17L
    private var members=emptyList<BranchAuthor>(); private var slots=emptyList<BranchAuthorLayout.AvatarSlot>()
    private var moved=false; private var multiple=false; private var downX=0f; private var downY=0f
    private val slop=8
    val arrangements get()=invalidations
''' + "\n".join(listeners + wall_methods) + '''
    fun testSlots()=slots
    fun testStage()=stage
    fun testViewport()=viewport
    fun empty()=members.isEmpty()&&slots.isEmpty()
    fun confirm(event:MotionEvent)=taps.listener.onSingleTapConfirmed(event)
    fun doubleTap(event:MotionEvent)=taps.listener.onDoubleTap(event)
    fun zoom(factor:Float,x:Float,y:Float) { scale.scaleFactor=factor; scale.focusX=x; scale.focusY=y; scale.listener.onScale(scale) }
    fun scroll(event:MotionEvent,x:Float,y:Float,scaling:Boolean) {scale.isInProgress=scaling; taps.listener.onScroll(null,event,x,y)}
    fun cancelledBoth()=taps.events.last()==MotionEvent.ACTION_CANCEL && scale.events.last()==MotionEvent.ACTION_CANCEL
}
internal class CrownFixture(context:Context):View(context) {
    private var phase=0f; private var ticker:ValueAnimator?=null
''' + "\n".join(crown_methods) + '''
    fun testUpdate()=updateAnimation()
}
internal fun dialogBack(surface:RootFixture?,onDismiss:()->Unit) ''' + back_body + '''
internal class LoadFixture(val application:Context) {
    var members:List<BranchAuthor>?=null
    var failed=false
    suspend fun load() = coroutineScope ''' + load_body + '''
}
internal fun actualDispose(surfaceProvider:()->RootFixture?,membersProvider:()->List<BranchAuthor>?) {
    var surface=surfaceProvider(); var members=membersProvider()
    val dispose:()->Unit = ''' + dispose_body + '''
    dispose()
    check(surface==null && members==null)
}
'''
    return {**BOUNDARIES, "ActualUiMethods.kt": generated, "UiMethodsHarness.kt": HARNESS}


def execute_fixture(run: Path, java: Path, jars: list[Path], classpath: str,
                    overrides: dict[str, str] | None = None) -> dict:
    """Compile each actual-method variant independently; failures need a runtime assertion."""
    run.mkdir(parents=True, exist_ok=True)
    evidence: list = []
    files = fixture_sources(evidence, overrides)
    inputs, copied = [], {}
    for name, content in files.items():
        target = run / name
        target.write_text(content, encoding="utf-8")
        inputs.append(target)
    for source in PRODUCTION[2:]:
        target = run / source.name
        target.write_bytes(source.read_bytes())
        inputs.append(target)
        copied[source.name] = sdk.digest(target)
    for item in evidence:
        item["source_origin"] = "temporary-negative-control" if overrides else "production"
    (run / "extraction.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2), encoding="utf-8")
    output = run / "classes"
    output.mkdir()
    options = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn", "-classpath", classpath,
               "-d", str(output), *map(str, inputs)]
    argfile = run / "compiler.args"
    argfile.write_text("\n".join(sdk.arg_quote(value) for value in options), encoding="utf-8")
    command = [str(java), "-Xmx384m", "-cp", os.pathsep.join(map(str, jars)),
               "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)]
    compiled = tools.run_logged(command, run / "compiler.log", 90)
    run_command = [str(java), "-Xmx384m", "-cp", os.pathsep.join((str(output), classpath)),
                   "t.mma.ui.miuix.UiMethodsHarnessKt"]
    executed = tools.run_logged(run_command, run / "runtime.log", 90) if compiled == 0 else None
    runtime_log = run / "runtime.log"
    runtime_text = runtime_log.read_text(encoding="utf-8", errors="replace") if runtime_log.is_file() else ""
    count = re.search(r"PASS unchanged UI method fixtures: (\d+) assertions", runtime_text)
    return {"compile_exit_code": compiled, "runtime_exit_code": executed, "run_dir": str(run),
            "passed_assertions": int(count[1]) if count else None,
            "copied_full_source_sha256": copied, "extracted_methods": len(evidence),
            "extraction_report": str(run / "extraction.json"),
            "compile_command": command, "run_command": run_command}


def negative_control_specs() -> list[dict[str, str]]:
    hit = "viewport.hit(it, event.x - stage.left, event.y - stage.top)"
    return [
        {"name": "remove-multi-cancel-rejection",
         "old": "if (moved || multiple || !stage.contains(event.x, event.y)) return true",
         "new": "if (!stage.contains(event.x, event.y)) return true",
         "expected_assertion": "multi/cancel must exclude selection"},
        {"name": "remove-inverse-hit-transform", "old": hit,
         "new": "run { val x = event.x - stage.left - it.x; val y = event.y - stage.top - it.y; x*x + y*y <= it.radius*it.radius }",
         "expected_assertion": "actual listener inverse zoom hit"},
        {"name": "replace-circle-with-bounding-box", "old": hit,
         "new": "abs(viewport.contentX(event.x-stage.left)-it.x) <= it.radius && abs(viewport.contentY(event.y-stage.top)-it.y) <= it.radius",
         "expected_assertion": "circular target rejects bounding-box corner"},
        {"name": "remove-animator-stop",
         "old": "fun stop() { ticker?.cancel(); ticker?.removeAllUpdateListeners(); ticker = null }",
         "new": "fun stop() { }",
         "expected_assertion": "focus loss stops animator and releases listeners"},
    ]


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--toolchain", type=Path)
    parser.add_argument("--report-dir", type=Path, default=ROOT.parent / "branch-authors-ui")
    args = parser.parse_args()
    report = args.report_dir.resolve()
    if report == ROOT or ROOT in report.parents:
        parser.error("--report-dir must stay outside repository")
    report.mkdir(parents=True, exist_ok=True)
    before = {p.name: sdk.digest(p) for p in PRODUCTION}
    toolchains = tools.existing_toolchains(args.toolchain)
    java, _ = tools.discover_jdk(toolchains)
    jars, _, version, stdlib, annotations = tools.discover_compiler(toolchains)
    # Prefer the same latest cached module policy as check_branch_authors_sdk.py,
    # rather than silently treating the Kotlin compiler's private runtime as the app's.
    module_jars = [p for tc in toolchains for p in sdk.latest_artifacts(
        tc / "gradle-home/caches/modules-2/files-2.1", ".jar")]
    coroutines = next((p for p in [*module_jars, *jars]
                       if re.fullmatch(r"kotlinx-coroutines-core-jvm-[\d.]+\.jar", p.name)), None)
    if coroutines is None:
        raise FileNotFoundError("Cached real kotlinx-coroutines-core-jvm required; no downloads performed")
    classpath = os.pathsep.join(map(str, (stdlib, annotations, coroutines)))
    run = Path(tempfile.mkdtemp(prefix="run-", dir=report))
    baseline = execute_fixture(run / "baseline", java, jars, classpath)
    code = baseline["compile_exit_code"] or baseline["runtime_exit_code"] or 0
    controls = []
    original = PRODUCTION[0].read_text(encoding="utf-8")
    if code == 0:
        for specification in negative_control_specs():
            name, old, new = (specification[key] for key in ("name", "old", "new"))
            if original.count(old) != 1:
                raise ValueError(f"Negative-control boundary changed: {name}")
            mutated = original.replace(old, new, 1)
            control_dir = run / "negative-controls" / name
            result = execute_fixture(control_dir, java, jars, classpath, {PRODUCTION[0].name: mutated})
            variant = control_dir / "MutatedBranchAuthorsView.kt.txt"
            variant.write_text(mutated, encoding="utf-8")
            log = control_dir / "runtime.log"
            rejected = (result["compile_exit_code"] == 0 and result["runtime_exit_code"] not in (None, 0)
                        and specification["expected_assertion"] in log.read_text(encoding="utf-8", errors="replace"))
            result.update({**specification, "expected_assertion_failed": rejected,
                           "temporary_variant": str(variant), "temporary_variant_sha256": sdk.digest(variant)})
            controls.append(result)
            print(f"Negative control {name}: {'PASS (expected assertion failed)' if rejected else 'FAIL'}", flush=True)
        if not all(item["expected_assertion_failed"] for item in controls):
            code = 1
    after = {p.name: sdk.digest(p) for p in PRODUCTION}
    copied_sets = [baseline["copied_full_source_sha256"], *(item["copied_full_source_sha256"] for item in controls)]
    unchanged = before == after and all(before[name] == value for copied in copied_sets for name, value in copied.items())
    if not unchanged:
        code = 2
    summary = {"exit_code": code, "status": "passed" if code == 0 else "failed", "run_dir": str(run),
               "kotlin_version": version, "source_sha256_before": before, "source_sha256_after": after,
               "production_unchanged": unchanged, "baseline": baseline, "negative_controls": controls,
               "unchanged_extracted_methods": baseline["extracted_methods"],
               "real_coroutine_runtime": str(coroutines), "real_coroutine_runtime_sha256": sdk.digest(coroutines),
               "boundary_fixtures": list(BOUNDARIES), "real_android_dispatch": False,
               "real_org_json_runtime": False, "canvas_render_tested": False, "device_tested": False,
               "compose_runtime_scheduling_tested": False, "gradle_invoked": False, "network_downloads": False}
    (report / "result.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"Evidence: {report / 'result.json'}", flush=True)
    return code


if __name__ == "__main__":
    raise SystemExit(main())
