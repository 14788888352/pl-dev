"""Run production EmojiAtRuntime with an explicit 8.0.80 host fixture.

Self-instrumented host seams model W/Z -> Y -> task -> storage -> scene -> op.
Checks execute the production runtime/state/queue, not a WeChat process. The
optional account-lock negative control changes only a temporary source copy.
"""
from pathlib import Path
import argparse
import hashlib
import os
import subprocess

from test_emoji_member_runtime import FIXTURES as BASE_FIXTURES, ROOT, BASE

FIXTURES = dict(BASE_FIXTURES)
FIXTURES.update({
    "Android.kt": '''package android.content
open class Context {open val applicationContext:Context get()=this;val packageName="com.tencent.mm";val packageManager=PackageManager()}
class PackageManager {fun getPackageInfo(p:String,f:Int)=PackageInfo()}
class PackageInfo {val versionName="8.0.80";val versionCode=3220;val longVersionCode=3220L}
interface SharedPreferences {fun getBoolean(k:String,d:Boolean):Boolean;fun registerOnSharedPreferenceChangeListener(l:OnSharedPreferenceChangeListener);fun unregisterOnSharedPreferenceChangeListener(l:OnSharedPreferenceChangeListener);fun interface OnSharedPreferenceChangeListener{fun onSharedPreferenceChanged(p:SharedPreferences,k:String?)}}
class Prefs:SharedPreferences {var enabled=true;val listeners=mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>();override fun getBoolean(k:String,d:Boolean)=enabled;override fun registerOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener){listeners+=l};override fun unregisterOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener){listeners-=l};fun toggle(v:Boolean){enabled=v;listeners.toList().forEach{it.onSharedPreferenceChanged(this,"enable")}}}
''',
    "Os.kt": '''package android.os
class Bundle
class Looper {companion object {val main=Looper();fun getMainLooper()=main;fun myLooper()=main}}
class Handler(l:Looper){fun post(r:Runnable):Boolean{Tasks.queue+=r;return true};fun postDelayed(r:Runnable,d:Long)=true;fun removeCallbacks(r:Runnable){Tasks.queue.remove(r)}}
object Tasks {val queue=mutableListOf<Runnable>();fun drain(){while(queue.isNotEmpty())queue.removeAt(0).run()}}
object SystemClock {@Volatile var now=0L;fun elapsedRealtime()=now}
''',
    "Xposed.kt": '''package de.robv.android.xposed
open class XC_MethodHook {
 open fun beforeHookedMethod(p:MethodHookParam){}
 open fun afterHookedMethod(p:MethodHookParam){}
 class MethodHookParam {
  var thisObject:Any=Any();var args:Array<Any?> = emptyArray();var throwable:Throwable?=null
  var earlyReturn=false;private var bodyResult:Any?=null
  var result:Any? get()=bodyResult;set(value){bodyResult=value;earlyReturn=true}
  fun setBodyResult(value:Any?){bodyResult=value}
  private val extras=mutableMapOf<String,Any?>()
  fun hasThrowable()=throwable!=null
  fun setObjectExtra(k:String,v:Any?){extras[k]=v};fun getObjectExtra(k:String):Any?=extras[k]
 }
 class Unhook(private val release:()->Unit){var closed=false;fun close(){if(!closed){closed=true;release()}}}
}
''',
    "Core.kt": '''package t.mma.hooks.core
import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Member
class FeatureContext(val app:android.app.Application){fun hostContext():android.content.Context=app}
object DexInstallScheduler {class Installation {var task:(()->Boolean)?=null;fun schedule(f:()->Boolean){task=f};fun close(){task=null}};val tickets=mutableListOf<Installation>();fun installation(k:String,l:String)=Installation().also{tickets+=it};fun run(){tickets.toList().forEach{it.task?.invoke()}}}
object HookRegistry {
 val callbacks=linkedMapOf<Member,XC_MethodHook>()
 fun get()=this
 fun hook(m:Member,c:XC_MethodHook):XC_MethodHook.Unhook {check(!callbacks.containsKey(m));callbacks[m]=c;return XC_MethodHook.Unhook{if(callbacks[m]===c)callbacks.remove(m)}}
 fun unhook(h:XC_MethodHook.Unhook)=h.close()
 fun invoke(receiver:Any,member:Member,args:Array<Any?>,body:()->Any?):Any? {
  val callback=callbacks[member] ?: return body()
  val p=XC_MethodHook.MethodHookParam();p.thisObject=receiver;p.args=args
  callback.beforeHookedMethod(p)
  if(!p.earlyReturn){try{p.setBodyResult(body())}catch(t:Throwable){p.throwable=t}}
  callback.afterHookedMethod(p)
  p.throwable?.let{throw it};return p.result
 }
}
''',
    "Api.kt": '''package t.mma.hooks.api.core
object WeChatApis {@Volatile var self="self";var talker="room@chatroom";var current:android.app.Activity?=null;fun contact()=Contact();fun chatPage()=ChatPage();fun currentActivity()=Current()}
class Contact {fun account()=Account()};class Account {fun selfWxId()=WeChatApis.self};class ChatPage {fun currentTalker()=WeChatApis.talker};class Current {fun currentActivity()=WeChatApis.current}
''',
    "Outgoing.kt": '''package t.mma.hooks.api.message
import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Method
object OutgoingAtMessageHook {
 data class HostProfile(val talkerName:String="O0",val directionName:String="field_isSend",val directionIsField:Boolean=true,val versionName:String="8.0.80",val versionCode:Long=3220L,val directionFallbackName:String?="A0")
 fun hostProfile(c:t.mma.hooks.core.FeatureContext)=HostProfile()
 fun readDirection(m:Any,p:HostProfile):Int?=t.mma.utils.KavaReflector.readField(m,"field_isSend") as? Int
 interface Observer {fun before(p:XC_MethodHook.MethodHookParam){};fun after(p:XC_MethodHook.MethodHookParam){}}
 var observer:Observer?=null
 fun register(m:Method,k:String,o:Observer):java.io.Closeable {check(observer==null);observer=o;return java.io.Closeable{if(observer===o)observer=null}}
 fun fireStorage(message:Any,id:Long) {val p=XC_MethodHook.MethodHookParam();p.thisObject=this;p.args=arrayOf(message,false,false);observer?.before(p);p.setBodyResult(id);observer?.after(p)}
}
''',
    "Utils.kt": '''package t.mma.utils
import java.lang.reflect.*
object HLog {val errors=mutableListOf<Throwable>();fun i(s:String){};fun e(s:String,t:Throwable){errors+=t}}
object KavaReflector {
 private fun field(c:Class<*>,n:String):Field? {var x:Class<*>?=c;while(x!=null){try{return x.getDeclaredField(n).also{it.isAccessible=true}}catch(_:NoSuchFieldException){x=x.superclass}};return null}
 fun readField(o:Any?,n:String):Any?=if(o==null)null else field(o.javaClass,n)?.get(o)
 fun writeField(o:Any?,n:String,v:Any?):Boolean=if(o==null)false else field(o.javaClass,n)?.let{it.set(o,v);if(n=="p")j82.SceneWrites.record(o);true}?:false
 fun invokeMethod(o:Any?,n:String,vararg a:Any?):Any? {if(o==null)return null;val m=o.javaClass.methods.firstOrNull{it.name==n&&it.parameterCount==a.size}?:return null;return invokeOrThrow(m,o,*a)}
 fun findMethodRecursive(c:Class<*>?,n:String,vararg t:Class<*>):Method? {var x=c;while(x!=null){try{return x.getDeclaredMethod(n,*t).also{it.isAccessible=true}}catch(_:NoSuchMethodException){x=x.superclass}};return null}
 // Host methods instrument their own seams: reflection must not dispatch hooks twice.
 fun invokeOrThrow(m:Method?,o:Any?,vararg a:Any?):Any? {require(m!=null);m.isAccessible=true;return try{m.invoke(o,*a)}catch(e:InvocationTargetException){throw e.targetException}}
}
''',
    "Locator.kt": '''package t.mma.hooks.items.emojiat
import java.lang.reflect.*
import com.tencent.mm.storage.*
import com.tencent.mm.storage.emotion.EmojiInfo
import com.tencent.mm.plugin.msg.MsgIdTalker
import com.tencent.mm.feature.emoji.b0
import ga5.d
object EmojiAtSettings {const val ENABLE="enable";val prefs=android.content.Prefs();fun preferences(c:android.content.Context)=prefs}
internal class EmojiAtLocator(c:t.mma.hooks.core.FeatureContext){
 data class Modern(val gate:Method,val entries:List<Method>,val task:Constructor<*>,val prepare:Method,val dispatch:Method,val scene:Constructor<*>)
 data class Targets(val send:Method,val storage:Method,val scene:Constructor<*>,val serialize:Method,val talkerName:String="O0",val modern:Modern?=null)
 fun locate()=TARGET
 companion object {
  val gate=i82.h::class.java.getDeclaredMethod("Y",String::class.java,EmojiInfo::class.java,f9::class.java,MsgIdTalker::class.java,d::class.java,Integer.TYPE)
  val w=i82.h::class.java.getDeclaredMethod("W",android.content.Context::class.java,String::class.java,String::class.java,MsgIdTalker::class.java,Integer.TYPE)
  val z=i82.h::class.java.getDeclaredMethod("Z",String::class.java,EmojiInfo::class.java,f9::class.java,d::class.java,Integer.TYPE)
  val task=k60.p0::class.java.getDeclaredConstructor(com.tencent.mm.feature.emoji.kb::class.java)
  val v=k60.p0::class.java.getDeclaredMethod("v",eb6.l::class.java)
  val l=k60.p0::class.java.getDeclaredMethod("l",kotlin.coroutines.Continuation::class.java)
  val six=j82.y::class.java.getDeclaredConstructor(String::class.java,String::class.java,EmojiInfo::class.java,java.lang.Long.TYPE,Integer.TYPE,Integer.TYPE)
  val seven=j82.y::class.java.getDeclaredConstructor(String::class.java,String::class.java,EmojiInfo::class.java,java.lang.Long.TYPE,Integer.TYPE,Integer.TYPE,String::class.java)
  val TARGET=Targets(b0::class.java.getDeclaredMethod("Vj",String::class.java,EmojiInfo::class.java,f9::class.java,MsgIdTalker::class.java,d::class.java,Integer.TYPE),g9::class.java.getDeclaredMethod("a",f9::class.java,java.lang.Boolean.TYPE,java.lang.Boolean.TYPE),six,gd5.el0::class.java.getDeclaredMethod("op",Integer.TYPE,ByteArray::class.java),"O0",Modern(gate,listOf(w,z),task,v,l,seven))
 }
}
''',
    "EmojiTypes.kt": '''package com.tencent.mm.storage.emotion
class EmojiInfo(@JvmField var md5:String?){fun getMd5()=md5}
''',
    "Message.kt": '''package com.tencent.mm.storage
open class f9(@JvmField var talker:String,@JvmField var md5:String?,@JvmField var msgId:Long=0L,@JvmField var type:Int=47){@JvmField var G:String="<msgsource><native>keep</native></msgsource>";@JvmField var field_isSend:Int=1;fun O0()=talker;fun getType()=type;fun z0():String?=md5;fun r3(v:String){G=v};fun getMsgId()=msgId;fun A0()=field_isSend}
''',
    "MsgIdTalker.kt": '''package com.tencent.mm.plugin.msg
class MsgIdTalker(@JvmField val d:Long,@JvmField val talker:String)
''',
    "Ga5.kt": '''package ga5
class d
''',
    "Kb.kt": '''package com.tencent.mm.feature.emoji
import com.tencent.mm.storage.emotion.EmojiInfo
class kb(@JvmField val a:String,@JvmField val b:EmojiInfo,@JvmField val c:Int)
''',
    "Task.kt": '''package hr3
class j0
''',
    "Callback.kt": '''package eb6
interface l
''',
    "HostControl.kt": '''package i82
object HostControl {var yResult=true;var fallbackCount=0;var wBodyCount=0;var zBodyCount=0;var throwV=false;var nextId=1000L;var nextMessage:com.tencent.mm.storage.f9?=null;val legacy=com.tencent.mm.feature.emoji.b0()}
''',
    "ModernHost.kt": '''package i82
import android.content.Context
import com.tencent.mm.storage.f9
import com.tencent.mm.storage.emotion.EmojiInfo
import com.tencent.mm.plugin.msg.MsgIdTalker
import com.tencent.mm.feature.emoji.kb
import ga5.d
import k60.p0
import t.mma.hooks.core.HookRegistry as Hooks
import t.mma.hooks.items.emojiat.EmojiAtLocator as L
class h {
 var wArgs:List<Any?> = emptyList();var zArgs:List<Any?> = emptyList()
 fun Y(talker:String,emoji:EmojiInfo,message:f9?,id:MsgIdTalker,ext:d?,i:Int):Boolean = Hooks.invoke(this,L.gate,arrayOf(talker,emoji,message,id,ext,i)) {
  if(!HostControl.yResult) false else {lastTask=p0(kb(talker,emoji,i));true}
 } as Boolean
 fun W(context:Context,talker:String,path:String,id:MsgIdTalker,i:Int):Boolean = Hooks.invoke(this,L.w,arrayOf(context,talker,path,id,i)) {
  HostControl.wBodyCount++;wArgs=listOf(context,talker,path,id,i);val emoji=EmojiInfo(path)
  val modern=Y(talker,emoji,null,id,null,i)
  if(!modern){HostControl.fallbackCount++;HostControl.legacy.Vj(talker,emoji,null,id,null,i)}
  true
 } as Boolean
 fun Z(talker:String,emoji:EmojiInfo,message:f9?,ext:d?,i:Int) {Hooks.invoke(this,L.z,arrayOf(talker,emoji,message,ext,i)) {
  HostControl.zBodyCount++;zArgs=listOf(talker,emoji,message,ext,i);val id=MsgIdTalker(message?.msgId?:0,talker)
  if(!Y(talker,emoji,message,id,ext,i))HostControl.legacy.Vj(talker,emoji,message,id,ext,i)
  Unit
 }}
 companion object {@Volatile var lastTask:p0?=null}
}
''',
    "LegacyHost.kt": '''package com.tencent.mm.feature.emoji
import com.tencent.mm.storage.f9
import com.tencent.mm.storage.emotion.EmojiInfo
import com.tencent.mm.plugin.msg.MsgIdTalker
import ga5.d
import i82.HostControl
import j82.y
import t.mma.hooks.core.HookRegistry as Hooks
import t.mma.hooks.items.emojiat.EmojiAtLocator as L
import t.mma.hooks.api.message.OutgoingAtMessageHook
class b0 {
 var sends=0;var message:f9?=null;var scene:y?=null;var arguments:List<Any?> = emptyList()
 fun Vj(t:String,e:EmojiInfo,m:f9?,id:MsgIdTalker,x:d?,i:Int){Hooks.invoke(this,L.TARGET.send,arrayOf(t,e,m,id,x,i)){
  sends++;arguments=listOf(t,e,m,id,x,i);val row=m?:f9(t,e.getMd5(),HostControl.nextId++)
  message=row;OutgoingAtMessageHook.fireStorage(row,row.msgId);scene=y("src",t,e,row.msgId,0,i)
  Unit
 }}
}
''',
    "TaskImpl.kt": '''package k60
import eb6.l
import hr3.j0
import com.tencent.mm.feature.emoji.kb
import com.tencent.mm.storage.f9
import t.mma.hooks.core.HookRegistry as Hooks
import t.mma.hooks.items.emojiat.EmojiAtLocator as L
import t.mma.hooks.api.message.OutgoingAtMessageHook
import i82.HostControl
import j82.y
class p0(@JvmField val i:kb){
 var vCalls=0;var lCalls=0;var useSix=false;var message:f9?=null;var scene:y?=null
 init{Hooks.invoke(this,L.task,arrayOf(i)){Unit}}
 fun v(callback:l):j0=Hooks.invoke(this,L.v,arrayOf(callback)){
  vCalls++;if(HostControl.throwV)error("task v failure")
  val row=HostControl.nextMessage?:f9(i.a,i.b.getMd5(),HostControl.nextId++)
  HostControl.nextMessage=null;message=row;OutgoingAtMessageHook.fireStorage(row,row.msgId);j0()
 } as j0
 fun l(c:kotlin.coroutines.Continuation<Any?>):Any=Hooks.invoke(this,L.l,arrayOf(c)){
  lCalls++;val id=message?.msgId?:0L
  scene=if(useSix)y("src",i.a,i.b,id,0,i.c) else y("src",i.a,i.b,id,0,i.c,"extra")
  Any()
 } as Any
}
''',
    "Scene.kt": '''package j82
import com.tencent.mm.storage.emotion.EmojiInfo
import gd5.el0
import t.mma.hooks.core.HookRegistry as Hooks
import t.mma.hooks.items.emojiat.EmojiAtLocator as L
object SceneWrites {val counts=java.util.IdentityHashMap<Any,Int>();var six=0;var seven=0;fun record(o:Any){counts[o]=(counts[o]?:0)+1}}
class y(a:String,b:String,c:EmojiInfo,id:Long,e:Int,f:Int,g:String?){
 @JvmField val item=el0();@JvmField val d=Node1(item)
 init{Hooks.invoke(this,L.seven,arrayOf(a,b,c,id,e,f,g)){SceneWrites.seven++;Unit}}
 constructor(a:String,b:String,c:EmojiInfo,id:Long,e:Int,f:Int):this(a,b,c,id,e,f,null){
  Hooks.invoke(this,L.six,arrayOf(a,b,c,id,e,f)){SceneWrites.six++;Unit}
 }
}
class Node1(item:el0){@JvmField val a=Node2(item)}
class Node2(item:el0){@JvmField val a=Node3(item)}
class Node3(item:el0){@JvmField val e=listOf(item)}
''',
    "RequestItem.kt": '''package gd5
import t.mma.hooks.core.HookRegistry as Hooks
import t.mma.hooks.items.emojiat.EmojiAtLocator as L
class el0 {
 @JvmField var p:String="<msgsource><native>keep</native></msgsource>";var serialized:String?=null
 fun op(tag:Int,out:ByteArray):Int=Hooks.invoke(this,L.TARGET.serialize,arrayOf(tag,out)){serialized=p;tag} as Int
}
''',
    "Storage.kt": '''package com.tencent.mm.storage
class g9 {fun a(m:f9,b:Boolean,c:Boolean):Long=m.msgId}
''',
})

