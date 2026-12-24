"""Compile and execute encrypted-badge runtime and protocol regressions without Gradle.

The only substitutes are Android drawing/window scheduling, Xposed/DexKit entry
points and account-aware host APIs. Java reflection, the renderer's actual bounded
worker, MediaSource file reads, and ZdyMessageProtocol all run unchanged.
Uses existing JAVA/JAVA_HOME, KOTLIN_LIB_DIR or an ancestor .toolchain; no downloads.
Usage: python scripts/test_encrypted_badge_runtime.py [--case SUBSTRING] [--verbose]
"""
from __future__ import annotations
import argparse
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/t/mma/hooks/items/encryptedbadge"
FIXTURE = ROOT / "scripts/tests/encrypted_badge_runtime"

STUBS = {
"Content.kt": r'''package android.content
import android.content.res.Resources
import android.net.Uri
import java.io.InputStream
open class Context { open val resources=Resources();open val contentResolver=ContentResolver() }
open class ContentResolver { open fun openInputStream(uri:Uri):InputStream?=null }
interface SharedPreferences {
 fun getBoolean(key:String,default:Boolean):Boolean
 fun getString(key:String,default:String?):String?
 fun registerOnSharedPreferenceChangeListener(listener:OnSharedPreferenceChangeListener)
 fun unregisterOnSharedPreferenceChangeListener(listener:OnSharedPreferenceChangeListener)
 fun interface OnSharedPreferenceChangeListener { fun onSharedPreferenceChanged(p:SharedPreferences,key:String?) }
}
''',
"Resources.kt": r'''package android.content.res
class DisplayMetrics { var density=1f }
class Resources {
 val displayMetrics=DisplayMetrics()
 fun getIdentifier(name:String,kind:String,owner:String)=listOf("bkg","bkl","brp","brl","bro","bs0","bs2").indexOf(name).let { if(it<0) 0 else 101+it }
}
''',
"Uri.kt": r'''package android.net
class Uri private constructor(val value:String) { companion object { @JvmStatic fun parse(s:String)=Uri(s) } }
''',
"Graphics.kt": r'''package android.graphics
class Rect(var left:Int=0,var top:Int=0,var right:Int=0,var bottom:Int=0) {
 fun width()=right-left;fun height()=bottom-top;val isEmpty get()=width()<=0||height()<=0
 fun exactCenterX()=(left+right)/2f;fun exactCenterY()=(top+bottom)/2f
 override fun toString()="[$left,$top,$right,$bottom]"
}
class RectF(val left:Float,val top:Float,val right:Float,val bottom:Float)
class ColorFilter
object Color {
 const val WHITE=-1
 fun parseColor(s:String?):Int { require(s!=null&&s.startsWith("#"));val n=s.substring(1).toLong(16);return (if(s.length==7)n or 0xff000000L else n).toInt() }
}
object PixelFormat { const val TRANSLUCENT=-3 }
class Paint(flags:Int) {
 enum class Style { FILL,STROKE };var style=Style.FILL;var color=0;var strokeWidth=0f;var alpha=255;var colorFilter:ColorFilter?=null
 companion object { const val ANTI_ALIAS_FLAG=1 }
}
class Canvas {
 var operations=0
 fun drawCircle(x:Float,y:Float,r:Float,p:Paint){operations++}
 fun drawArc(r:RectF,s:Float,w:Float,c:Boolean,p:Paint){operations++}
 fun drawRoundRect(r:RectF,x:Float,y:Float,p:Paint){operations++}
}
''',
"Drawable.kt": r'''package android.graphics.drawable
import android.graphics.*
abstract class Drawable {
 val bounds=Rect();var invalidations=0
 fun setBounds(l:Int,t:Int,r:Int,b:Int){bounds.left=l;bounds.top=t;bounds.right=r;bounds.bottom=b;invalidateSelf()}
 fun invalidateSelf(){invalidations++}
 abstract fun draw(c:Canvas);abstract fun setAlpha(a:Int);abstract fun setColorFilter(f:ColorFilter?);abstract fun getOpacity():Int
}
''',
"Time.kt": r'''package android.os
object SystemClock { @Volatile var now=10_000L;@JvmStatic fun uptimeMillis()=now }
class Looper private constructor(val thread:Thread) {
 companion object { private val main=Looper(Thread.currentThread());@JvmStatic fun getMainLooper()=main;@JvmStatic fun myLooper():Looper?=if(Thread.currentThread()===main.thread)main else null }
}
class Handler(val looper:Looper) {
 data class Posted(val runnable:Runnable,val at:Long)
 private val queue=mutableListOf<Posted>()
 fun post(r:Runnable):Boolean=synchronized(queue){queue.add(Posted(r,SystemClock.now));true}
 fun postDelayed(r:Runnable,delay:Long):Boolean=synchronized(queue){queue.add(Posted(r,SystemClock.now+delay));true}
 fun removeCallbacks(r:Runnable){synchronized(queue){queue.removeAll{it.runnable===r}}}
 fun removeCallbacksAndMessages(token:Any?){synchronized(queue){queue.clear()}}
 fun takeDue():List<Runnable> = synchronized(queue){val due=queue.filter{it.at<=SystemClock.now};queue.removeAll(due.toSet());due.map{it.runnable}}
 fun dispatch():Int { check(Looper.myLooper()===Looper.getMainLooper());val due=takeDue();due.forEach{it.run()};return due.size }
 fun count()=synchronized(queue){queue.size}
}
''',
"View.kt": r'''package android.view
import android.content.Context
import android.graphics.drawable.Drawable
open class View(val context:Context=Context()) {
 val resources get()=context.resources
 var parent:View?=null;var id=0;var width=320;var height=160;var x=0;var y=0
 var tag:Any?=null;var contentDescription:CharSequence?=null;var background:Drawable?=null
 var visibility=VISIBLE;var isAttachedToWindow=true
 val isShown:Boolean get()=visibility==VISIBLE&&(parent?.isShown?:true)
 var viewTreeObserver=ViewTreeObserver();val overlay=Overlay();var invalidations=0
 private val tags=mutableMapOf<Int,Any?>();val attaches=linkedSetOf<OnAttachStateChangeListener>()
 interface OnAttachStateChangeListener { fun onViewAttachedToWindow(v:View);fun onViewDetachedFromWindow(v:View) }
 fun addOnAttachStateChangeListener(l:OnAttachStateChangeListener){attaches.add(l)}
 fun removeOnAttachStateChangeListener(l:OnAttachStateChangeListener){attaches.remove(l)}
 fun getTag(id:Int)=tags[id];fun setTag(id:Int,value:Any?){tags[id]=value}
 open fun <T:View> findViewById(id:Int):T? { @Suppress("UNCHECKED_CAST") return if(this.id==id)this as T else null }
 fun getLocationOnScreen(out:IntArray){out[0]=x;out[1]=y;var p=parent;while(p!=null){out[0]+=p.x;out[1]+=p.y;p=p.parent}}
 fun invalidate(){invalidations++}
 fun detach(){isAttachedToWindow=false;attaches.toList().forEach{it.onViewDetachedFromWindow(this)}}
 fun attach(){isAttachedToWindow=true;attaches.toList().forEach{it.onViewAttachedToWindow(this)}}
 companion object { const val VISIBLE=0;const val INVISIBLE=4;const val GONE=8 }
}
open class ViewGroup(context:Context=Context()):View(context) {
 private val children=mutableListOf<View>();val childCount get()=children.size
 fun getChildAt(i:Int)=children[i]
 fun addView(v:View){v.parent=this;children.add(v)}
 fun removeView(v:View){children.remove(v);v.parent=null}
 override fun <T:View> findViewById(id:Int):T?=super.findViewById<T>(id)?:children.firstNotNullOfOrNull{it.findViewById<T>(id)}
}
class Overlay {
 val drawables=linkedSetOf<Drawable>();var adds=0;var removes=0
 fun add(d:Drawable){check(drawables.add(d)){"duplicate overlay"};adds++}
 fun remove(d:Drawable){if(drawables.remove(d))removes++}
}
class ViewTreeObserver {
 var isAlive=true;val listeners=linkedSetOf<OnPreDrawListener>()
 fun interface OnPreDrawListener { fun onPreDraw():Boolean }
 fun addOnPreDrawListener(l:OnPreDrawListener){check(isAlive);listeners.add(l)}
 fun removeOnPreDrawListener(l:OnPreDrawListener){check(isAlive);listeners.remove(l)}
 fun dispatch(){listeners.toList().forEach{check(it.onPreDraw())}}
 fun mergeInto(next:ViewTreeObserver){next.listeners.addAll(listeners);listeners.clear();isAlive=false}
}
''',
"TextView.kt": r'''package android.widget
import android.content.Context
import android.view.View
class TextView(context:Context=Context()):View(context) { var text:CharSequence="" }
''',
"Xposed.kt": r'''package de.robv.android.xposed
open class XC_MethodHook {
 class MethodHookParam(var args:Array<Any?>?=null,var error:Throwable?=null) { fun hasThrowable()=error!=null }
 class Unhook(val callback:XC_MethodHook)
 open fun beforeHookedMethod(p:MethodHookParam){}
 open fun afterHookedMethod(p:MethodHookParam){}
}
''',
"DexKit.kt": r'''package org.luckypray.dexkit.query
import org.luckypray.dexkit.query.matchers.MethodMatcher
class FindMethod { fun matcher(m:MethodMatcher)=this }
''',
"Matcher.kt": r'''package org.luckypray.dexkit.query.matchers
class MethodMatcher { fun usingStrings(s:List<String>)=this }
''',
"Host.kt": r'''package t.mma.hooks.core
import android.content.Context
import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Method
import org.luckypray.dexkit.query.FindMethod
class FeatureContext(private val context:Context=Context()) {
 fun hostContext()=context;fun hostClassLoader()=javaClass.classLoader;fun dexKitManager()=Manager()
}
class Descriptor { fun getMethodInstance(loader:ClassLoader):Method=TestBinder.method() }
class Bridge { fun findMethod(query:FindMethod)=listOf(Descriptor()) }
class Manager { fun <T> withCurrentBridge(block:(Bridge)->T):T?=block(Bridge()) }
class HookRegistry private constructor() {
 var callback:XC_MethodHook?=null;var hooks=0;var unhooks=0
 fun hook(m:Method,h:XC_MethodHook):XC_MethodHook.Unhook { callback=h;hooks++;return XC_MethodHook.Unhook(h) }
 fun unhook(u:XC_MethodHook.Unhook){if(callback===u.callback)callback=null;unhooks++}
 companion object { private val registry=HookRegistry();@JvmStatic fun get()=registry }
}
object TestBinder {
 @JvmStatic fun bind(holder:com.tencent.mm.ui.chatting.viewitems.TestHolder,position:Int,message:t.mma.hooks.api.core.NativeRecord){}
 fun method()=javaClass.getDeclaredMethod("bind",com.tencent.mm.ui.chatting.viewitems.TestHolder::class.java,Integer.TYPE,t.mma.hooks.api.core.NativeRecord::class.java)
}
''',
"Cache.kt": r'''package t.mma.dexkit
import android.content.Context
object DexMethodCache {
 fun prefs(c:Context,n:String)=Any();fun runtimeKey(c:Context,l:ClassLoader)="test"
 fun load(p:Any,r:String,l:ClassLoader,k:String)=t.mma.hooks.core.TestBinder.method()
 fun save(p:Any,r:String,k:String,m:java.lang.reflect.Method){}
}
''',
"Storage.kt": r'''package t.mma.preferences
import android.content.Context
import android.content.SharedPreferences
object HchatStorage {
 val preferences=Preferences()
 fun preferences(c:Context,n:String)=preferences
 fun reset(){preferences.values.clear();preferences.listeners.clear()}
}
class Preferences:SharedPreferences {
 val values=mutableMapOf<String,Any>();val listeners=linkedSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()
 override fun getBoolean(key:String,default:Boolean)=values[key] as? Boolean?:default
 override fun getString(key:String,default:String?)=values[key] as? String?:default
 override fun registerOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener){listeners.add(l)}
 override fun unregisterOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener){listeners.remove(l)}
 fun set(key:String,value:Any){values[key]=value;listeners.toList().forEach{it.onSharedPreferenceChanged(this,key)}}
}
''',
"R.kt": r'''package t.mma
object R { object id { const val hchat_encrypted_badge_message_id=201;const val hchat_encrypted_badge_state=202 } }
''',
"Reflection.kt": r'''package t.mma.utils
import java.lang.reflect.*
object HLog { val errors=mutableListOf<Throwable>();fun e(message:String,error:Throwable){errors.add(error)} }
object KavaReflector {
 fun declaredFields(type:Class<*>)=type.declaredFields
 fun declaredMethods(type:Class<*>)=type.declaredMethods
 fun isStatic(field:Field)=Modifier.isStatic(field.modifiers)
 fun findMethodRecursive(type:Class<*>,name:String,vararg parameters:Class<*>):Method? { var t:Class<*>?=type;while(t!=null){t.declaredMethods.firstOrNull{it.name==name&&it.parameterTypes.contentEquals(parameters)}?.let{return it};t=t.superclass};return null }
 fun findFieldRecursive(type:Class<*>,name:String):Field? { var t:Class<*>?=type;while(t!=null){t.declaredFields.firstOrNull{it.name==name}?.let{return it};t=t.superclass};return null }
 fun readField(source:Any?,name:String):Any?=source?.let{readField(findFieldRecursive(it.javaClass,name),it)}
 fun readField(field:Field?,source:Any?):Any?=try{field?.apply{isAccessible=true}?.get(source)}catch(_:Exception){null}
 fun loadClass(name:String,loader:ClassLoader):Class<*>?=try{Class.forName(name,false,loader)}catch(_:ClassNotFoundException){null}
 fun invoke(method:Method?,source:Any?,vararg args:Any?):Any?=try{method?.apply{isAccessible=true}?.invoke(source,*args)}catch(_:Exception){null}
 private fun method(type:Class<*>,name:String,args:Array<out Any?>):Method? {
  var t:Class<*>?=type
  while(t!=null){t.declaredMethods.firstOrNull{it.name==name&&it.parameterCount==args.size}?.let{return it};t=t.superclass};return null
 }
 fun invokeMethod(source:Any?,name:String,vararg args:Any?):Any?=source?.let{invoke(method(it.javaClass,name,args),it,*args)}
 fun invokeStaticMethod(type:Class<*>?,name:String,vararg args:Any?):Any?=type?.let{invoke(method(it,name,args),null,*args)}
}
''',
"Holder.kt": r'''package com.tencent.mm.ui.chatting.viewitems
import android.view.View
class TestHolder(@JvmField val itemView:View,@JvmField var clickArea:View?) {
 @JvmField var message:Any?=null
 var mainContainer:View?=null
 fun getMainContainerView()=mainContainer
}
''',
"Apis.kt": r'''package t.mma.hooks.api.core
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
class NativeRecord(
 @JvmField var field_msgId:Long,@JvmField var field_talker:String,@JvmField var field_type:Int,
 @JvmField var field_content:String,@JvmField var field_imgPath:String="",@JvmField var field_isSend:Int=0,
 @JvmField var field_msgSvrId:Long=field_msgId*10
)
class StoredMessage(val msgId:Long,val msgSvrId:Long,val talker:String,val type:Int,val content:String,val imagePath:String,val outgoing:Boolean=false) {
 fun isOutgoing()=outgoing
}
object IoGuard {
 val calls=AtomicInteger();val violations=AtomicInteger()
 fun touch(){calls.incrementAndGet();if(Looper.myLooper()===Looper.getMainLooper()){violations.incrementAndGet();error("host I/O on main thread")}}
 fun reset(){calls.set(0);violations.set(0)}
}
class Store {
 val byId=ConcurrentHashMap<Long,StoredMessage>();val byServer=ConcurrentHashMap<Long,StoredMessage>()
 @Volatile var fail=false
 fun getMessageById(id:Long):StoredMessage? { IoGuard.touch();if(fail)throw java.io.IOException("store unavailable");return byId[id] }
 fun getMessageBySvrId(talker:String,id:Long):StoredMessage? { IoGuard.touch();if(fail)throw java.io.IOException("store unavailable");return byServer[id] }
}
class Database {
 val natives=ConcurrentHashMap<Long,NativeRecord>()
 fun nativeMessageById(id:Long):Any?{IoGuard.touch();return natives[id]}
}
class Account { @Volatile var id="account-A";fun selfWxId()=id }
class Version { var name="8.0.78";var code=3180L;fun versionName()=name;fun versionCode()=code }
class Messages { val source=Store();fun store()=source }
class Images {
 val paths=ConcurrentHashMap<Long,String>()
 @Volatile var beforeResolve:((Any)->Unit)?=null
 fun resolveBestAvailablePath(native:Any):String?{IoGuard.touch();beforeResolve?.invoke(native);return paths[(native as NativeRecord).field_msgId]}
}
class Voices {
 val paths=ConcurrentHashMap<String,String>()
 fun resolvePath(native:Any,name:String):String?{IoGuard.touch();return paths[name]}
 fun resolvePath(name:String):String?{IoGuard.touch();return paths[name]}
}
class Videos { val paths=ConcurrentHashMap<String,String>();fun resolvePathToken(name:String):String?{IoGuard.touch();return paths[name]} }
class Media { val image=Images();val voice=Voices();val video=Videos();fun images()=image;fun voices()=voice;fun videos()=video }
object WeChatApis {
 val current=Account();val messages=Messages();val database=Database();val media=Media()
 val hostVersion=Version();@JvmStatic fun version()=hostVersion
 @JvmStatic fun account()=current;@JvmStatic fun message()=messages;@JvmStatic fun database()=database;@JvmStatic fun media()=media
 fun reset(){current.id="account-A";messages.source.byId.clear();messages.source.byServer.clear();messages.source.fail=false;database.natives.clear();media.image.paths.clear();media.image.beforeResolve=null;media.voice.paths.clear();media.video.paths.clear();IoGuard.reset()}
}
''',
"AttachmentType.kt": r'''package xt
interface q0
''',
"Attachments.kt": r'''package ph5
import t.mma.hooks.api.core.IoGuard
class AttachmentRow(@JvmField val field_msgInfoId:Long,@JvmField val field_msgInfoTalker:String,@JvmField val field_fileFullPath:String)
class AttachmentStorage {
  val rows=java.util.concurrent.ConcurrentHashMap<Long,AttachmentRow>()
  val mediaIds=java.util.concurrent.ConcurrentHashMap<String,AttachmentRow>()
  var localReads=0;var mediaReads=0
  fun reset(){rows.clear();mediaIds.clear();localReads=0;mediaReads=0}
  fun x1(id:Long,talker:String):Any?{IoGuard.touch();localReads++;return rows[id]}
  fun u1(id:String):Any?{IoGuard.touch();mediaReads++;return mediaIds[id]}
}
class AttachmentService { val storage=AttachmentStorage();fun bj()=storage }
class n0 { companion object { val service=AttachmentService();@JvmStatic fun c(type:Class<*>)=service } }
''',
"AttachmentType80.kt": r'''package cu
interface q0
''',
"Attachments80.kt": r'''package fi5
import t.mma.hooks.api.core.IoGuard
import ph5.AttachmentRow
class AttachmentStorage {
 val rows=java.util.concurrent.ConcurrentHashMap<Long,AttachmentRow>()
 val mediaIds=java.util.concurrent.ConcurrentHashMap<String,AttachmentRow>()
 var localReads=0;var mediaReads=0;var wrongOverloads=0
 fun reset(){rows.clear();mediaIds.clear();localReads=0;mediaReads=0;wrongOverloads=0}
 fun M1(id:Long,talker:String):Any?{IoGuard.touch();localReads++;return rows[id]}
 fun M1(id:String,talker:String):Any?{wrongOverloads++;error("unrelated M1 overload")}
 fun K1(id:String):Any?{IoGuard.touch();mediaReads++;return mediaIds[id]}
 fun K1(id:Long):Any?{wrongOverloads++;error("unrelated K1 overload")}
}
class AttachmentService { val storage=AttachmentStorage();fun Ej()=storage }
class n0 { companion object {
 val service=AttachmentService()
 @JvmStatic fun c(type:Class<*>):AttachmentService? { IoGuard.touch();check(type==cu.q0::class.java);return service }
 @JvmStatic fun c(type:String):AttachmentService? { error("unrelated service overload") }
} }
''',
}


