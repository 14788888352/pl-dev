"""Compile production voice-panel runtime and exercise click dispatch with host doubles.
No Gradle, JNI, device or host UI operations. The Xposed double executes the original
method only when before-hook setResult has not requested an early return.
Set VOICE_TEST_JAVA / VOICE_TEST_KOTLIN_LIB if needed; all output stays under the repo.
"""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
TOOLCHAIN = ROOT.parents[1] / '.toolchain'
JAVA = os.environ.get('VOICE_TEST_JAVA') or shutil.which('java') or str(TOOLCHAIN / 'jdk-21.0.13+9/bin/java.exe')
LIB = Path(os.environ['VOICE_TEST_KOTLIN_LIB']) if os.environ.get('VOICE_TEST_KOTLIN_LIB') else next((TOOLCHAIN / 'gradle-home/wrapper/dists/gradle').glob('*/gradle-*/lib'))
STDLIB = next(LIB.glob('kotlin-stdlib-*.jar'))
BASE = ROOT / 'app/src/main/java/t/mma'
STUBS = {
'Android.kt': '''package android.content
open class Context(val packageName:String="com.tencent.mm") {
 val cacheDir=java.io.File(System.getProperty("java.io.tmpdir"));val resources=android.content.res.Resources()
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
'Resources.kt': '''package android.content.res
class Resources {
 fun getResourceEntryName(id:Int):String=error("Click targeting must not inspect drawable/resource ids")
 fun getIdentifier(n:String,t:String,p:String)=1
}
''',
'Activity.kt': '''package android.app
class Activity:android.content.Context(){var isFinishing=false;var isDestroyed=false;val window=Window();class Window{var decorView:android.view.View=android.view.ViewGroup()}}
''',
'Os.kt': '''package android.os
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
 companion object {const val NO_ID=-1}
}
class ViewGroup:View(){val children=mutableListOf<View>();val childCount get()=children.size;fun getChildAt(i:Int)=children[i];fun addView(v:View){children+=v;v.parent=this}}
interface MenuItem {val itemId:Int;val groupId:Int;fun setIcon(i:Int):MenuItem}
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
'X.kt': '''package de.robv.android.xposed
open class XC_MethodHook {
 open fun beforeHookedMethod(p:MethodHookParam){};open fun afterHookedMethod(p:MethodHookParam){}
 class Unhook(val method:java.lang.reflect.Method,val callback:XC_MethodHook){var active=true}
 class MethodHookParam(val thisObject:Any?,val args:Array<Any?>){
  var returnEarly=false;private set
  var result:Any?=null
   set(value){field=value;returnEarly=true}
  fun recordOriginal(value:Any?){result=value;returnEarly=false}
  fun hasThrowable()=false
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
class FeatureContext(private val host:android.content.Context=android.content.Context()) {fun hostContext()=host;fun hostClassLoader()=javaClass.classLoader!!}
object DexInstallScheduler {
 class Installation {var closed=false;fun schedule(f:()->Boolean){if(!closed)f()};fun close(){closed=true}}
 fun installation(k:String,n:String)=Installation()
}
object HookRegistry {
 val handles=mutableListOf<XC_MethodHook.Unhook>();fun get()=this
 fun hook(m:java.lang.reflect.Method,c:XC_MethodHook)=XC_MethodHook.Unhook(m,c).also{handles+=it}
 fun unhook(u:XC_MethodHook.Unhook){u.active=false}
 fun fire(m:java.lang.reflect.Method,o:Any?,vararg a:Any?):XC_MethodHook.MethodHookParam {
  val p=XC_MethodHook.MethodHookParam(o,arrayOf(*a))
  val entered=mutableListOf<XC_MethodHook.Unhook>()
  for(h in handles.filter{it.active&&it.method==m}){
   entered+=h;h.callback.beforeHookedMethod(p);if(p.returnEarly)break
  }
  if(!p.returnEarly){m.isAccessible=true;p.recordOriginal(m.invoke(o,*p.args))}
  entered.asReversed().forEach{it.callback.afterHookedMethod(p)}
  return p
 }
}
''',
'Reflect.kt': '''package t.mma.utils
object KavaReflector {
 var hiddenViewReads=0
 fun declaredFields(c:Class<*>)=c.declaredFields.toList();fun declaredMethods(c:Class<*>)=c.declaredMethods.toList()
 fun isStatic(f:java.lang.reflect.Field)=java.lang.reflect.Modifier.isStatic(f.modifiers)
 fun accessible(m:java.lang.reflect.Method)=m.apply{isAccessible=true}
 fun findMethodRecursive(type:Class<*>,name:String,vararg args:Class<*>):java.lang.reflect.Method? {
  var c:Class<*>?=type
  while(c!=null){val m=runCatching{c!!.getDeclaredMethod(name,*args)}.getOrNull();if(m!=null)return accessible(m);c=c.superclass}
  return null
 }
 fun readField(f:java.lang.reflect.Field?,o:Any?):Any?=runCatching{f?.isAccessible=true;f?.get(o)}.getOrNull()
 fun readField(o:Any,n:String):Any? {
  if(n=="mListenerInfo"||n=="mOnClickListener"){hiddenViewReads++;error("Hidden View listener reflection is unavailable")}
  var c:Class<*>?=o.javaClass
  while(c!=null){val f=c.declaredFields.firstOrNull{it.name==n};if(f!=null)return readField(f,o);c=c.superclass};return null
 }
 fun invokeMethod(o:Any,n:String,vararg a:Any?):Any?=runCatching{val m=o.javaClass.methods.firstOrNull{it.name==n&&it.parameterTypes.size==a.size}?:return null;m.isAccessible=true;m.invoke(o,*a)}.getOrNull()
 fun invokeSuccessfully(m:java.lang.reflect.Method?,o:Any,vararg a:Any?):Boolean=runCatching{m?:return false;m.isAccessible=true;m.invoke(o,*a);true}.getOrDefault(false)
}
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
class Current{val activity=android.app.Activity();fun currentActivity()=activity}
class Store {val messages=mutableMapOf<Long,t.mma.hooks.api.model.WeChatMessage>();fun getMessageById(id:Long)=messages[id]}
class Account {var nickname="自己的昵称";fun selfWxId()="wxid_self";fun selfName()=nickname}
data class Contact(val nickname:String)
class Contacts {
 val names=mutableMapOf<String,String>();val rooms=mutableMapOf<Pair<String,String>,String>();val lookups=mutableListOf<String>()
 fun getContact(s:String):Contact? {lookups+=s;return names[s]?.let(::Contact)}
 fun getGroupMemberRoomDisplayName(t:String,s:String):String {lookups+=s;return rooms[t to s].orEmpty()}
}
class Media{fun voices():Voice?=Voice()}
class Voice{fun resolvePath(n:Any,f:String)=f}
''',
'MessageApi.kt': '''package t.mma.hooks.api.message
object SingleMessageMenuLocator {
 fun menuCreateMethods(c:t.mma.hooks.core.FeatureContext,l:(String,Throwable?)->Unit)=listOf(com.tencent.mm.test.MenuCallbacks::class.java.getDeclaredMethod("create",com.tencent.mm.test.Menu::class.java,android.view.View::class.java,Any::class.java))
 fun menuClickMethods(c:t.mma.hooks.core.FeatureContext,l:(String,Throwable?)->Unit)=listOf(com.tencent.mm.test.MenuCallbacks::class.java.getDeclaredMethod("click",android.view.MenuItem::class.java,Integer.TYPE))
}
''',
'MediaApi.kt': '''package t.mma.hooks.api.media
object VoiceMessageDurationResolver{fun resolve(n:Any,f:String,id:Long,c:List<String>,d:Int)=d}
''',
'Codec.kt': '''package t.mma.media
class AudioTransformBridge {fun silkToPcm(input:String,output:String,hz:Int):Int{java.io.File(output).writeBytes(ByteArray(96000));return 0}}
''',
'Ui.kt': '''package t.mma.ui.miuix
import android.app.Activity
// Only the UI/codec boundary is doubled; all routing, settings, sender and lifetime code is production.
data class VoicePanelAudio(val playablePath:String,val sourcePath:String,val realDurationMillis:Int,val format:String,val sampleRate:Int,val sourceBytes:Long,val pcmPath:String="",val pcmSampleRate:Int=24000,val retain:()->AutoCloseable={AutoCloseable{}})
object VoiceForwardMiuixDialog{interface DialogHandle{fun close();fun isShowing():Boolean}}
object VoicePreviewPanelDialog {
 var shows=0;var closed=0;var showEnabled=true;var lastSender=""
 var toggled:((Boolean)->Unit)?=null;var prepare:(()->VoicePanelAudio?)?=null
 fun show(activity:Activity,declaredDurationMillis:Int,sender:String,sentAtMillis:Long,takeoverEnabled:Boolean,onTakeoverChanged:(Boolean)->Unit,prepareAudio:()->VoicePanelAudio?,onDismiss:()->Unit):VoiceForwardMiuixDialog.DialogHandle {
  shows++;lastSender=sender;toggled=onTakeoverChanged;prepare=prepareAudio
  return object:VoiceForwardMiuixDialog.DialogHandle {
   var showing=showEnabled
   override fun close(){if(showing){showing=false;closed++;onDismiss()}}
   override fun isShowing()=showing
  }
 }
}
''',
'SettingsProvider.kt': '''package t.mma.hooks.items.voicepreview
class VoicePreviewSettingsProvider
''',
'Native.kt': '''package com.tencent.mm.storage
class Voice(@JvmField var type:Int=34,@JvmField var msgId:Long=1,@JvmField var field_imgPath:String="") {
 @JvmField var field_isSend=0;@JvmField var field_talker="wxid_friend";@JvmField var field_content=""
 fun getType()=type;fun getMsgId()=msgId
}
''',
'Host.kt': '''package com.tencent.mm.test
class Data(@JvmField var message:Any)
class MenuCallbacks {
 var nativeClicks=0
 fun create(m:Menu,v:android.view.View,i:Any){}
 fun click(item:android.view.MenuItem,i:Int){nativeClicks++}
}
class Item(override val itemId:Int,override val groupId:Int,val title:String):android.view.MenuItem {var icon=0;override fun setIcon(i:Int):android.view.MenuItem{icon=i;return this}}
class Menu {val items=mutableListOf<Item>();fun findItem(id:Int)=items.firstOrNull{it.itemId==id};fun add(g:Int,id:Int,o:Int,t:String)=Item(id,g,t).also{items+=it};fun removeItem(id:Int){items.removeAll{it.itemId==id}};fun size()=items.size;fun getItem(i:Int)=items[i]}
''',
'HostHolder.kt': '''package com.tencent.mm.ui.chatting.viewitems
open class BaseViewHolder(@JvmField var clickArea:android.view.View,@JvmField var message:Any)
class VoiceHolder(area:android.view.View,message:Any):BaseViewHolder(area,message)
class MainContainerHolder(private val area:android.view.View,@JvmField var message:Any){fun getMainContainerView()=area}
''',
'ForeignHolder.kt': '''package example.other
class Holder(@JvmField val clickArea:android.view.View,@JvmField val message:Any)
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
 val silk=File(root,"voice.amr");silk.writeText("#!SILK_V3")
 val audio=VoicePanelAudioInspector().prepare(silk,File(root,"inspected")){false}!!
 check(audio.format=="SILK"&&audio.realDurationMillis==2000&&audio.sampleRate==24000&&audio.pcmPath.isNotBlank())
 check(VoicePanelAudioHeaders.detect(File(audio.playablePath))=="WAV")
 val entered=CountDownLatch(1);val finish=CountDownLatch(1);val work=File(root,"work");var returned:Any?=1
 val session=VoicePanelPreparation(silk,work,{_,_->}){_,dir,cancelled->dir.mkdirs();File(dir,"before").writeText("x");entered.countDown();check(finish.await(3,TimeUnit.SECONDS));File(dir,"after").writeText("x");check(cancelled());audio}
 val writer=Thread{ returned=session.prepare() };writer.start();check(entered.await(3,TimeUnit.SECONDS));session.close();check(work.exists());finish.countDown();writer.join(3000);check(!writer.isAlive&&returned==null&&!work.exists());session.close();check(session.prepare()==null)
 println("PASS production headers, PCM/WAV duration, decode-close race and no late files")

 // No resource ID and no clicked tag: the real click target is held by an ancestor native holder.
 val row=ViewGroup();val area=ViewGroup();val avatar=View();val transcript=View();val independentChild=View()
 row.addView(area);row.addView(avatar);row.addView(transcript);area.addView(independentChild)
 val message=com.tencent.mm.storage.Voice(field_imgPath=silk.absolutePath)
 val holder=com.tencent.mm.ui.chatting.viewitems.VoiceHolder(area,message);row.tag=holder
 check(area.id==View.NO_ID&&area.tag==null)
 val perform=View::class.java.getDeclaredMethod("performClick")
 val call=View::class.java.getDeclaredMethod("callOnClick")
 val entries=listOf(perform,call)
 var enabled=true;var accept=true;var intercepted=0
 val hooks=VoicePanelMessageClicks(t.mma.hooks.core.FeatureContext(),{enabled},{_,native->check(native===message);intercepted++;accept},{_,e->if(e!=null)throw e})
 check(hooks.install());check(hooks.install());check(HookRegistry.handles.count{it.active}==2)
 // setResult(true) suppresses the original boolean method, even before any native listener exists.
 for(entry in entries){val p=HookRegistry.fire(entry,area);check(p.result==true&&p.returnEarly);check(area.nativeDispatches==0)}
 check(intercepted==2)
 // Late installation and replacement never need a bind callback or hidden ListenerInfo reads.
 var firstNative=0;var secondNative=0
 area.setOnClickListener{firstNative++}
 for(entry in entries){check(HookRegistry.fire(entry,area).result==true)}
 area.setOnClickListener{secondNative++}
 for(entry in entries){check(HookRegistry.fire(entry,area).result==true)}
 check(firstNative==0&&secondNative==0&&area.nativeDispatches==0)
 // Siblings and independently clickable descendants share the voice tag, but are not the clickArea.
 for(v in listOf(avatar,transcript,independentChild)){
  v.tag=com.tencent.mm.test.Data(message);var own=0;v.setOnClickListener{own++}
  val before=intercepted
  for(entry in entries){check(HookRegistry.fire(entry,v).result==true)}
  check(intercepted==before&&v.nativeDispatches==2&&own==2)
 }
 val bareVoice=View().apply{tag=message}
 val foreign=View(android.content.Context("example.other"));val foreignRow=ViewGroup()
 foreignRow.addView(foreign);foreignRow.tag=example.other.Holder(foreign,message)
 val foreignWithNativeHolder=View(android.content.Context("example.other"));val foreignNativeRow=ViewGroup()
 foreignNativeRow.addView(foreignWithNativeHolder)
 foreignNativeRow.tag=com.tencent.mm.ui.chatting.viewitems.VoiceHolder(foreignWithNativeHolder,message)
 val localWithForeignHolder=View();val localForeignRow=ViewGroup()
 localForeignRow.addView(localWithForeignHolder);localForeignRow.tag=example.other.Holder(localWithForeignHolder,message)
 for(v in listOf(bareVoice,foreign,foreignWithNativeHolder,localWithForeignHolder)){
  val before=intercepted
  for(entry in entries){check(HookRegistry.fire(entry,v).result==false)}
  check(intercepted==before&&v.nativeDispatches==2)
 }
 // Real data tags wrap the message; the current tag and holder are read on every execution.
 area.tag=com.tencent.mm.test.Data(com.tencent.mm.test.Data(message))
 check(HookRegistry.fire(perform,area).returnEarly)
 area.tag=null;message.type=1
 val beforeText=intercepted;check(!HookRegistry.fire(call,area).returnEarly);check(intercepted==beforeText&&secondNative==1)
 message.type=34;area.isAttachedToWindow=false
 check(!HookRegistry.fire(perform,area).returnEarly);check(secondNative==2);area.isAttachedToWindow=true
 enabled=false
 check(!HookRegistry.fire(perform,area).returnEarly);check(secondNative==3)
 enabled=true;accept=false
 check(!HookRegistry.fire(call,area).returnEarly);check(secondNative==4)
 accept=true;check(HookRegistry.fire(call,area).returnEarly);check(secondNative==4)
 val replacement=View();row.addView(replacement);holder.clickArea=replacement
 check(!HookRegistry.fire(perform,area).returnEarly);check(secondNative==5)
 check(HookRegistry.fire(perform,replacement).returnEarly)
 holder.clickArea=area
 hooks.close();hooks.close();check(HookRegistry.handles.none{it.active})
 check(!HookRegistry.fire(perform,area).returnEarly&&secondNative==6)
 check(t.mma.utils.KavaReflector.hiddenViewReads==0)
 // Package scope follows the runtime host, so an actual clone package remains supported.
 val cloneContext=android.content.Context("com.tencent.mm.clone");val clone=View(cloneContext);val cloneRow=ViewGroup()
 cloneRow.addView(clone);cloneRow.tag=com.tencent.mm.ui.chatting.viewitems.VoiceHolder(clone,message)
 var cloneIntercepts=0
 val cloneHooks=VoicePanelMessageClicks(t.mma.hooks.core.FeatureContext(cloneContext),{true},{_,_->cloneIntercepts++;true},{_,e->if(e!=null)throw e})
 check(cloneHooks.install())
 for(entry in entries){check(HookRegistry.fire(entry,clone).returnEarly)}
 check(cloneIntercepts==2&&clone.nativeDispatches==0)
 cloneHooks.close();check(HookRegistry.handles.none{it.active})
 println("PASS actual boolean dispatch skips native listeners; no ids/ListenerInfo/bind dependency; late/replaced listeners; exact clickArea scope; avatar/transcript/child/foreign passthrough; clone package scope")

 // Export/save leases keep audio files alive across panel closure and are idempotent.
 val leasedWork=File(root,"leased")
 val leased=VoicePanelPreparation(silk,leasedWork,{_,_->}){_,dir,_->dir.mkdirs();File(dir,"audio").writeText("retained");audio}
 val leaseAudio=leased.prepare()!!;val first=leaseAudio.retain();val second=leaseAudio.retain()
 leased.close();check(leasedWork.exists());first.close();first.close();check(leasedWork.exists())
 val exporter=Thread{check(File(leasedWork,"audio").readText()=="retained");second.close()};exporter.start();exporter.join(3000)
 check(!exporter.isAlive&&!leasedWork.exists());check(runCatching{leaseAudio.retain()}.isFailure)
 println("PASS export/save leases, repeated close and final release")

 // Execute the production private runtime: defaults OFF still expose the first-use menu.
 val prefs=t.mma.preferences.HchatStorage.prefs;prefs.values.clear()
 check(!prefs.getBoolean(VoicePreviewSettings.KEY_ENABLE,false)&&!prefs.getBoolean(VoicePreviewSettings.KEY_TAKEOVER_ENABLE,false))
 val runtimeClass=Class.forName("t.mma.hooks.items.voicepreview.VoicePreviewRuntime")
 val ctor=runtimeClass.declaredConstructors.single().apply{isAccessible=true}
 val log:(String,Throwable?)->Unit={_,e->if(e!=null)throw e}
 val runtime=ctor.newInstance(t.mma.hooks.core.FeatureContext(),log)
 fun invoke(name:String,vararg args:Any?):Any?=runtimeClass.declaredMethods.single{it.name==name}.apply{isAccessible=true}.invoke(runtime,*args)
 check(invoke("install")==true);check(invoke("install")==true)
 check(HookRegistry.handles.count{it.active}==4)
 val callbacks=com.tencent.mm.test.MenuCallbacks()
 val create=callbacks.javaClass.getDeclaredMethod("create",com.tencent.mm.test.Menu::class.java,View::class.java,Any::class.java)
 val menuClick=callbacks.javaClass.getDeclaredMethod("click",android.view.MenuItem::class.java,Integer.TYPE)
 fun menu():com.tencent.mm.test.Menu {
  val menu=com.tencent.mm.test.Menu();HookRegistry.fire(create,callbacks,menu,area,Any());return menu
 }
 message.msgId=3;area.tag=com.tencent.mm.test.Data(message)
 val contacts=WeChatApis.contactApi;contacts.names["wxid_friend"]="好友昵称"
 val initialShows=Panel.shows
 val defaultNative=secondNative
 check(!HookRegistry.fire(perform,area).returnEarly&&Panel.shows==initialShows&&secondNative==defaultNative+1)
 val entry=menu().findItem(0x48435650)!!;check(entry.title=="接管语音"&&entry.icon!=0)
 val menuResult=HookRegistry.fire(menuClick,callbacks,entry,0)
 check(!menuResult.returnEarly&&callbacks.nativeClicks==1) // The original callback clears native selection.
 check(prefs.getBoolean(VoicePreviewSettings.KEY_ENABLE,false)&&prefs.getBoolean(VoicePreviewSettings.KEY_TAKEOVER_ENABLE,false))
 check(Panel.shows==initialShows+1&&Panel.lastSender=="好友昵称")
 check(menu().items.isEmpty())
 val nativeBefore=secondNative
 for(method in entries){val shows=Panel.shows;check(HookRegistry.fire(method,area).result==true);check(Panel.shows==shows+1&&secondNative==nativeBefore)}
 // Once opted in, even a failed UI open must keep both native dispatch entries blocked.
 Panel.showEnabled=false
 val failedNative=secondNative;val failedDispatches=area.nativeDispatches
 for(method in entries){
  val shows=Panel.shows;val failed=HookRegistry.fire(method,area)
  check(failed.result==true&&failed.returnEarly&&Panel.shows==shows+1)
 }
 check(secondNative-failedNative==0&&area.nativeDispatches-failedDispatches==0)
 Panel.showEnabled=true
 // The panel can turn OFF; its stale ON callback cannot re-enable takeover.
 Panel.toggled!!(false)
 check(!prefs.getBoolean(VoicePreviewSettings.KEY_ENABLE,true)&&!prefs.getBoolean(VoicePreviewSettings.KEY_TAKEOVER_ENABLE,true))
 Panel.toggled!!(true);check(!prefs.getBoolean(VoicePreviewSettings.KEY_TAKEOVER_ENABLE,true))
 check(menu().findItem(0x48435650)!=null)
 val offShows=Panel.shows;val offNative=secondNative
 for(method in entries){check(!HookRegistry.fire(method,area).returnEarly)}
 check(Panel.shows==offShows&&secondNative==offNative+2)
 // Settings change takes effect immediately; the historical master key is not an extra gate.
 prefs.values[VoicePreviewSettings.KEY_ENABLE]=false;prefs.values[VoicePreviewSettings.KEY_TAKEOVER_ENABLE]=true
 for(method in entries){val shows=Panel.shows;check(HookRegistry.fire(method,area).returnEarly&&Panel.shows==shows+1)}
 prefs.values[VoicePreviewSettings.KEY_TAKEOVER_ENABLE]=false
 check(!HookRegistry.fire(perform,area).returnEarly)
 prefs.values[VoicePreviewSettings.KEY_TAKEOVER_ENABLE]=true
 // Missing audio still opens the independent panel; preparation reports missing data without native playback.
 message.field_imgPath=File(root,"missing.amr").absolutePath
 for(method in entries){
  val shows=Panel.shows;val native=secondNative
  check(HookRegistry.fire(method,area).returnEarly&&Panel.shows==shows+1&&secondNative==native)
  check(Panel.prepare!!.invoke()==null)
 }
 message.field_imgPath=silk.absolutePath
 println("PASS production runtime first-use menu at both defaults OFF; native menu cleanup; persisted dual keys; immediate settings; panel OFF-only callback; both click entries; missing-file panel without native playback")

 fun model(talker:String,content:String,outgoing:Boolean=false,self:String="")=WeChatMessage(3L,0L,34,0,if(outgoing)1 else 0,0L,talker,content,silk.absolutePath,"","",0,"",self)
 val group=model("room@chatroom","wxid_member:1800:0:")
 check(VoicePanelSenderNames.senderId(group,"wxid_self")=="wxid_member")
 check(VoicePanelSenderNames.senderId(model("room@chatroom","wxid_member:\\nfile:1800:0:"),"wxid_self")=="wxid_member")
 check(VoicePanelSenderNames.senderId(model("wxid_friend","file:1800:0:"),"wxid_self")=="wxid_friend")
 check(VoicePanelSenderNames.senderId(model("room@chatroom","file:1800:0:",true,"wxid_self"),"other")=="wxid_self")
 check(VoicePanelSenderNames.nickname("wxid_member",false,{"真实昵称"},{"群备注"},{"自己"})=="真实昵称")
 check(VoicePanelSenderNames.nickname("wxid_member",false,{"wxid_member"},{"群昵称"},{"自己"})=="群昵称")
 for(raw in listOf("wxid_stranger","other@chatroom","wxid_member:1800:0:","")){
  check(VoicePanelSenderNames.nickname("wxid_stranger",false,{raw},{raw},{raw})=="未知昵称")
 }
 check(VoicePanelSenderNames.nickname("wxid_self",true,{"联系人名"},{"群名"},{"自己的昵称"})=="自己的昵称")
 check(VoicePanelSenderNames.nickname("wxid_self",true,{"wxid_self"},{"wxid_self"},{"wxid_self"})=="我")
 // Observe the label actually passed to the production panel, not only the helper return value.
 contacts.names["wxid_member"]="成员昵称";contacts.rooms["room@chatroom" to "wxid_member"]="群备注"
 for((stored,expected) in listOf(group to "成员昵称",model("wxid_friend","file:1800:0:") to "好友昵称",model("room@chatroom","file:1800:0:",true,"wxid_self") to "自己的昵称",model("wxid_stranger","file:1800:0:") to "未知昵称")){
  WeChatApis.store.messages[3L]=stored
  check(HookRegistry.fire(perform,area).returnEarly);check(Panel.lastSender==expected){"label=${Panel.lastSender}, expected=$expected"}
 }
 check(contacts.lookups.none{it.contains(':')})
 WeChatApis.store.messages.clear()
 invoke("destroy");invoke("destroy");check(HookRegistry.handles.none{it.active})
 val afterDestroy=Panel.shows;check(!HookRegistry.fire(perform,area).returnEarly&&Panel.shows==afterDestroy)
 check(invoke("interceptVoiceClick",area,message)==false)
 check(t.mma.utils.KavaReflector.hiddenViewReads==0)
 println("PASS production sender parsing: group colon content, contact.nickname before room alias, private/self/unknown labels without raw IDs; destroy releases hooks")
}
'''
}

