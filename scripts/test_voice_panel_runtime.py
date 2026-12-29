"""Exercise production 8.0.78 takeover and the exact 8.0.80 Feature failure boundary.
No Gradle, JNI, device or host UI operations. The actual modern Xposed bridge,
XC_MethodHook, KavaReflector and exact VoicePanelMenus are compiled; framework,
scheduling, UI and host bodies are synthetic doubles with ABI projected from smali.
This is a host/JVM regression, not a phone or Android UI execution.
Set VOICE_TEST_JAVA / VOICE_TEST_KOTLIN_LIB if needed; all output stays under the repo.
"""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile
import urllib.request
from test_voice_panel_encrypted import audio_model, compile_envelope

ROOT = Path(__file__).resolve().parents[1]
TOOLCHAIN = next((p / '.toolchain' for p in ROOT.parents if (p / '.toolchain/folded-kotlin').is_dir()), ROOT.parents[1] / '.toolchain')
JAVA = os.environ.get('VOICE_TEST_JAVA') or shutil.which('java') or str(TOOLCHAIN / 'jdk-21.0.13+9/bin/java.exe')
LIB = Path(os.environ['VOICE_TEST_KOTLIN_LIB']) if os.environ.get('VOICE_TEST_KOTLIN_LIB') else next((TOOLCHAIN / 'gradle-home/wrapper/dists/gradle').glob('*/gradle-*/lib'))
STDLIB = next(LIB.glob('kotlin-stdlib-*.jar'))
JAVAC = str(Path(JAVA).with_name('javac.exe' if os.name == 'nt' else 'javac'))
BASE = ROOT / 'app/src/main/java/t/mma'
MODERN = ROOT / 'app/src/modern/java'

# CI runners do not carry the developer's Gradle cache; fetch the tiny reflection
# runtime from Maven Central when VOICE_TEST_KOTLIN_LIB is the only input.
_DEP_CACHE = Path(os.environ.get('VOICE_TEST_DEPS_CACHE', str(Path.home() / '.cache' / 'hchat-voice-panel')))
_MAVEN = 'https://repo.maven.apache.org/maven2'
def _dependency(group, artifact, version, filename=None):
    filename = filename or f'{artifact}-{version}.jar'
    local = _DEP_CACHE / filename
    if not local.is_file():
        local.parent.mkdir(parents=True, exist_ok=True)
        url = f'{_MAVEN}/{group.replace(".", "/")}/{artifact}/{version}/{filename}'
        temporary = None
        try:
            with tempfile.NamedTemporaryFile(dir=local.parent, suffix='.part', delete=False) as stream:
                temporary = Path(stream.name)
                with urllib.request.urlopen(url, timeout=60) as response:
                    shutil.copyfileobj(response, stream)
            assert temporary.read_bytes().startswith(b'PK'), f'Expected JAR from {url}'
            os.replace(temporary, local)
        finally:
            if temporary is not None and temporary.exists():
                temporary.unlink()
    return local

def _cached_or_maven(group, artifact, version):
    candidates = list((TOOLCHAIN / 'gradle-home/caches/modules-2/files-2.1' / group / artifact / version).glob('**/*.jar'))
    return candidates[0] if candidates else _dependency(group, artifact, version)

KAVA = [_cached_or_maven('com.highcapable.kavaref', artifact, '1.1.0')
        for artifact in ('kavaref-core', 'kavaref-extension')]