def toolchain() -> tuple[str, str, Path, list[Path]]:
    bases = [p / ".toolchain" for p in [ROOT, *ROOT.parents] if (p / ".toolchain").is_dir()]
    java = os.environ.get("JAVA")
    if not java and os.environ.get("JAVA_HOME"):
        java = str(Path(os.environ["JAVA_HOME"]) / "bin" / ("java.exe" if os.name == "nt" else "java"))
    java = java or next((str(p) for b in bases for p in b.glob("jdk*/bin/java.exe")), None) or shutil.which("java")
    candidates = [Path(os.environ["KOTLIN_LIB_DIR"])] if os.environ.get("KOTLIN_LIB_DIR") else []
    candidates += [p.parent for b in bases for p in b.glob("gradle-home/wrapper/dists/*/*/gradle-*/lib/kotlin-compiler-embeddable-*.jar")]
    candidates += [Path("/tmp/pl-kotlin-libs")]
    libraries = next((p for p in candidates if list(p.glob("kotlin-stdlib-[0-9]*.jar"))), None)
    if not java or not libraries:
        raise RuntimeError("Set JAVA/JAVA_HOME and KOTLIN_LIB_DIR to an existing JDK/Kotlin compiler; no download is performed")
    java_path = Path(shutil.which(java) or java)
    javac = str(java_path.with_name("javac.exe" if os.name == "nt" else "javac"))
    if not Path(javac).is_file():
        javac = shutil.which("javac") or javac
    dependencies = [next(libraries.glob("kotlin-stdlib-[0-9]*.jar"))]
    dependencies += list(libraries.glob("annotations-[0-9]*.jar"))
    return str(java_path), javac, libraries, dependencies