with tempfile.TemporaryDirectory(prefix='.voice-panel-test-', dir=ROOT) as temp:
    target = Path(temp)
    (target / 'classes').mkdir()
    (target / 'files').mkdir()
    for name, text in STUBS.items():
        (target / name).write_text(text, encoding='utf-8')
    sources = list(target.glob('*.kt'))
    sources += [BASE / 'hooks/items/voicepreview' / name for name in [
        'VoicePreviewFeature.kt', 'VoicePreviewSettings.kt', 'VoicePanelAudioInspector.kt', 'VoicePanelMessageClicks.kt']]
    sources += [BASE / 'hooks/api/model' / name for name in ['WeChatMessageTypes.kt', 'WeChatMessage.kt']]
    subprocess.run([JAVA, '-Xmx384m', '-Djava.io.tmpdir=' + str(target / 'files'), '-cp', str(LIB / '*'),
                    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                    '-classpath', str(STDLIB), '-d', str(target / 'classes'), *map(str, sources)], check=True, timeout=90)
    subprocess.run([JAVA, '-Djava.io.tmpdir=' + str(target / 'files'), '-cp', os.pathsep.join([str(target / 'classes'), str(STDLIB)]),
                    't.mma.hooks.items.voicepreview.TestKt', str(target / 'files')], check=True, timeout=20)
print('PASS complete production runtime/inspector/message-click/sender model compilation and execution with host doubles')