_KOTLIN_VERSION = STDLIB.stem.removeprefix('kotlin-stdlib-')
REFLECT = next(LIB.glob(f'kotlin-reflect-{_KOTLIN_VERSION}.jar'), None) or _cached_or_maven('org.jetbrains.kotlin', 'kotlin-reflect', _KOTLIN_VERSION)
STUBS = {
'Android.kt': '''package android.content
 open class Context(val packageName:String="com.tencent.mm") {
  open val applicationContext:Context get()=this
 val cacheDir=java.io.File(System.getProperty("java.io.tmpdir"));val resources=android.content.res.Resources()
 val packageManager=android.content.pm.PackageManager()
}

interface SharedPreferences {fun getBoolean(k:String,d:Boolean):Boolean;fun edit():Editor;interface Editor {fun putBoolean(k:String,v:Boolean):Editor;fun apply()}}
class Prefs:SharedPreferences {
 val values=mutableMapOf<String,Boolean>()
 override fun getBoolean(k:String,d:Boolean)=values[k]?:d
 override fun edit()=object:SharedPreferences.Editor {
  override fun putBoolean(k:String,v:Boolean)=apply{values[k]=v};override fun apply(){}
 }
}
''',
'PackageManager.kt': '''package android.content.pm
class PackageInfo {var versionName="8.0.78";var versionCode=3180;var longVersionCode=3180L}
class PackageManager {val info=PackageInfo();fun getPackageInfo(n:String,f:Int)=info}
''',
'Resources.kt': '''package android.content.res
class Resources {
 fun getResourceEntryName(id:Int):String=error("Click targeting must not inspect drawable/resource ids")
 fun getIdentifier(n:String,t:String,p:String)=1
}
''',
'Activity.kt': '''package android.app
 class Application(name:String="com.tencent.mm"):android.content.Context(name)
 class Activity(val application:Application=Application(),name:String=application.packageName):android.content.Context(name){override val applicationContext get()=application;var isFinishing=false;var isDestroyed=false;val window=Window();class Window{var decorView:android.view.View=android.view.ViewGroup()}}
''',
'Os.kt': '''package android.os
object Build {object VERSION {var SDK_INT=36}}
class Looper {companion object {val main=Looper();fun getMainLooper()=main;fun myLooper()=main}}
class Handler(l:Looper) {fun post(r:Runnable):Boolean{r.run();return true};fun removeCallbacksAndMessages(x:Any?) {}}
''',
'View.kt': '''package android.view
open class View(val context:android.content.Context=android.content.Context()) {
 var id=NO_ID;var tag:Any?=null;var parent:View?=null;var isAttachedToWindow=true
 val resources get()=context.resources
 var nativeDispatches=0
 private var nativeListener:OnClickListener?=null
 fun interface OnClickListener {fun onClick(v:View)}
 fun setOnClickListener(listener:OnClickListener?){nativeListener=listener}
 open fun performClick():Boolean {nativeDispatches++;val listener=nativeListener?:return false;listener.onClick(this);return true}
 open fun callOnClick():Boolean {nativeDispatches++;val listener=nativeListener?:return false;listener.onClick(this);return true}
 fun postOnAnimation(action:Runnable){FrameQueue.pending+=action}
 companion object {const val NO_ID=-1}
}
class ViewGroup:View(){val children=mutableListOf<View>();val childCount get()=children.size;fun getChildAt(i:Int)=children[i];fun addView(v:View){children+=v;v.parent=this}}
interface MenuItem {val itemId:Int;val groupId:Int;fun setIcon(i:Int):MenuItem}
interface ContextMenu {interface ContextMenuInfo}
object FrameQueue {
 val pending=mutableListOf<Runnable>()
 fun drain(){while(pending.isNotEmpty())pending.removeAt(0).run()}
}
''',
'Toast.kt': '''package android.widget
class Toast {fun show(){};companion object{const val LENGTH_SHORT=0;fun makeText(c:android.content.Context,s:String,d:Int)=Toast()}}
''',
'R.kt': '''package android
object R {object drawable {const val ic_media_play=1}}
''',
'Media.kt': '''package android.media
class MediaFormat {fun getString(k:String):String?="audio/test";fun containsKey(k:String)=true;fun getLong(k:String)=2500000L;fun getInteger(k:String)=16000;companion object{const val KEY_MIME="mime";const val KEY_DURATION="durationUs";const val KEY_SAMPLE_RATE="sample-rate"}}
class MediaExtractor {var trackCount=1;fun setDataSource(s:String){};fun getTrackFormat(i:Int)=MediaFormat();fun release(){}}
class MediaMetadataRetriever {fun setDataSource(s:String){};fun extractMetadata(k:Int)="2500";fun release(){};companion object{const val METADATA_KEY_DURATION=9}}
''',
'Log.java': '''package android.util;
public final class Log {
 public static final int INFO=4, ERROR=6;
 public static int println(int p,String t,String m){return 0;}
 public static String getStackTraceString(Throwable t){return t.toString();}
}
''',
'XposedInterface.java': '''package io.github.libxposed.api;
import java.lang.reflect.Executable;
import java.util.List;
public interface XposedInterface {
 enum ExceptionMode { PROTECTIVE }
 HookBuilder hook(Executable method);
 void log(int priority,String tag,String message);
 void log(int priority,String tag,String message,Throwable throwable);
 interface HookBuilder {
  HookBuilder setPriority(int priority);
  HookBuilder setExceptionMode(ExceptionMode mode);
  HookHandle intercept(Interceptor interceptor);
 }
 interface HookHandle {void unhook();}
 interface Interceptor {Object intercept(Chain chain) throws Throwable;}
 interface Chain {
  Object getThisObject();
  List<Object> getArgs();
  Object proceed(Object[] args) throws Throwable;
  Object proceedWith(Object receiver,Object[] args) throws Throwable;
 }
}
''',
'FakeXposed.java': '''package t.mma.test;
import io.github.libxposed.api.XposedInterface;
import java.lang.reflect.*;
import java.util.*;
public final class FakeXposed implements XposedInterface {
 public static final class Entry {
  final Executable method; final Interceptor interceptor; boolean active=true;
  Entry(Executable method,Interceptor interceptor){this.method=method;this.interceptor=interceptor;}
 }
 public final List<Entry> entries=new ArrayList<>();
 public int originalCalls,argsOnlyProceeds,receiverProceeds;
 public HookBuilder hook(Executable method){return new HookBuilder(){
  public HookBuilder setPriority(int priority){return this;}
  public HookBuilder setExceptionMode(ExceptionMode mode){return this;}
  public HookHandle intercept(Interceptor interceptor){Entry e=new Entry(method,interceptor);entries.add(e);return ()->e.active=false;}
 };}
 public void log(int p,String t,String m){}
 public void log(int p,String t,String m,Throwable e){}
 public int activeCount(){return (int)entries.stream().filter(e->e.active).count();}
 public int activeFor(Method method){return (int)entries.stream().filter(e->e.active&&e.method.equals(method)).count();}
 public Object invoke(Method method,Object receiver,Object... args) throws Throwable {
  List<Entry> selected=new ArrayList<>();for(Entry e:entries)if(e.active&&e.method.equals(method))selected.add(e);
  return next(selected,0,method,receiver,args);
 }
 private Object next(List<Entry> hooks,int index,Method method,Object receiver,Object[] args) throws Throwable {
  if(index==hooks.size()){
   originalCalls++;method.setAccessible(true);
   try{return method.invoke(receiver,args);}catch(InvocationTargetException e){throw e.getCause();}
  }
  return hooks.get(index).interceptor.intercept(new Chain(){
   public Object getThisObject(){return receiver;}
   public List<Object> getArgs(){return Arrays.asList(args);}
   public Object proceed(Object[] replacement) throws Throwable{argsOnlyProceeds++;return next(hooks,index+1,method,receiver,replacement);}
   public Object proceedWith(Object replacement,Object[] values) throws Throwable{
    if(replacement==null)throw new IllegalArgumentException("modern static receiver must use args-only proceed");
    receiverProceeds++;return next(hooks,index+1,method,replacement,values);
   }
  });
 }
}
''',
'Core.kt': '''package t.mma.hooks.core
import de.robv.android.xposed.XC_MethodHook
open class BaseFeature {
 open fun featureId()="";open fun name()="";open fun isEnabled(c:FeatureContext)=true
 open fun onFeatureInit(c:FeatureContext){};open fun onFeatureInstall(c:FeatureContext){}
 fun registerSettingsProvider(p:Any){};fun trackResource(f:()->Unit){}
 fun <T>subscribe(c:Class<T>,f:(T)->Unit){};fun logError(s:String,e:Throwable?){}
}
class FeatureContext(private val host:android.content.Context=android.content.Context(),private val loader:ClassLoader=FeatureContext::class.java.classLoader!!) {
 fun hostContext()=host;fun hostClassLoader()=loader
}
object DexInstallScheduler {
 val pending=mutableListOf<Installation>()
 class Installation {var closed=false;var task:(()->Boolean)?=null
  fun schedule(f:()->Boolean){if(!closed){task=f;if(this !in pending)pending+=this}}
  fun close(){closed=true;task=null;pending.remove(this)}
 }
 fun installation(k:String,n:String)=Installation()
 fun <T> queryDexKit(f:()->T):T=f()
}
object HookRegistry {
 val framework=t.mma.test.FakeXposed().also{t.mma.modern.ModernXposedRuntime.attach(it)}
 var failNextHook=false
 fun get()=this
 fun hook(m:java.lang.reflect.Method,c:XC_MethodHook):XC_MethodHook.Unhook {
  if(failNextHook){failNextHook=false;error("fixture native hook failure")}
  return t.mma.modern.ModernXposedRuntime.hook(m,c)
 }
 fun unhook(u:XC_MethodHook.Unhook)=u.unhook()
 fun fire(m:java.lang.reflect.Method,o:Any?,vararg a:Any?):Any?=framework.invoke(m,o,*a)
 fun active()=framework.activeCount()
}
''',
'Log.kt': '''package t.mma.utils
object HLog {val messages=mutableListOf<String>();fun i(s:String){messages+=s};fun e(s:String,e:Throwable){messages+=s}}
''',

'Events.kt': '''package t.mma.event
object Events{class DexReady}
''',
'Storage.kt': '''package t.mma.preferences
object HchatStorage{val prefs=android.content.Prefs();fun preferences(c:android.content.Context,n:String)=prefs}
''',
'Api.kt': '''package t.mma.hooks.api.core
object WeChatApis {
 val current=Current();val store=Store();val accountApi=Account();val contactApi=Contacts()
 fun currentActivity():Current?=current;fun messageStore():Store?=store
 fun account():Account?=accountApi;fun contacts():Contacts?=contactApi;fun media():Media?=Media()
}
class Current{var activity:android.app.Activity?=android.app.Activity();fun currentActivity()=activity}
class Store {val messages=mutableMapOf<Long,t.mma.hooks.api.model.WeChatMessage>();fun getMessageById(id:Long)=messages[id]}
class Account {
 var nickname="自己的昵称";var failName=false;var nameCalls=0
 fun selfWxId()="wxid_self"
 fun selfName():String {nameCalls++;check(!failName){"fixture account nickname failure"};return nickname}
}
data class Contact(val nickname:String,val remarkName:String)
class Contacts {
 val names=mutableMapOf<String,String>();val remarks=mutableMapOf<String,String>()
 val rooms=mutableMapOf<Pair<String,String>,String>();val lookups=mutableListOf<String>()
 val roomLookups=mutableListOf<Pair<String,String>>()
 val failContacts=mutableSetOf<String>();val failRooms=mutableSetOf<Pair<String,String>>()
 fun getContact(s:String):Contact? {
  lookups+=s;check(s !in failContacts){"fixture contact failure"}
  return if(s in names||s in remarks)Contact(names[s].orEmpty(),remarks[s].orEmpty()) else null
 }
 fun getGroupMemberRoomDisplayName(t:String,s:String):String {
  lookups+=s;roomLookups+=t to s;check((t to s) !in failRooms){"fixture room nickname failure"}
  return rooms[t to s].orEmpty()
 }
}
class Media{fun voices():Voice?=Voice()}
class Voice {
 fun resolvePath(n:Any,f:String):String { calls+=f;return paths[f] ?: f }
 companion object {val paths=mutableMapOf<String,String>();val calls=mutableListOf<String>()}
}
''',

'MediaApi.kt': '''package t.mma.hooks.api.media
object VoiceMessageDurationResolver{fun resolve(n:Any,f:String,id:Long,c:List<String>,d:Int)=d}
''',
'Codec.kt': '''package t.mma.media
class AudioTransformBridge {
 internal data class PcmDecodeResult(val code:Int,val sampleRate:Int)
 fun silkToPcm(input:String,output:String,hz:Int):Int{java.io.File(output).writeBytes(ByteArray(96000));return 0}
 internal fun autoToMonoPcmWithInfo(input:String?,output:String?,hz:Int=24000):PcmDecodeResult {
  error("Fixture must explicitly arrange non-SILK fallback; never infer a real decoder success")
 }
}
''',
'Ui.kt': '''package t.mma.ui.miuix
import android.app.Activity
// Only the UI/codec boundary is doubled; all routing, settings, sender and lifetime code is production.
data class VoicePanelAudio(val playablePath:String,val sourcePath:String,val realDurationMillis:Int,val format:String,val sampleRate:Int,val sourceBytes:Long,val pcmPath:String="",val pcmSampleRate:Int=24000,val retain:()->AutoCloseable={AutoCloseable{}})
object VoiceForwardMiuixDialog{interface DialogHandle{fun close();fun isShowing():Boolean}}
object VoicePreviewPanelDialog {
 var shows=0;var closed=0;var showEnabled=true;var lastSender="";var lastActivity:Activity?=null;var throwOnShow=false
 var toggled:((Boolean)->Unit)?=null;var prepare:(()->VoicePanelAudio?)?=null
 var forward:((VoicePanelAudio)->Unit)?=null;var handle:VoiceForwardMiuixDialog.DialogHandle?=null
 fun show(activity:Activity,declaredDurationMillis:Int,sender:String,sentAtMillis:Long,takeoverEnabled:Boolean,onTakeoverChanged:(Boolean)->Unit,prepareAudio:()->VoicePanelAudio?,onDismiss:()->Unit,onForward:((VoicePanelAudio)->Unit)?=null):VoiceForwardMiuixDialog.DialogHandle {
  shows++;lastActivity=activity;lastSender=sender;toggled=onTakeoverChanged;prepare=prepareAudio;forward=onForward
  com.tencent.mm.test.MenuTrace.events+="panel-show"
  check(!throwOnShow){"fixture panel failure"}
  return object:VoiceForwardMiuixDialog.DialogHandle {
   var showing=showEnabled
   override fun close(){if(showing){showing=false;closed++;onDismiss()}}
   override fun isShowing()=showing
  }.also{handle=it}
 }
}
''',
'Forwarder.kt': '''package t.mma.hooks.items.voicepreview
class VoicePanelForwarder(logger:(String,Throwable?)->Unit):AutoCloseable {
  fun forward(activity:android.app.Activity,sourcePath:String,durationMillis:Int){check(!closed);calls+=Triple(activity,sourcePath,durationMillis)}
  fun forward(activity:android.app.Activity,audio:t.mma.ui.miuix.VoicePanelAudio)=forward(activity,audio.sourcePath,audio.realDurationMillis)
  fun forward(activity:android.app.Activity,audio:t.mma.ui.miuix.VoicePanelAudio,current:()->Boolean){if(current())forward(activity,audio)}
  fun cancelPending(){}
 override fun close(){closed=true}
 companion object{val calls=mutableListOf<Triple<android.app.Activity,String,Int>>();var closed=false}
}
''',
'SettingsProvider.kt': '''package t.mma.hooks.items.voicepreview
class VoicePreviewSettingsProvider
''',
'FloatingBoundary.kt': '''package t.mma.hooks.items.voicepreview
// This suite covers the pre-existing 8.0.78 route; the actual 8.0.80 floating
// owner/player is compiled and exercised separately by test_voice_floating_player.py.
class VoiceFloatingRuntime(context:android.content.Context,changed:(Boolean)->Unit,retired:()->Unit={}):AutoCloseable {
 fun show(activity:android.app.Activity,id:Long,declared:Int,sender:String,sentAt:Long,
   prepare:()->t.mma.ui.miuix.VoicePanelAudio?,release:()->Unit,
    forward:(android.app.Activity,t.mma.ui.miuix.VoicePanelAudio,()->Boolean)->Unit):Boolean {
   check(supported){"8078 must retain the original panel path"};shows++
   if(throwOnShow)error("fixture floating failure")
   if(!showEnabled)release()
   return showEnabled
  }
 override fun close(){}
  companion object {var supported=false;var shows=0;var showEnabled=false;var throwOnShow=false;fun supports(context:android.content.Context)=supported}
}
''',
'NativeBase.kt': '''package im
// Verified c8.smali: private native fields; inherited getMsgId/getType are stable names.
open class c8 {
 private var field_type=34;private var field_msgId=1L;private var field_imgPath=""
 private var field_isSend=0;private var field_talker="wxid_friend";private var field_content=""
 open fun getType()=field_type;fun getMsgId()=field_msgId
 fun fixtureType(v:Int){field_type=v};fun fixtureId(v:Long){field_msgId=v};fun fixturePath(v:String){field_imgPath=v}
}
''',
'NativeParent.kt': '''package dx0
open class p3:im.c8()
''',
'Native.kt': '''package com.tencent.mm.storage
class e9:dx0.p3(){override fun getType()=super.getType()}
''',
'ChatContext.kt': '''package gk5
// Verified d.smali: g() delegates l:BaseChattingUIFragment -> MMFragment.getContext().
class d(fragment:com.tencent.mm.ui.chatting.BaseChattingUIFragment){
 // Synthetic stress graph precedes l; only the g() ABI/body is projected from verified smali.
 @JvmField val c=com.tencent.mm.test.BusyGraph()
 @JvmField val l=fragment
 fun g():android.app.Activity?=l.getContext()
}
''',
'FragmentBase.kt': '''package com.tencent.mm.ui
open class MMFragment(var fixtureActivity:android.app.Activity?){fun getContext():android.app.Activity?=fixtureActivity}
''',
'Fragment.kt': '''package com.tencent.mm.ui.chatting
class BaseChattingUIFragment(a:android.app.Activity?):com.tencent.mm.ui.MMFragment(a)
''',
'Quote.kt': '''package com.tencent.mm.plugin.msgquote.model
class MsgQuoteItem
''',
'MvvmData.kt': '''package am5
class d(@JvmField val d:hn5.a)
''',
'MvvmMessage.kt': '''package hn5
class a(@JvmField val a:gk5.d,@JvmField val b:com.tencent.mm.storage.e9)
''',
'Host.kt': '''package com.tencent.mm.test
class BusyNode
class BusyGraph {val nodes=Array(96){BusyNode()}}
object MenuTrace {val events=mutableListOf<String>()}
class Item(override val itemId:Int,override val groupId:Int,val title:String):android.view.MenuItem {var icon=0;override fun setIcon(i:Int):android.view.MenuItem{icon=i;return this}}
''',
'NativeMenu.kt': '''package kj5
// Exact verified i4 signatures; bodies/counters below are synthetic instrumentation.
class i4 {
 val items=mutableListOf<com.tencent.mm.test.Item>();var cCalls=0
 fun c(g:Int,id:Int,order:Int,title:CharSequence,icon:Int):android.view.MenuItem {
  cCalls++;com.tencent.mm.test.MenuTrace.events+="menu-insert"
  return com.tencent.mm.test.Item(id,g,title.toString()).also{it.icon=icon;items+=it}
 }
 fun findItem(id:Int):android.view.MenuItem?=items.firstOrNull{it.itemId==id}
 fun removeItem(id:Int){items.removeAll{it.itemId==id}}
 fun size()=items.size;fun getItem(i:Int):android.view.MenuItem=items[i]
}
''',
'HostHolder.kt': '''package com.tencent.mm.ui.chatting.viewitems
import t.mma.hooks.core.HookRegistry
import com.tencent.mm.storage.e9
import com.tencent.mm.plugin.msgquote.model.MsgQuoteItem
// Minimal ABI/control-flow projection of verified 8.0.78 smali, not arbitrary guessed holder fields.
open class h0(@JvmField var clickArea:android.view.View)
class mq(area:android.view.View,@JvmField val d:android.view.View):h0(area)
open class ps(@JvmField val a:am5.d){var getterCalls=0;fun c():e9 {getterCalls++;return a.d.b}}
class ap(a:am5.d):ps(a)
class nq {
 companion object {
  var gates=0;var nativePlays=0;var callerBodies=0;var nativeGateResult=true
  fun gateMethod()=nq::class.java.getDeclaredMethod("g",gk5.d::class.java,e9::class.java,MsgQuoteItem::class.java)
  fun gate(ctx:gk5.d,msg:e9,quote:MsgQuoteItem?):Boolean=HookRegistry.fire(gateMethod(),null,ctx,msg,quote) as Boolean
  @JvmStatic fun g(ctx:gk5.d,msg:e9,quote:MsgQuoteItem?):Boolean {gates++;return nativeGateResult}
  @JvmStatic fun h(ctx:gk5.d,tag:ps,quote:MsgQuoteItem?){callerBodies++;if(!gate(ctx,tag.c(),quote))return;nativePlays++}
  @JvmStatic fun b(view:android.view.View,holder:mq,ctx:gk5.d,msg:e9){callerBodies++;nativePlays++}
  @JvmStatic fun e(mode:Int,ctx:gk5.d,msg:e9){callerBodies++;if(!gate(ctx,msg,null))return;nativePlays++}
  // nq.q.smali:2795 branches to 2895 on false and STILL calls x0.i at 2921.
  @JvmStatic fun q(mode:Int,ctx:gk5.d,msg:e9){callerBodies++;gate(ctx,msg,null);nativePlays++}
  @JvmStatic fun wrongReturn(mode:Int,ctx:gk5.d,msg:e9):Boolean=true
  @JvmStatic fun wrongFirst(ctx:gk5.d,mode:Int,msg:e9){}
  @JvmStatic fun wrongMessage(mode:Int,ctx:gk5.d,msg:Any){}
  @JvmStatic fun wrongQuote(ctx:gk5.d,msg:e9,quote:Any):Boolean=true
  @JvmStatic fun wrongPrimitive(ctx:Int,msg:e9,quote:MsgQuoteItem?):Boolean=true
 }
 fun instanceGate(ctx:gk5.d,msg:e9,quote:MsgQuoteItem?):Boolean=true
}
open class b0
class m0
class o0(@JvmField val b:m0,item:b0,@JvmField val a:gk5.d){
 var nativeCreates=0;var throwOnCreate=false
 fun a(menu:kj5.i4,view:android.view.View,info:android.view.ContextMenu.ContextMenuInfo?){
  check(info==null){"verified native call has nullable ContextMenuInfo"};nativeCreates++
  com.tencent.mm.test.MenuTrace.events+="native-create"
  check(!throwOnCreate){"synthetic menu create failure"}
 }
}
class r0(@JvmField val e:m0){
 @JvmField var d:ps?=null;var nativeClicks=0
 fun onMMMenuItemSelected(item:android.view.MenuItem,index:Int){
  nativeClicks++;com.tencent.mm.test.MenuTrace.events+="native-cleanup"
 }
}
class bq:b0(){companion object {
 @JvmStatic fun g0(v:android.view.View,ctx:gk5.d,msg:e9,tag:ps,quote:MsgQuoteItem?):Boolean {
  nq.callerBodies++;nq.h(ctx,tag,quote);return true
 }
 // Normal row/listener reaches the exact static ABI; no View hook is involved.
 @JvmStatic fun T(v:android.view.View,ctx:gk5.d,msg:e9,tag:ps):Boolean =
  HookRegistry.fire(bq::class.java.getDeclaredMethod("g0",android.view.View::class.java,gk5.d::class.java,e9::class.java,ps::class.java,MsgQuoteItem::class.java),null,v,ctx,msg,tag,null) as Boolean
}}
class iq:b0(){companion object {
 @JvmStatic fun g0(v:android.view.View,ctx:gk5.d,msg:e9,tag:ps,quote:MsgQuoteItem?):Boolean {
  nq.callerBodies++;nq.h(ctx,tag,quote);return true
 }
 @JvmStatic fun T(v:android.view.View,ctx:gk5.d,msg:e9,tag:ps):Boolean =
  HookRegistry.fire(iq::class.java.getDeclaredMethod("g0",android.view.View::class.java,gk5.d::class.java,e9::class.java,ps::class.java,MsgQuoteItem::class.java),null,v,ctx,msg,tag,null) as Boolean
}}

''',
'ForeignHolder.kt': '''package example.other
class ForeignGate {companion object {@JvmStatic fun g0(v:android.view.View,ctx:gk5.d,msg:com.tencent.mm.storage.e9,tag:com.tencent.mm.ui.chatting.viewitems.ps,quote:com.tencent.mm.plugin.msgquote.model.MsgQuoteItem?):Boolean {com.tencent.mm.ui.chatting.viewitems.nq.nativePlays++;return true}}}
''',
'Test.kt': '''package t.mma.hooks.items.voicepreview
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import android.view.View
import android.view.ViewGroup
import t.mma.hooks.core.HookRegistry
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.model.WeChatMessage
import t.mma.ui.miuix.VoicePreviewPanelDialog as Panel

fun main(args:Array<String>){
 val root=File(args[0]);root.mkdirs()
 check(!VoicePreviewSettings.DEFAULT_ENABLE&&!VoicePreviewSettings.DEFAULT_TAKEOVER_ENABLE)
 val formats=listOf("#!SILK_V3" to "SILK","\\u0002#!SILK_V3" to "SILK","#!AMR\\n" to "AMR","#!AMR-WB\\n" to "AMR-WB","ID3" to "MP3","RIFF0000WAVE" to "WAV")
 formats.forEachIndexed{i,p->val f=File(root,"f$i.bin");f.writeBytes(p.first.toByteArray());check(VoicePanelAudioHeaders.detect(f)==p.second){p.toString()}}
 val adts=File(root,"adts.amr");adts.writeBytes(byteArrayOf(0xff.toByte(),0xf1.toByte(),0x50,0x80.toByte()));check(VoicePanelAudioHeaders.detect(adts)=="AAC")
 val mpeg=File(root,"mpeg.bin");mpeg.writeBytes(byteArrayOf(0xff.toByte(),0xfb.toByte(),0x90.toByte(),0x64));check(VoicePanelAudioHeaders.detect(mpeg)=="MP3")
 val reserved=File(root,"reserved.bin");reserved.writeBytes(byteArrayOf(0xff.toByte(),0xeb.toByte()));check(VoicePanelAudioHeaders.detect(reserved)=="未知格式")
 val pcm=File(root,"raw.pcm");pcm.writeBytes(ByteArray(96000));val wav=File(root,"test.wav");VoicePanelAudioHeaders.writeWav(pcm,wav,24000)
 check(VoicePanelAudioHeaders.wavInfo(wav)==(2000 to 24000));check(wav.length()==96044L)
 check(VoicePanelAudioHeaders.pcmDurationMillis(96000,24000)==2000)
 val silk=File(root,"voice.amr");silk.writeText("#!SILK_V3fixture-payload")
 val audio=VoicePanelAudioInspector().prepare(silk,File(root,"inspected")){false}!!
 check(audio.format=="SILK"&&audio.realDurationMillis==2000&&audio.sampleRate==24000&&audio.pcmPath.isNotBlank())
 check(VoicePanelAudioHeaders.detect(File(audio.playablePath))=="WAV")
 val entered=CountDownLatch(1);val finish=CountDownLatch(1);val work=File(root,"work");var returned:Any?=1
 val session=VoicePanelPreparation(silk,work,{_,_->}){_,dir,cancelled->dir.mkdirs();File(dir,"before").writeText("x");entered.countDown();check(finish.await(3,TimeUnit.SECONDS));File(dir,"after").writeText("x");check(cancelled());audio}
 val writer=Thread{ returned=session.prepare() };writer.start();check(entered.await(3,TimeUnit.SECONDS));session.close();check(work.exists());finish.countDown();writer.join(3000);check(!writer.isAlive&&returned==null&&!work.exists());session.close();check(session.prepare()==null)
 var resolverCalls=0;var inspectorCalls=0
 val delayedFile=File(root,"late.amr")
 val latePreparation=VoicePanelPreparation({
  resolverCalls++
  if(resolverCalls==2)delayedFile.writeText("complete message audio")
  listOf(delayedFile)
 },File(root,"late-work"),{_,_->},1_000L){input,_,_->
  inspectorCalls++;check(input==delayedFile);audio
 }
 check(latePreparation.prepare()!=null && resolverCalls==3 && inspectorCalls==1);latePreparation.close()
 var writingCalls=0
 val writingFile=File(root,"writing.amr").apply{writeText("x")}
 val writingPreparation=VoicePanelPreparation({writingFile.appendText("x");writingCalls++;listOf(writingFile)},
  File(root,"writing-work"),{_,_->},220L){_,_,_->error("Growing input must stay outside the decoder")}
 val writingError=runCatching{writingPreparation.prepare()}.exceptionOrNull()
 check(writingCalls>=3 && writingError?.message=="语音文件仍在写入，请稍后重试");writingPreparation.close()
 val brokenPath=VoicePanelPreparation({error("/private/voice?key=secret")},File(root,"bad-path"),{_,_->},0L)
 check(runCatching{brokenPath.prepare()}.exceptionOrNull()?.message=="语音文件路径读取失败，请稍后重试");brokenPath.close()
 val brokenDecode=VoicePanelPreparation(silk,File(root,"bad-decode"),{_,_->}){_,_,_->error("/private/secret")}
 check(runCatching{brokenDecode.prepare()}.exceptionOrNull()?.message=="语音文件解码失败或格式暂不支持");brokenDecode.close()
 val cancelPreparation=VoicePanelPreparation({emptyList()},File(root,"cancel-source"),{_,_->})
 val cancelResult=java.util.concurrent.atomic.AtomicReference<Any?>()
 val cancelledThread=Thread{cancelResult.set(cancelPreparation.prepare())};cancelledThread.start()
 cancelPreparation.close();cancelledThread.join(1_000);check(!cancelledThread.isAlive&&cancelResult.get()==null)
 val interruptPreparation=VoicePanelPreparation({emptyList()},File(root,"interrupt-source"),{_,_->})
 val interruptResult=java.util.concurrent.atomic.AtomicReference<Throwable?>()
 val interruptThread=Thread{Thread.currentThread().interrupt();interruptResult.set(runCatching{interruptPreparation.prepare()}.exceptionOrNull())}
 interruptThread.start();interruptThread.join(1_000);check(!interruptThread.isAlive&&interruptResult.get() is java.io.InterruptedIOException);interruptPreparation.close()
 val staleFile=File(root,"stale.amr").apply{writeText("bad stale header")}
 val fallbackFile=File(root,"fallback.amr").apply{writeText("good actual received voice")}
 val tried=mutableListOf<File>();val fallbackWork=File(root,"fallback-work")
 val fallbackPreparation=VoicePanelPreparation({listOf(staleFile,fallbackFile)},fallbackWork,{_,_->},700L){input,dir,_->
  tried+=input;dir.mkdirs();File(dir,"partial").writeText("decoder output")
  if(input==staleFile)throw java.io.IOException("语音文件解码失败或格式暂不支持")
  check(!File(fallbackWork,"candidate_0").exists());audio
 }
 check(fallbackPreparation.prepare()!=null&&tried==listOf(staleFile,fallbackFile))
 check(staleFile.exists()&&fallbackFile.exists());fallbackPreparation.close();check(!fallbackWork.exists())
 val cancellationTries=mutableListOf<File>();val cancelFallbackWork=File(root,"cancel-fallback")
 val cancelFallback=VoicePanelPreparation({listOf(staleFile,fallbackFile)},cancelFallbackWork,{_,_->},700L){input,dir,_->
  cancellationTries+=input;dir.mkdirs();File(dir,"partial").writeText("owned")
  throw java.util.concurrent.CancellationException("cancelled")
 }
 check(runCatching{cancelFallback.prepare()}.exceptionOrNull() is java.util.concurrent.CancellationException)
 check(cancellationTries==listOf(staleFile)&&!File(cancelFallbackWork,"candidate_0").exists());cancelFallback.close()
 println("PASS production source preparation: delayed and growing input, bad-stable-first/valid-second candidate, isolated attempt cleanup, no candidate fallback on cancel, sanitized failures, close/interrupt and retained leases")

 val activity=android.app.Activity()
 val chat=gk5.d(com.tencent.mm.ui.chatting.BaseChattingUIFragment(activity))
 val message=com.tencent.mm.storage.e9().apply{fixturePath(silk.absolutePath)}
 val tag=com.tencent.mm.ui.chatting.viewitems.ap(am5.d(hn5.a(chat,message)))
 val row=ViewGroup();val area=View();val bubble=View();row.addView(area);row.addView(bubble)
 val holder=com.tencent.mm.ui.chatting.viewitems.mq(area,bubble);row.tag=holder;bubble.tag=tag
 // Historical production resolver required clicked === holder.clickArea. mq.d is the real listener target.
 fun historicalTarget(clicked:View):Any? {
  var node:View?=clicked
  repeat(16){val v=node?:return null;val value=v.tag
   if(value!=null&&value.javaClass.name.startsWith("com.tencent.mm.ui.chatting.viewitems.")){
    val a=t.mma.utils.KavaReflector.readField(value,"clickArea") as? View
    if(a!=null){if(clicked!==a)return null;return (clicked.tag as? com.tencent.mm.ui.chatting.viewitems.ps)?.c()}
   };node=v.parent
  };return null
 }
 check(bubble!==holder.clickArea&&historicalTarget(bubble)==null)
 val directMessage=t.mma.utils.KavaReflector.findDeclaredMethod(com.tencent.mm.ui.chatting.viewitems.ps::class.java,"c")!!
 check(t.mma.utils.KavaReflector.invokeOrThrow(directMessage,tag)===message&&tag.getterCalls==1)
 check(tag.a.d.a.c.nodes.size>48) // Stress-only graph, never reflected by the production menu bridge.
 check(t.mma.utils.KavaReflector.findMethodRecursive(message.javaClass,"getMsgId")!!.declaringClass.name=="im.c8")
 check(t.mma.utils.KavaReflector.readField(message,"field_type")==34)
 check(VoicePanelNativeMessages.isVoice(message)&&VoicePanelNativeMessages.id(message)==1L)
 val gate=com.tencent.mm.ui.chatting.viewitems.nq.gateMethod()
 val eEntry=com.tencent.mm.ui.chatting.viewitems.nq::class.java.getDeclaredMethod("e",Integer.TYPE,gk5.d::class.java,message.javaClass)
 val qEntry=com.tencent.mm.ui.chatting.viewitems.nq::class.java.getDeclaredMethod("q",Integer.TYPE,gk5.d::class.java,message.javaClass)
 val hEntry=com.tencent.mm.ui.chatting.viewitems.nq::class.java.getDeclaredMethod("h",gk5.d::class.java,com.tencent.mm.ui.chatting.viewitems.ps::class.java,com.tencent.mm.plugin.msgquote.model.MsgQuoteItem::class.java)
 val bEntry=com.tencent.mm.ui.chatting.viewitems.nq::class.java.getDeclaredMethod("b",View::class.java,holder.javaClass,gk5.d::class.java,message.javaClass)
 val bubbleTypes=arrayOf(View::class.java,gk5.d::class.java,message.javaClass,com.tencent.mm.ui.chatting.viewitems.ps::class.java,com.tencent.mm.plugin.msgquote.model.MsgQuoteItem::class.java)
 val receiveEntry=com.tencent.mm.ui.chatting.viewitems.bq::class.java.getDeclaredMethod("g0",*bubbleTypes)
 val sendEntry=com.tencent.mm.ui.chatting.viewitems.iq::class.java.getDeclaredMethod("g0",*bubbleTypes)
 fun entry(method:java.lang.reflect.Method,ctx:gk5.d=chat,msg:com.tencent.mm.storage.e9=message):Any?=when(method){
  gate->HookRegistry.fire(method,null,ctx,msg,null)
  hEntry->HookRegistry.fire(method,null,ctx,tag,null)
  bEntry->HookRegistry.fire(method,null,bubble,holder,ctx,msg)
  receiveEntry,sendEntry->HookRegistry.fire(method,null,bubble,ctx,msg,tag,null)
  else->HookRegistry.fire(method,null,0,ctx,msg)
 }
 fun nativePlays()=com.tencent.mm.ui.chatting.viewitems.nq.nativePlays
 fun nativeGates()=com.tencent.mm.ui.chatting.viewitems.nq.gates
 fun nativeBodies()=com.tencent.mm.ui.chatting.viewitems.nq.callerBodies
 val entries=listOf(receiveEntry,sendEntry,bEntry,eEntry,qEntry)
 // Negative control: only hook g=false. h/e stop, but the authentic q(false)->x0.i path still plays.
 val gateOnly=HookRegistry.hook(gate,object:de.robv.android.xposed.XC_MethodHook(){
  override fun beforeHookedMethod(p:MethodHookParam){p.result=false}
 })
 val negativeNative=nativePlays();entry(eEntry);entry(hEntry);check(nativePlays()==negativeNative)
 entry(qEntry);check(nativePlays()==negativeNative+1);gateOnly.unhook();check(HookRegistry.active()==0)
 println("PASS authentic MVVM mq.d != h0.clickArea regression, real KavaReflector inherited/private fields; gate-only q(false) negative control")

 var enabled=true;var accept=true;var intercepted=0;var interceptedActivity:android.app.Activity?=null
 val diagnostics=mutableListOf<String>()
 val hooks=VoicePanelMessageClicks(t.mma.hooks.core.FeatureContext(),{enabled},{a,native->check(native===message);interceptedActivity=a;intercepted++;accept},{s,_->diagnostics+=s})
 check(hooks.install());check(hooks.install());check(HookRegistry.active()==5)
 check(entries.all{HookRegistry.framework.activeFor(it)==1})
 check(HookRegistry.framework.activeFor(gate)==0)
 val nativeBefore=nativePlays();val gatesBefore=nativeGates();val bodiesBefore=nativeBodies()
 for(method in entries){val before=intercepted;val result=entry(method);check(intercepted==before+1);check(result==if(method.returnType==java.lang.Boolean.TYPE)true else null)}
 check(nativePlays()==nativeBefore&&nativeGates()==gatesBefore&&nativeBodies()==bodiesBefore)
 check(interceptedActivity===activity)
 val callerIntercepts=intercepted
 check(com.tencent.mm.ui.chatting.viewitems.bq.T(bubble,chat,message,tag))
 check(com.tencent.mm.ui.chatting.viewitems.iq.T(bubble,chat,message,tag))
 check(intercepted==callerIntercepts+2&&nativePlays()==nativeBefore)
 val foreignGate=example.other.ForeignGate::class.java.getDeclaredMethod("g0",*bubbleTypes)
 val foreignBefore=nativePlays();HookRegistry.fire(foreignGate,null,bubble,chat,message,tag,null)
 check(nativePlays()==foreignBefore+1&&intercepted==callerIntercepts+2)
 // The actual modern bridge must use args-only proceed on static entries when OFF.
 enabled=false;val offNative=nativePlays();val staticProceeds=HookRegistry.framework.argsOnlyProceeds
 for(method in entries)entry(method)
 check(nativePlays()==offNative+5&&HookRegistry.framework.argsOnlyProceeds>staticProceeds)
 enabled=true;accept=false;val declined=nativePlays();entry(qEntry);check(nativePlays()==declined+1)
 accept=true;val accepted=nativePlays();entry(qEntry);check(nativePlays()==accepted)
 message.fixtureType(1);val textNative=nativePlays();val textIntercepts=intercepted;entry(qEntry)
 check(nativePlays()==textNative+1&&intercepted==textIntercepts);message.fixtureType(34)
 message.fixtureId(0);val invalidNative=nativePlays();entry(qEntry);check(nativePlays()==invalidNative+1);message.fixtureId(1)
 // Chat Activity is authoritative; absent/foreign Activity passes through instead of opening stale global UI.
 val fallback=WeChatApis.current.activity;WeChatApis.current.activity=null
 entry(qEntry);check(interceptedActivity===activity)
 val nullChat=gk5.d(com.tencent.mm.ui.chatting.BaseChattingUIFragment(null))
 val missingNative=nativePlays();entry(qEntry,nullChat);check(nativePlays()==missingNative+1)
 WeChatApis.current.activity=fallback
 val stillMissing=nativePlays();entry(qEntry,nullChat);check(nativePlays()==stillMissing+1)
  activity.isDestroyed=true;val deadNative=nativePlays();entry(qEntry);check(nativePlays()==deadNative+1);activity.isDestroyed=false
  // 8.0.78 retains package equality even for an alias owned by the same Application.
  val legacyAlias=gk5.d(com.tencent.mm.ui.chatting.BaseChattingUIFragment(android.app.Activity(activity.application,"com.tencent.mm.clone")))
  val aliasNative=nativePlays();val aliasIntercepts=intercepted;entry(qEntry,legacyAlias)
  check(nativePlays()==aliasNative+1&&intercepted==aliasIntercepts)
  hooks.close();hooks.close();check(HookRegistry.active()==0);check(!hooks.install())
 val destroyedNative=nativePlays();entry(qEntry);check(nativePlays()==destroyedNative+1)
 println("PASS five production native entries via real modern bridge: bubble send/receive, continue bypass gate, q(false), one interception per call, static proceed, OFF/nonvoice/id/activity/foreign passthrough and destroy")

 // Exact version/descriptor mapping must fail safely outside the verified APK or when a class is missing.
 val wrongVersion=android.content.Context().apply{packageManager.info.versionName="8.0.77"}
 val rejected=VoicePanelMessageClicks(t.mma.hooks.core.FeatureContext(wrongVersion),{true},{_,_->error("unsupported version callback")},{s,_->diagnostics+=s})
 check(!rejected.install());check(HookRegistry.active()==0);rejected.close()
 val missingLoader=object:ClassLoader(chat.javaClass.classLoader){override fun loadClass(name:String):Class<*> {
  if(name=="com.tencent.mm.ui.chatting.viewitems.iq")throw ClassNotFoundException(name)
  return super.loadClass(name)
 }}
 val incomplete=VoicePanelMessageClicks(t.mma.hooks.core.FeatureContext(loader=missingLoader),{true},{_,_->true},{s,_->diagnostics+=s})
 check(!incomplete.install());incomplete.close();check(HookRegistry.active()==0)
 val retry=VoicePanelMessageClicks(t.mma.hooks.core.FeatureContext(),{true},{_,_->true},{s,_->diagnostics+=s})
 HookRegistry.failNextHook=true;check(!retry.install());check(retry.install());check(HookRegistry.active()==5);retry.close()
 check(HookRegistry.active()==0)
 android.os.Build.VERSION.SDK_INT=27
 val api27=VoicePanelMessageClicks(t.mma.hooks.core.FeatureContext(),{true},{_,_->true},{s,_->diagnostics+=s})
 check(api27.install());check(HookRegistry.active()==5);api27.close();android.os.Build.VERSION.SDK_INT=36
 println("PASS exact ABI loading with real KavaRef; API27 versionCode fallback, unsupported version/missing class rejection, partial hook retry and duplicate/destroy ownership")

 // Execute production VoicePanelMenus against exact instance ABIs, not a synthetic locator.
 val nativeOwner=com.tencent.mm.ui.chatting.viewitems.o0(com.tencent.mm.ui.chatting.viewitems.m0(),com.tencent.mm.ui.chatting.viewitems.bq(),chat)
 val nativeSelection=com.tencent.mm.ui.chatting.viewitems.r0(nativeOwner.b).apply{d=tag}
 val create=nativeOwner.javaClass.getDeclaredMethod("a",kj5.i4::class.java,View::class.java,android.view.ContextMenu.ContextMenuInfo::class.java)
 val menuClick=nativeSelection.javaClass.getDeclaredMethod("onMMMenuItemSelected",android.view.MenuItem::class.java,Integer.TYPE)
 check(!java.lang.reflect.Modifier.isStatic(create.modifiers)&&!java.lang.reflect.Modifier.isStatic(menuClick.modifiers))
 var menuCreates=0;var menuSelects=0
 val menuHooks=VoicePanelMenus(t.mma.hooks.core.FeatureContext(),{_,v,msg,a->
  check(v===bubble&&msg===message&&a===activity)
  check(com.tencent.mm.test.MenuTrace.events.last()=="native-create");menuCreates++
 },{menuSelects++},{s,_->diagnostics+=s})
 check(menuHooks.install());check(menuHooks.install());check(HookRegistry.active()==2)
 val getterBeforeMenu=tag.getterCalls;val bareMenu=kj5.i4()
 HookRegistry.fire(create,nativeOwner,bareMenu,bubble,null)
 check(menuCreates==1&&tag.getterCalls==getterBeforeMenu+1)
 val rawItem=com.tencent.mm.test.Item(77,9,"native")
 HookRegistry.fire(menuClick,nativeSelection,rawItem,0)
 check(menuSelects==1&&nativeSelection.nativeClicks==1&&HookRegistry.framework.receiverProceeds>0)
 // The bridge forwards nonvoice/zero-id too: runtime must clear stale bindings before deciding item visibility.
 message.fixtureType(1);HookRegistry.fire(create,nativeOwner,kj5.i4(),bubble,null);check(menuCreates==2);message.fixtureType(34)
 message.fixtureId(0);HookRegistry.fire(create,nativeOwner,kj5.i4(),bubble,null);check(menuCreates==3);message.fixtureId(1)
 nativeOwner.throwOnCreate=true
 check(runCatching{HookRegistry.fire(create,nativeOwner,kj5.i4(),bubble,null)}.isFailure&&menuCreates==3)
 nativeOwner.throwOnCreate=false
 menuHooks.close();menuHooks.close();check(HookRegistry.active()==0&&!menuHooks.install())
 HookRegistry.fire(create,nativeOwner,kj5.i4(),bubble,null);check(menuCreates==3)
 val menuRejected=VoicePanelMenus(t.mma.hooks.core.FeatureContext(wrongVersion),{_,_,_,_->error("version")},{error("version")},{s,_->diagnostics+=s})
 check(!menuRejected.install()&&HookRegistry.active()==0);menuRejected.close()
 val menuRetry=VoicePanelMenus(t.mma.hooks.core.FeatureContext(),{_,_,_,_->},{},{s,_->diagnostics+=s})
 HookRegistry.failNextHook=true;check(!menuRetry.install());check(HookRegistry.active()==1)
 check(menuRetry.install()&&HookRegistry.active()==2);menuRetry.close();check(HookRegistry.active()==0)
 println("PASS production menu bridge: exact instance o0.a/r0 selection, null ContextMenuInfo, direct ps.c with large chat graph, after-create order, native cleanup, invalid message, partial/duplicate install and destroy")

 // Export/save leases keep audio files alive across panel closure and are idempotent.
 val leasedWork=File(root,"leased")
 val leased=VoicePanelPreparation(silk,leasedWork,{_,_->}){_,dir,_->dir.mkdirs();File(dir,"audio").writeText("retained");audio}
 val leaseAudio=leased.prepare()!!;val first=leaseAudio.retain();val second=leaseAudio.retain()
 leased.close();check(leasedWork.exists());first.close();first.close();check(leasedWork.exists())
 val exporter=Thread{check(File(leasedWork,"candidate_0/audio").readText()=="retained");second.close()};exporter.start();exporter.join(3000)
 check(!exporter.isAlive&&!leasedWork.exists());check(runCatching{leaseAudio.retain()}.isFailure)
 println("PASS export/save leases, repeated close and final release")

 // Execute the production private runtime: defaults OFF still expose the first-use menu.
 val prefs=t.mma.preferences.HchatStorage.prefs;prefs.values.clear()
 check(!prefs.getBoolean(VoicePreviewSettings.KEY_ENABLE,false)&&!prefs.getBoolean(VoicePreviewSettings.KEY_TAKEOVER_ENABLE,false))
 val runtimeClass=Class.forName("t.mma.hooks.items.voicepreview.VoicePreviewRuntime")
 val ctor=runtimeClass.declaredConstructors.single().apply{isAccessible=true}
 val runtimeErrors=mutableListOf<Throwable>()
 val log:(String,Throwable?)->Unit={_,e->if(e!=null)runtimeErrors+=e}
 val runtime=ctor.newInstance(t.mma.hooks.core.FeatureContext(),log)
 fun invoke(name:String,vararg args:Any?):Any?=runtimeClass.declaredMethods.single{it.name==name}.apply{isAccessible=true}.invoke(runtime,*args)
 invoke("scheduleInstall");invoke("scheduleInstall")
 check(HookRegistry.active()==7)
 check(t.mma.hooks.core.DexInstallScheduler.pending.size==1) // Queue is deliberately never executed.
 check((entries+listOf(create,menuClick)).all{HookRegistry.framework.activeFor(it)==1})
 fun menu():kj5.i4 {
  val menu=kj5.i4();HookRegistry.fire(create,nativeOwner,menu,bubble,null);return menu
 }
 message.fixtureId(3)
 val contacts=WeChatApis.contactApi;contacts.names["wxid_friend"]="好友昵称"
 val initialShows=Panel.shows
 val defaultNative=nativePlays()
 entry(receiveEntry);check(Panel.shows==initialShows&&nativePlays()==defaultNative+1)
 WeChatApis.current.activity=null // Only business binding supplies the authoritative Activity.
 val staleTextItem=menu().findItem(0x48435650)!!
 message.fixtureType(1);check(menu().items.isEmpty());message.fixtureType(34)
 HookRegistry.fire(menuClick,nativeSelection,staleTextItem,0);android.view.FrameQueue.drain()
 check(Panel.shows==initialShows&&!prefs.getBoolean(VoicePreviewSettings.KEY_TAKEOVER_ENABLE,false))
 val staleZeroItem=menu().findItem(0x48435650)!!
 message.fixtureId(0);check(menu().items.isEmpty());message.fixtureId(3)
 HookRegistry.fire(menuClick,nativeSelection,staleZeroItem,0);android.view.FrameQueue.drain()
 check(Panel.shows==initialShows&&!prefs.getBoolean(VoicePreviewSettings.KEY_TAKEOVER_ENABLE,false))
 val firstMenu=menu();val menuItem=firstMenu.findItem(0x48435650)!! as com.tencent.mm.test.Item
 check(menuItem.title=="语音接管"&&menuItem.icon!=0&&firstMenu.cCalls==1)
 com.tencent.mm.test.MenuTrace.events.clear()
 val cleanupBefore=nativeSelection.nativeClicks
 HookRegistry.fire(menuClick,nativeSelection,menuItem,0)
 check(nativeSelection.nativeClicks==cleanupBefore+1) // Original body owns selection cleanup.
 check(prefs.getBoolean(VoicePreviewSettings.KEY_ENABLE,false)&&prefs.getBoolean(VoicePreviewSettings.KEY_TAKEOVER_ENABLE,false))
 check(Panel.shows==initialShows&&android.view.FrameQueue.pending.size==1)
 check(com.tencent.mm.test.MenuTrace.events==listOf("native-cleanup"))
 android.view.FrameQueue.drain()
 check(Panel.shows==initialShows+1&&Panel.lastSender=="好友昵称"&&Panel.lastActivity===activity)
 check(com.tencent.mm.test.MenuTrace.events==listOf("native-cleanup","panel-show"))
 val repeatedSelectShows=Panel.shows
 HookRegistry.fire(menuClick,nativeSelection,menuItem,0);android.view.FrameQueue.drain()
 check(Panel.shows==repeatedSelectShows&&nativeSelection.nativeClicks==cleanupBefore+2)
 check(menu().items.isEmpty())
 val runtimeNative=nativePlays()
 for(method in entries){val shows=Panel.shows;entry(method);check(Panel.shows==shows+1&&nativePlays()==runtimeNative);check(Panel.lastActivity===activity)}
 // Opted-in UI failure remains consumed at all native boundaries, not a fallback into native audio.
 Panel.showEnabled=false
 val failedNative=nativePlays()
 for(method in entries){val shows=Panel.shows;entry(method);check(Panel.shows==shows+1&&nativePlays()==failedNative)}
 Panel.showEnabled=true
 Panel.throwOnShow=true
 for(method in entries){val shows=Panel.shows;entry(method);check(Panel.shows==shows+1&&nativePlays()==failedNative)}
 Panel.throwOnShow=false
 entry(receiveEntry) // Return to a successful live panel before testing retained OFF state.
 // The same live panel supports ON->OFF->ON for several cycles, without rebuilding its handle.
 val retainedHandle=Panel.handle!!;val closesBeforeOff=Panel.closed
 val liveToggle=Panel.toggled!!
 repeat(3){
  liveToggle(false)
  check(Panel.handle===retainedHandle&&retainedHandle.isShowing()&&Panel.closed==closesBeforeOff)
  check(!prefs.getBoolean(VoicePreviewSettings.KEY_ENABLE,true)&&!prefs.getBoolean(VoicePreviewSettings.KEY_TAKEOVER_ENABLE,true))
  check(menu().findItem(0x48435650)!=null)
  val disabledShows=Panel.shows;val disabledNative=nativePlays();entry(receiveEntry)
  check(Panel.shows==disabledShows&&nativePlays()==disabledNative+1)
  liveToggle(true)
  check(prefs.getBoolean(VoicePreviewSettings.KEY_ENABLE,false)&&prefs.getBoolean(VoicePreviewSettings.KEY_TAKEOVER_ENABLE,false))
  check(menu().items.isEmpty()&&retainedHandle.isShowing()&&Panel.closed==closesBeforeOff)
 }
 liveToggle(false)
 check(menu().findItem(0x48435650)!=null)
 val offShows=Panel.shows;val runtimeOffNative=nativePlays()
 for(method in entries)entry(method)
 check(Panel.shows==offShows&&nativePlays()==runtimeOffNative+5)
 // Explicit forward still works after takeover OFF and passes original audio, never its WAV playback cache.
 val forwardedAudio=Panel.prepare!!.invoke()!!
 check(forwardedAudio.sourcePath==silk.absolutePath&&forwardedAudio.playablePath!=forwardedAudio.sourcePath)
 retainedHandle.close();check(!retainedHandle.isShowing())
 Panel.forward!!(forwardedAudio)
 check(VoicePanelForwarder.calls.single()==Triple(activity,silk.absolutePath,2000))
 val afterExitShows=Panel.shows;val afterExitNative=nativePlays();entry(receiveEntry)
 check(Panel.shows==afterExitShows&&nativePlays()==afterExitNative+1)
 // Settings change takes effect immediately; the historical master key is not an extra gate.
 prefs.values[VoicePreviewSettings.KEY_ENABLE]=false;prefs.values[VoicePreviewSettings.KEY_TAKEOVER_ENABLE]=true
 for(method in entries){val shows=Panel.shows;val native=nativePlays();entry(method);check(Panel.shows==shows+1&&nativePlays()==native)}
 prefs.values[VoicePreviewSettings.KEY_TAKEOVER_ENABLE]=false
 val toggledNative=nativePlays();entry(receiveEntry);check(nativePlays()==toggledNative+1)
 prefs.values[VoicePreviewSettings.KEY_TAKEOVER_ENABLE]=true
 // Missing audio opens the independent panel at all five boundaries; it never starts native playback.
 message.fixturePath(File(root,"missing.amr").absolutePath)
 for(method in entries){
  val shows=Panel.shows;val native=nativePlays();entry(method)
  check(Panel.shows==shows+1&&nativePlays()==native)
  val failure=runCatching{Panel.prepare!!.invoke()}.exceptionOrNull()
  check(failure is java.io.IOException && failure.message=="语音文件尚未下载完成，请稍后重试")
 }
 message.fixturePath(silk.absolutePath)
 // Missing stored path must still use this message's native imgPath, then body filename.
 val hints=WeChatMessage(3,0,34,0,0,0,"wxid_friend","file_token:1800:0:","","","",0)
 check(VoicePanelSourceNames.candidates(hints,"native_token","")==listOf("native_token","file_token"))
 check(VoicePanelSourceNames.candidates(hints,"","filename:2000:0:")==listOf("file_token","filename"))
 val xmlHint=WeChatMessage(3,0,34,0,0,0,"wxid_friend","<msg><voicemsg filename='xml_token' /></msg>","","","",0)
 check(VoicePanelSourceNames.candidates(xmlHint,"","")==listOf("xml_token"))
 val groupHint=WeChatMessage(3,0,34,0,0,0,"room@chatroom","wxid_member:\\nvoice_token:1800:0:","","","",0)
 check(VoicePanelSourceNames.candidates(groupHint,"","")==listOf("voice_token"))
 val senderOnly=WeChatMessage(3,0,34,0,0,0,"room@chatroom","wxid_member:1800:0:","","","",0)
 check(VoicePanelSourceNames.candidates(senderOnly,"","").isEmpty())
 WeChatApis.store.messages[3]=hints
 check(Panel.prepare!=null)
 entry(receiveEntry);check(Panel.prepare!!.invoke()!!.sourcePath==silk.absolutePath)
 message.fixturePath("")
 t.mma.hooks.api.core.Voice.paths["file_token"]=silk.absolutePath
 entry(receiveEntry);check(Panel.prepare!!.invoke()!!.sourcePath==silk.absolutePath)
 check("1800" !in t.mma.hooks.api.core.Voice.calls)
 t.mma.hooks.api.core.Voice.paths.clear();WeChatApis.store.messages.clear();message.fixturePath(silk.absolutePath)
 println("PASS production runtime: all seven synchronous hooks; same-message stored/native/body filename hints, trailing colon never duration; native path survives empty stored path; explicit missing stages and no native playback")

 fun model(talker:String,content:String,outgoing:Boolean=false,self:String="")=WeChatMessage(3L,0L,34,0,if(outgoing)1 else 0,0L,talker,content,silk.absolutePath,"","",0,"",self)
 val group=model("room@chatroom","wxid_member:1800:0:")
 val prefixedGroup=model("room@chatroom","wxid_member:\\nfile:1800:0:")
 val outgoingGroup=model("room@chatroom","wxid_other:1800:0:",true,"wxid_self")
 check(VoicePanelSenderNames.senderId(group,"wxid_self")=="wxid_member")
 check(VoicePanelSenderNames.senderId(prefixedGroup,"wxid_self")=="wxid_member")
 check(VoicePanelSenderNames.senderId(model("imroom@im.chatroom","wxid_member:1800:0:"),"wxid_self")=="wxid_member")
 check(VoicePanelSenderNames.senderId(model("wxid_friend","wxid_other:1800:0:"),"wxid_self")=="wxid_friend")
 check(VoicePanelSenderNames.senderId(outgoingGroup,"other")=="wxid_self")
 check(VoicePanelSenderNames.senderId(model("room@chatroom","wxid_other:1800:0:",true),"wxid_self")=="wxid_self")
 check(VoicePanelSenderNames.senderId(model("wxid_friend","wxid_other:1800:0:",true,"wxid_self"),"other")=="wxid_self")
 check(VoicePanelSenderNames.senderId(model("room@chatroom","<msg/>"),"wxid_self").isEmpty())
 val nameOrder=mutableListOf<String>()
 check(VoicePanelSenderNames.nickname("wxid_member",false,{nameOrder+="contact";"真实昵称"},{nameOrder+="room";"群昵称"},{nameOrder+="self";"自己"})=="群昵称")
 check(nameOrder==listOf("room"));nameOrder.clear()
 check(VoicePanelSenderNames.nickname("wxid_self",true,{nameOrder+="contact";"自己联系人昵称"},{nameOrder+="room";"自己的群昵称"},{nameOrder+="self";"自己的昵称"})=="自己的群昵称")
 check(nameOrder==listOf("room"));nameOrder.clear()
 check(VoicePanelSenderNames.nickname("wxid_self",true,{nameOrder+="contact";"自己联系人昵称"},{nameOrder+="room";""},{nameOrder+="self";"自己的昵称"})=="自己的昵称")
 check(nameOrder==listOf("room","self"));nameOrder.clear()
 check(VoicePanelSenderNames.nickname("wxid_self",true,{nameOrder+="contact";"自己联系人昵称"},{nameOrder+="room";""},{nameOrder+="self";""})=="自己联系人昵称")
 check(nameOrder==listOf("room","self","contact"))
 for(raw in listOf("wxid_member","wxid_stranger","other@chatroom","other@im.chatroom","wxid_member:1800:0:","")){
  check(VoicePanelSenderNames.nickname("wxid_member",false,{"微信昵称"},{raw},{"自己"})=="微信昵称")
  check(VoicePanelSenderNames.nickname("wxid_member",false,{raw},{raw},{raw})=="未知昵称")
 }
 check(VoicePanelSenderNames.nickname("wxid_member",false,{"微信昵称"},{error("room failed")},{error("incoming self must stay unused")})=="微信昵称")
 check(VoicePanelSenderNames.nickname("wxid_self",true,{"自己联系人昵称"},{error("room failed")},{error("account failed")})=="自己联系人昵称")
 check(VoicePanelSenderNames.nickname("wxid_self",true,{"wxid_self"},{"wxid_self"},{"wxid_self"})=="我")
 check(VoicePanelSenderNames.nickname("wxid_member",false,{error("contact failed")},{error("room failed")},{error("account failed")})=="未知昵称")
 check(VoicePanelSenderNames.nickname("wxid_self",true,{error("contact failed")},{error("room failed")},{error("account failed")})=="我")
 check(VoicePanelSenderNames.nickname("",false,{error("empty contact id")},{error("empty room id")},{error("incoming account")})=="未知昵称")
 println("PASS sender helper: actual group/private/outgoing identity, room before WeChat nickname, outgoing account before contact nickname, ID/content rejection and exception fallbacks")

 // Observe production panel arguments and exact (talker, sender), never aliases as identity keys.
 var senderPanelCases=0
 fun panelSender(stored:WeChatMessage,expected:String,senderId:String,roomId:String?=null){
  WeChatApis.store.messages[3L]=stored;contacts.lookups.clear();contacts.roomLookups.clear()
  val senderShows=Panel.shows;entry(receiveEntry)
  check(Panel.shows==senderShows+1);check(Panel.lastSender==expected){"label=${Panel.lastSender}, expected=$expected"}
  check(contacts.lookups.all{it==senderId}){"sender lookup leaked: ${contacts.lookups}"}
  check(contacts.lookups.none{it.contains(':')})
  check(contacts.roomLookups==if(roomId==null)emptyList<Pair<String,String>>() else listOf(roomId to senderId)){"room lookup leaked: ${contacts.roomLookups}"}
  senderPanelCases++
 }
 contacts.names["wxid_member"]="成员微信昵称";contacts.remarks["wxid_member"]="成员联系人备注"
 contacts.rooms["room@chatroom" to "wxid_member"]="成员群昵称"
 panelSender(group,"成员群昵称","wxid_member","room@chatroom")
 panelSender(prefixedGroup,"成员群昵称","wxid_member","room@chatroom")
 contacts.rooms["other@chatroom" to "wxid_member"]="另一群昵称"
 panelSender(model("other@chatroom","wxid_member:1800:0:"),"另一群昵称","wxid_member","other@chatroom")
 contacts.rooms["imroom@im.chatroom" to "wxid_member"]="企业群昵称"
 panelSender(model("imroom@im.chatroom","wxid_member:1800:0:"),"企业群昵称","wxid_member","imroom@im.chatroom")
 for(raw in listOf("","wxid_member","wxid_stranger","other@chatroom","other@im.chatroom","wxid_member:1800:0:")){
  contacts.rooms["room@chatroom" to "wxid_member"]=raw
  panelSender(group,"成员微信昵称","wxid_member","room@chatroom")
 }
 contacts.failRooms+="room@chatroom" to "wxid_member"
 panelSender(group,"成员微信昵称","wxid_member","room@chatroom")
 contacts.failContacts+="wxid_member"
 panelSender(group,"未知昵称","wxid_member","room@chatroom")
 contacts.failRooms.clear();contacts.failContacts.clear()
 contacts.names.remove("wxid_member")
 panelSender(group,"未知昵称","wxid_member","room@chatroom") // A remark alone is never a nickname.
 contacts.names["wxid_member"]="成员微信昵称"

 // Private talkers and outgoing self remain distinct from both group and content prefixes.
 contacts.rooms["wxid_friend" to "wxid_friend"]="错误的私聊群昵称"
 panelSender(model("wxid_friend","wxid_other:1800:0:"),"好友昵称","wxid_friend")
 panelSender(model("wxid_stranger","file:1800:0:"),"未知昵称","wxid_stranger")
 panelSender(model("room@chatroom","<msg/>"),"未知昵称","")
 contacts.names["wxid_self"]="自己联系人微信昵称";contacts.remarks["wxid_self"]="自己联系人备注"
 contacts.rooms["room@chatroom" to "wxid_self"]="自己的群昵称"
 val accountNameCalls=WeChatApis.accountApi.nameCalls
 panelSender(outgoingGroup,"自己的群昵称","wxid_self","room@chatroom")
 check(WeChatApis.accountApi.nameCalls==accountNameCalls&&contacts.lookups==listOf("wxid_self"))
 panelSender(model("room@chatroom","wxid_other:1800:0:",true),"自己的群昵称","wxid_self","room@chatroom")
 contacts.rooms["wxid_friend" to "wxid_self"]="错误的私聊自发群昵称"
 panelSender(model("wxid_friend","wxid_other:1800:0:",true,"wxid_self"),"自己的昵称","wxid_self")
 contacts.rooms["room@chatroom" to "wxid_self"]=""
 panelSender(outgoingGroup,"自己的昵称","wxid_self","room@chatroom")
 WeChatApis.accountApi.nickname=""
 panelSender(outgoingGroup,"自己联系人微信昵称","wxid_self","room@chatroom")
 WeChatApis.accountApi.failName=true
 panelSender(outgoingGroup,"自己联系人微信昵称","wxid_self","room@chatroom")
 contacts.failRooms+="room@chatroom" to "wxid_self";contacts.failContacts+="wxid_self"
 panelSender(outgoingGroup,"我","wxid_self","room@chatroom")
 contacts.failRooms.clear();contacts.failContacts.clear();WeChatApis.accountApi.failName=false;WeChatApis.accountApi.nickname="自己的昵称"

 // UI ellipsizing must not mutate or shorten identity data, including surrogate pairs/combining marks.
 val longNickname="群昵称😀e\\u0301汉字".repeat(160)
 contacts.rooms["room@chatroom" to "wxid_member"]=longNickname
 panelSender(group,longNickname,"wxid_member","room@chatroom")
 check(Panel.lastSender.length==longNickname.length&&Panel.lastSender.toByteArray().contentEquals(longNickname.toByteArray()))
 contacts.rooms["room@chatroom" to "wxid_member"]="";contacts.names["wxid_member"]=longNickname
 panelSender(group,longNickname,"wxid_member","room@chatroom")
 println("PASS production sender labels: $senderPanelCases panel cases, exact room/member isolation, room/self/contact order, blank/invalid/throwing fallbacks, no remarks, private no-room calls, untruncated Unicode")
 WeChatApis.store.messages.clear()
 invoke("destroy");invoke("destroy");check(HookRegistry.active()==0&&VoicePanelForwarder.closed)
 val forwardsAtDestroy=VoicePanelForwarder.calls.size;Panel.forward!!(forwardedAudio)
 check(VoicePanelForwarder.calls.size==forwardsAtDestroy)
 val afterDestroy=Panel.shows;val destroyNative=nativePlays();entry(receiveEntry);check(Panel.shows==afterDestroy&&nativePlays()==destroyNative+1)
 check(invoke("interceptNativeVoice",activity,message)==false)
 println("PASS production sender parsing: room nickname before WeChat nickname, private/self/unknown labels without raw IDs; destroy releases hooks")

 // Exercise the real Feature return value across the explicit 8080 floating
 // boundary. The complete floating account/owner state is tested separately.
 VoiceFloatingRuntime.supported=true
 val host8080=android.content.Context().apply{packageManager.info.versionName="8.0.80";packageManager.info.longVersionCode=3220}
 val runtime8080=ctor.newInstance(t.mma.hooks.core.FeatureContext(host8080),log)
 val consume8080=runtimeClass.declaredMethods.single{it.name=="interceptNativeVoice"}.apply{isAccessible=true}
 var original8080=0
 fun click8080():Boolean {
  val consumed=consume8080.invoke(runtime8080,activity,message) as Boolean
  if(!consumed)original8080++
  return consumed
 }
 prefs.values[VoicePreviewSettings.KEY_TAKEOVER_ENABLE]=true
 VoiceFloatingRuntime.showEnabled=false
 check(!click8080()&&original8080==1){"8080 rejected account/panel must preserve native click"}
 VoiceFloatingRuntime.showEnabled=true
 check(click8080()&&original8080==1)
 VoiceFloatingRuntime.throwOnShow=true
 check(!click8080()&&original8080==2){"8080 failed open must preserve native click"}
 VoiceFloatingRuntime.throwOnShow=false
 runtimeClass.declaredMethods.single{it.name=="destroy"}.apply{isAccessible=true}.invoke(runtime8080)
 VoiceFloatingRuntime.supported=false
 println("PASS production Feature: 8080 rejected/throwing panel leaves native click intact; successful open consumes; legacy 8078 failure behavior retained")
}
'''
}