def response_file(path: Path, arguments: list[str]) -> None:
    path.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"' for arg in arguments), encoding="utf-8")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--case", default="")
    parser.add_argument("--verbose", action="store_true")
    args = parser.parse_args()
    java, javac, libraries, dependencies = toolchain()
    production = [SOURCE / name for name in ["EncryptedMessageBadgeRenderer.kt", "ZdyMediaSource.kt", "ZdyMessageProtocol.java", "EncryptedMessageBadgeSettings.kt"]]
    before = {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in production}
    # Temporary compiler output is confined to this task's assigned fixture scope.
    with tempfile.TemporaryDirectory(prefix="run-", dir=FIXTURE) as directory:
        temp = Path(directory)
        classes = temp / "classes"
        classes.mkdir()
        fixtures = []
        for name, text in STUBS.items():
            path = temp / name
            path.write_text(text, encoding="utf-8")
            fixtures.append(path)
        print("Compile real ZdyMessageProtocol.java with javac; no Gradle/download", flush=True)
        subprocess.run([javac, "--release", "8", "-encoding", "UTF-8", "-d", str(classes), str(SOURCE / "ZdyMessageProtocol.java"), str(ROOT / "scripts/EncryptedMessageProtocolTest.java")], check=True)
        subprocess.run([java, "-cp", str(classes), "EncryptedMessageProtocolTest"], check=True)
        compile_args = ["-no-stdlib", "-no-reflect", "-nowarn", "-jvm-target", "17", "-classpath", os.pathsep.join([str(classes), *map(str, dependencies)]), "-d", str(classes), *map(str, [p for p in production if p.suffix == ".kt"] + fixtures + [FIXTURE / "RuntimeRegression.kt"])]
        argfile = temp / "compiler.args"
        response_file(argfile, compile_args)
        print("Compile unchanged production Renderer + MediaSource + Settings with boundary doubles", flush=True)
        subprocess.run([java, "-Xmx768m", "-cp", str(libraries / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True)
        subprocess.run([java, "-Xmx384m", "-cp", os.pathsep.join([str(classes), *map(str, dependencies)]), "t.mma.hooks.items.encryptedbadge.RuntimeRegressionKt", str(temp / "media"), args.case, "verbose" if args.verbose else ""], check=True, timeout=90)
    after = {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in production}
    if before != after:
        raise RuntimeError("Production sources changed concurrently; rerun against the stable production revision")
    print("PASS production source hashes unchanged; Android/device/R8 rendering is outside this JVM regression", flush=True)


if __name__ == "__main__":
    main()