FIXTURES["Test.kt"] = '''package t.mma.hooks.items.emojiat
import android.os.Tasks
import android.view.Frames
import android.content.Context
import t.mma.hooks.api.core.WeChatApis as Api
import t.mma.hooks.core.*
import t.mma.ui.miuix.MentionSelectionDialogs as Ui
import i82.HostControl as C
import i82.h
import k60.p0
import com.tencent.mm.storage.f9
import com.tencent.mm.storage.emotion.EmojiInfo
import com.tencent.mm.plugin.msg.MsgIdTalker
import j82.SceneWrites
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext

private const val ROOM="room@chatroom"
private const val MD5="0123456789abcdef0123456789abcdef"
private const val ORIGINAL="<msgsource><native>keep</native></msgsource>"
private var assertions=0
private fun verify(ok:Boolean,message:String){assertions++;check(ok){message}}
private fun source(user:String)=ORIGINAL.replace("</msgsource>","<atuserlist><![CDATA[$user]]></atuserlist></msgsource>")
private fun field(o:Any,n:String)=o.javaClass.getDeclaredField(n).also{it.isAccessible=true}
@Suppress("UNCHECKED_CAST") private fun taskMap(r:Any)=field(r,"taskSends").get(r) as MutableMap<Any,Any>
@Suppress("UNCHECKED_CAST") private fun scope(r:Any)=field(r,"scope").get(r) as ThreadLocal<Any>
private val continuation=object:Continuation<Any?>{override val context=EmptyCoroutineContext;override fun resumeWith(result:Result<Any?>){}}
private fun choose(user:String){Ui.pages.last().pick(1);Tasks.drain();Frames.drain();Ui.pages.last().confirm(listOf(Ui.Member(user,user)));Tasks.drain()}
private fun offerW(manager:h):Pair<Context,MsgIdTalker>{
 val context=Context();val id=MsgIdTalker(0,ROOM);val before=C.wBodyCount;val previous=h.lastTask
 verify(manager.W(context,ROOM,MD5,id,7),"W intercept must return consumed")
 Tasks.drain();verify(C.wBodyCount==before&&h.lastTask===previous,"W body ran before selection")
 return context to id
}
private fun newTask(manager:h,user:String):p0{
 val args=offerW(manager);val before=C.wBodyCount;choose(user)
 verify(C.wBodyCount==before+1,"W resumed more than once")
 verify(manager.wArgs[0]===args.first&&manager.wArgs[3]===args.second&&manager.wArgs[4]==7,"W native args changed")
 return h.lastTask?:error("W task missing")
}
private fun dispatch(r:Any,task:p0,user:String,six:Boolean=false){
 verify(taskMap(r).containsKey(task),"task association missing")
 task.useSix=six;task.v(object:eb6.l{})
 verify(task.message?.G==source(user),"stored message G has wrong list: ${task.message?.G}")
 verify(scope(r).get()==null,"v leaked thread-local scope")
 val oldSix=SceneWrites.six;val oldSeven=SceneWrites.seven;task.l(continuation)
 val item=task.scene?.item?:error("scene missing")
 verify(item.p==source(user),"scene request has wrong list: ${item.p}")
 verify(SceneWrites.seven==oldSeven+1&&SceneWrites.six==oldSix+(if(six)1 else 0),"scene delegation/dispatch count wrong")
 verify(SceneWrites.counts[item]==1,"six/seven duplicated same request binding")
 verify(task.vCalls==1&&task.lCalls==1,"task dispatched twice")
 verify(scope(r).get()==null,"l leaked thread-local scope")
 item.p="changed-by-native";item.op(0,ByteArray(0))
 verify(item.serialized==source(user)&&item.p==source(user),"serializer did not restore bound list")
 verify(SceneWrites.counts[item]==2,"serialize performed duplicate writes")
}
private class BlockingMap(val entered:CountDownLatch,val release:CountDownLatch):HashMap<Any,Any>(){
 override fun clear(){entered.countDown();check(release.await(5,TimeUnit.SECONDS)){"release latch timeout"};super.clear()}
}
private fun accountRace(runtime:Any,manager:h){
 val entered=CountDownLatch(1);val release=CountDownLatch(1);val map=BlockingMap(entered,release)
 field(runtime,"taskSends").set(runtime,map);field(runtime,"sourceAccount").set(runtime,"A");Api.self="B"
 val checkAccount=runtime.javaClass.getDeclaredMethod("checkAccount").also{it.isAccessible=true}
 val choiceType=runtime.javaClass.declaredClasses.single{it.simpleName=="Choice"}
 val ctor=choiceType.declaredConstructors.single().also{it.isAccessible=true}
 val epoch=field(runtime,"generation").getInt(runtime)
 val args=arrayOf<Any?>(Context(),ROOM,MD5,MsgIdTalker(0,ROOM),7)
 val choice=ctor.newInstance(EmojiAtLocator.TARGET,EmojiAtLocator.w,manager,args,ROOM,epoch,"B")
 val resume=runtime.javaClass.getDeclaredMethod("resume",choiceType,List::class.java).also{it.isAccessible=true}
 val failures=ConcurrentLinkedQueue<Throwable>();val newTask=AtomicReference<p0?>();val done=CountDownLatch(1)
 val old=Thread({try{checkAccount.invoke(runtime)}catch(t:Throwable){failures.add(t)}},"old-account-cleanup")
 val newer=Thread({try{resume.invoke(runtime,choice,listOf("bob"));newTask.set(h.lastTask)}catch(t:Throwable){failures.add(t)}finally{done.countDown()}},"new-account-send")
 old.start();verify(entered.await(5,TimeUnit.SECONDS),"old clear never entered")
 newer.start();var blocked=false
 try{
  val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3)
  while(System.nanoTime()<deadline&&done.count!=0L){if(newer.state==Thread.State.BLOCKED){blocked=true;break};Thread.yield()}
 }finally{release.countDown();old.join(5000);newer.join(5000)}
 verify(!old.isAlive&&!newer.isAlive&&failures.isEmpty(),"account race threads failed: $failures")
 verify(blocked,"account transition must block until clear completes")
 val task=newTask.get()?:error("new account task missing")
 verify(map.containsKey(task),"old cleanup erased real new-account task association")
 verify(field(runtime,"sourceAccount").get(runtime)=="B","account publication wrong")
 dispatch(runtime,task,"bob")
}
fun main(){
 val app=android.app.Application();val activity=android.app.Activity();Api.current=activity
 val runtime=EmojiAtRuntime(FeatureContext(app));runtime.install();Tasks.drain();DexInstallScheduler.run();app.resume(activity);Tasks.drain()
 val manager=h()
 // Real W interception, one native resume, production G/request/serialization mutation.
 val first=newTask(manager,"bob");dispatch(runtime,first,"bob")
 // Same room and MD5, distinct task objects, interleaved storage then reverse scene order.
 val alice=newTask(manager,"alice");val bob=newTask(manager,"bob")
 verify(alice!==bob&&alice.i.b.getMd5()==bob.i.b.getMd5(),"isolation inputs differ")
 alice.v(object:eb6.l{});bob.v(object:eb6.l{})
 verify(alice.message?.G==source("alice")&&bob.message?.G==source("bob"),"same-MD5 storage lists crossed")
 bob.l(continuation);alice.l(continuation)
 verify(alice.scene?.item?.p==source("alice")&&bob.scene?.item?.p==source("bob"),"same-MD5 scene lists crossed")
 verify(alice.vCalls==1&&bob.vCalls==1&&alice.lCalls==1&&bob.lCalls==1,"interleaving duplicated dispatch")
 // The six-argument constructor delegates to seven on the same object/item.
 val six=newTask(manager,"alice");dispatch(runtime,six,"alice",true)
 // Z preserves emoji/message/extension identity; valid resends acquire the list.
 val emoji=EmojiInfo(MD5);val existing=f9(ROOM,MD5,77);val ext=ga5.d();val zBefore=C.zBodyCount
 manager.Z(ROOM,emoji,existing,ext,9);Tasks.drain()
 verify(C.zBodyCount==zBefore&&existing.G==ORIGINAL,"Z ran before selection")
 choose("bob");verify(C.zBodyCount==zBefore+1&&existing.G==source("bob"),"valid resend list missing")
 verify(manager.zArgs[1]===emoji&&manager.zArgs[2]===existing&&manager.zArgs[3]===ext&&manager.zArgs[4]==9,"Z native args changed")
 for(row in listOf(f9(ROOM,"fedcba9876543210fedcba9876543210",78),f9("other@chatroom",MD5,79),f9(ROOM,MD5,80,1),f9(ROOM,MD5,81).also{it.field_isSend=0})){
  val count=C.zBodyCount;manager.Z(ROOM,EmojiInfo(MD5),row,ext,7);Tasks.drain();choose("bob")
  verify(C.zBodyCount==count+1&&row.G==ORIGINAL,"invalid resend mutated or failed to reach native body")
 }
 // Missing MD5 cannot bind either an existing row or a modern task.
 val nullRow=f9(ROOM,null,82);manager.Z(ROOM,EmojiInfo(null),nullRow,ext,7);Tasks.drain();choose("bob")
 val nullTask=h.lastTask!!;verify(nullRow.G==ORIGINAL&&!taskMap(runtime).containsKey(nullTask),"null MD5 was associated")
 nullTask.v(object:eb6.l{});nullTask.l(continuation)
 verify(nullTask.message?.G==ORIGINAL&&nullTask.scene?.item?.p==ORIGINAL,"null MD5 leaked a mention")
 // Y=false really invokes legacy Vj, storage, and the delegated scene once.
 C.yResult=false;val legacyBefore=C.legacy.sends;val fallbackBefore=C.fallbackCount;val oldTask=h.lastTask
 offerW(manager);choose("bob")
 verify(C.fallbackCount==fallbackBefore+1&&C.legacy.sends==legacyBefore+1&&h.lastTask===oldTask,"Y=false did not use legacy Vj exactly once")
 verify(C.legacy.message?.G==source("bob")&&C.legacy.scene?.item?.p==source("bob"),"legacy fallback list missing")
 verify(SceneWrites.counts[C.legacy.scene!!.item]==1,"delegated legacy scene rebound item")
 C.yResult=true
 // Ordinary send/cancel keep the native source and do not attach a task list.
 offerW(manager);Ui.pages.last().pick(0);Tasks.drain();val ordinary=h.lastTask!!
 verify(!taskMap(runtime).containsKey(ordinary),"ordinary send acquired list")
 ordinary.v(object:eb6.l{});ordinary.l(continuation)
 verify(ordinary.message?.G==ORIGINAL&&ordinary.scene?.item?.p==ORIGINAL,"ordinary send mutated source")
 offerW(manager);val count=C.wBodyCount;Ui.pages.last().close();Tasks.drain();verify(C.wBodyCount==count,"cancel sent a message")
 // Task exception drops association and restores ThreadLocal even on failure.
 val failed=newTask(manager,"bob");C.throwV=true;val error=runCatching{failed.v(object:eb6.l{})}.exceptionOrNull();C.throwV=false
 verify(error!=null&&!taskMap(runtime).containsKey(failed)&&scope(runtime).get()==null,"task exception leaked association/scope")
 // Expired association is rejected even if the host still retains its task object.
 val expired=newTask(manager,"bob");android.os.SystemClock.now+=120_001
 expired.v(object:eb6.l{});expired.l(continuation)
 verify(!taskMap(runtime).containsKey(expired)&&expired.message?.G==ORIGINAL&&expired.scene?.item?.p==ORIGINAL,"expired task retained list")
 // Account switch pauses clear at a real production map seam and resumes a real B send.
 accountRace(runtime,manager)
 verify(t.mma.utils.HLog.errors.isEmpty(),"production reported unexpected host/ABI failures: ${t.mma.utils.HLog.errors}")
 runtime.destroy();Tasks.drain()
 verify(app.callbacks.isEmpty()&&HookRegistry.callbacks.isEmpty()&&taskMap(runtime).isEmpty(),"destroy leaked hooks/state")
 println("PASS production modern 8.0.80: W/Z consumed before choice, exact args, G/request/serialize lists, same-MD5 task interleaving, six-to-seven same-item dedup, real Vj fallback, null MD5/type/direction guards, ordinary/cancel, exception/expiry, deterministic real new-account task race")
 println("PASS modern runtime assertions: $assertions; no Android rendering/WeChat/network execution")
}
'''


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--account-race-negative-control", action="store_true")
    args = parser.parse_args()
    report = ROOT / "build/reports/emoji-at-modern-8080"
    report.mkdir(parents=True, exist_ok=True)
    fixtures = report / "fixtures"
    fixtures.mkdir(exist_ok=True)
    fixture_sources = []
    for name, text in FIXTURES.items():
        path = fixtures / name
        path.write_text(text, encoding="utf-8")
        fixture_sources.append(path)
    tool = next((p / ".toolchain" for p in ROOT.parents if (p / ".toolchain").is_dir()), None)
    configured_lib = os.environ.get("KOTLIN_LIB_DIR")
    lib = Path(configured_lib) if configured_lib else (tool / "folded-kotlin" if tool else Path("/tmp/hchat-voice-regression"))
    java = os.environ.get("JAVA") or (str(tool / "jdk-21.0.13+9/bin/java.exe") if tool else "java")
    std = next(lib.glob("kotlin-stdlib-[0-9]*.jar"))
    production = [BASE / "hooks/items/emojiat" / name for name in
                  ("EmojiAtRuntime.kt", "EmojiAtState.kt", "EmojiAtChoiceQueue.kt")]
    production.append(BASE / "hooks/core/IdleSerialExecutor.kt")
    before = {path: hashlib.sha256(path.read_bytes()).hexdigest() for path in production}

    def compile_and_run(sources, jar, capture=False):
        subprocess.run([java, "-Xmx512m", "-Dfile.encoding=UTF-8", "-cp", str(lib / "*"),
                        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-nowarn", "-no-stdlib", "-no-reflect",
                        "-classpath", str(std), "-d", str(jar), *map(str, sources + fixture_sources)],
                       check=True, timeout=180)
        return subprocess.run([java, "-cp", os.pathsep.join((str(jar), str(std))),
                               "t.mma.hooks.items.emojiat.TestKt"], check=not capture,
                              capture_output=capture, text=True, encoding="utf-8", timeout=45)

    compile_and_run(production, report / "runtime.jar")
    if args.account_race_negative_control:
        runtime = production[0]
        text = runtime.read_text(encoding="utf-8")
        anchor = "@Synchronized private fun checkAccount()"
        assert text.count(anchor) == 1
        negative = report / "negative-control"
        negative.mkdir(exist_ok=True)
        copy = negative / runtime.name
        copy.write_text(text.replace(anchor, "private fun checkAccount()"), encoding="utf-8")
        result = compile_and_run([copy, *production[1:]], negative / "runtime.jar", capture=True)
        assert result.returncode != 0 and "account transition must block until clear completes" in result.stderr, result.stdout + result.stderr
        print("PASS negative control: removing only the account lock reproduces the new-send cleanup race")
    assert before == {path: hashlib.sha256(path.read_bytes()).hexdigest() for path in production}
    print("PASS production source digests unchanged")


if __name__ == "__main__":
    main()