with tempfile.TemporaryDirectory(prefix='.voice-panel-test-', dir=ROOT) as temp:
    target = Path(temp)
    (target / 'classes').mkdir()
    (target / 'files').mkdir()
    compile_envelope(target / 'classes')
    STUBS['Ui.kt'] = STUBS['Ui.kt'].replace('data class VoicePanelAudio(val playablePath:String,val sourcePath:String,val realDurationMillis:Int,val format:String,val sampleRate:Int,val sourceBytes:Long,val pcmPath:String="",val pcmSampleRate:Int=24000,val retain:()->AutoCloseable={AutoCloseable{}})', audio_model().split('\n', 1)[1])
    for name, text in STUBS.items():
        (target / name).write_text(text, encoding='utf-8')
    java_sources = list(target.glob('*.java')) + [MODERN / name for name in [
        'de/robv/android/xposed/XC_MethodHook.java', 't/mma/modern/ModernXposedRuntime.java']]
    subprocess.run([JAVAC, '-encoding', 'UTF-8', '-d', str(target / 'classes'), *map(str, java_sources)],
                   check=True, timeout=30)
    sources = list(target.glob('*.kt'))
    sources += [BASE / 'hooks/items/voicepreview' / name for name in [
        'VoicePreviewFeature.kt', 'VoicePreviewSettings.kt', 'VoicePanelAudioInspector.kt', 'VoicePanelMessageClicks.kt', 'VoicePanelMenus.kt', 'VoicePanelActivityIdentity.kt']]
    sources += [BASE / 'hooks/api/model' / name for name in ['WeChatMessageTypes.kt', 'WeChatMessage.kt']]
    sources += [BASE / 'utils/KavaReflector.kt']
    sources += list((BASE / 'compat/kavaref').rglob('*.kt'))
    classpath = os.pathsep.join(map(str, [target / 'classes', STDLIB, REFLECT, *KAVA]))
    subprocess.run([JAVA, '-Xmx384m', '-Djava.io.tmpdir=' + str(target / 'files'), '-cp', str(LIB / '*'),
                    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect', '-jvm-target', '17',
                    '-classpath', classpath, '-d', str(target / 'classes'), *map(str, sources)], check=True, timeout=90)
    subprocess.run([JAVA, '-Djava.io.tmpdir=' + str(target / 'files'), '-cp', classpath,
                    't.mma.hooks.items.voicepreview.TestKt', str(target / 'files')], check=True, timeout=60)
print('PASS complete production runtime/inspector/message/sender with real KavaReflector, XC_MethodHook and modern bridge')
