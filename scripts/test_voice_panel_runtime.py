"""Compile actual voice panel runtime with host doubles; execute headers, decode lifetime and click hooks.
No Gradle, JNI, device or host UI operations. Set VOICE_TEST_JAVA / VOICE_TEST_KOTLIN_LIB if needed.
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
open class Context {val cacheDir=java.io.File(System.getProperty("java.io.tmpdir"));val packageName="com.tencent.mm";val resources=android.content.res.Resources()}
interface SharedPreferences {fun getBoolean(k:String,d:Boolean):Boolean;fun edit():Editor;interface Editor {fun putBoolean(k:String,v:Boolean):Editor;fun apply()}}
class Prefs:SharedPreferences {val values=mutableMapOf<String,Boolean>();override fun getBoolean(k:String,d:Boolean)=values[k]?:d;override fun edit()=object:SharedPreferences.Editor {override fun putBoolean(k:String,v:Boolean)=apply{values[k]=v};override fun apply(){}}}
''',
'Resources.kt': '''package android.content.res
class Resources {fun getResourceEntryName(id:Int)=when(id){1->"bkg";2->"avatar";else->"other"};fun getIdentifier(n:String,t:String,p:String)=1}
''',
'Activity.kt': '''package android.app
class Activity:android.content.Context(){var isFinishing=false;var isDestroyed=false;val window=Window();class Window{var decorView:android.view.View=android.view.ViewGroup()}}
''',
'Os.kt': '''package android.os
class Looper {companion object {val main=Looper();fun getMainLooper()=main;fun myLooper()=main}}
class Handler(l:Looper) {fun post(r:Runnable):Boolean{r.run();return true};fun removeCallbacksAndMessages(x:Any?) {}}
''',
'View.kt': '''package android.view
open class View(val context:android.content.Context=android.content.Context()) {var id=NO_ID;var tag:Any?=null;var isAttachedToWindow=true;val resources get()=context.resources;val mListenerInfo=ListenerInfo();class ListenerInfo{var mOnClickListener:Any?=null};companion object{const val NO_ID=-1}}
class ViewGroup:View(){val children=mutableListOf<View>();val childCount get()=children.size;fun getChildAt(i:Int)=children[i]}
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
open class XC_MethodHook {open fun beforeHookedMethod(p:MethodHookParam){};open fun afterHookedMethod(p:MethodHookParam){};class Unhook(val method:java.lang.reflect.Method,val callback:XC_MethodHook){var active=true};class MethodHookParam(val thisObject:Any?,val args:Array<Any?>){var result:Any?="native";fun hasThrowable()=false}}
''',
'Core.kt': '''package t.mma.hooks.core
import de.robv.android.xposed.XC_MethodHook
open class BaseFeature {open fun featureId()="";open fun name()="";open fun isEnabled(c:FeatureContext)=true;open fun onFeatureInit(c:FeatureContext){};open fun onFeatureInstall(c:FeatureContext){};fun registerSettingsProvider(p:Any){};fun trackResource(f:()->Unit){};fun <T>subscribe(c:Class<T>,f:(T)->Unit){};fun logError(s:String,e:Throwable?) {}}
class FeatureContext {fun hostContext()=android.content.Context();fun hostClassLoader()=javaClass.classLoader!!;fun dexKitManager()=Manager()}
class Manager {fun <T> withCurrentBridge(f:(Bridge)->T):T?=f(Bridge())}
class Bridge {fun findMethod(f:org.luckypray.dexkit.query.FindMethod)=listOf(Data())}
class Data {fun getMethodInstance(l:ClassLoader)=com.tencent.mm.test.Adapter::class.java.getDeclaredMethod("bind",com.tencent.mm.test.Holder::class.java,Integer.TYPE)}
class Scope{fun register(f:()->Unit){}}
class PreferenceRuntimeOwner(p:android.content.SharedPreferences,k:Set<String>,enabled:()->Boolean,create:(Scope)->Unit,onError:(Throwable)->Unit) {fun start(){};fun refresh(){};fun close(){}}
object DexInstallScheduler {class Installation {fun schedule(f:()->Boolean){};fun close(){}};fun installation(k:String,n:String)=Installation();fun<T>queryDexKit(f:()->T):T=f()}
object HookRegistry {val handles=mutableListOf<XC_MethodHook.Unhook>();fun get()=this;fun hook(m:java.lang.reflect.Method,c:XC_MethodHook)=XC_MethodHook.Unhook(m,c).also{handles+=it};fun unhook(u:XC_MethodHook.Unhook){u.active=false};fun fire(m:java.lang.reflect.Method,o:Any?,vararg a:Any?):XC_MethodHook.MethodHookParam {val p=XC_MethodHook.MethodHookParam(o,arrayOf(*a));handles.filter{it.active&&it.method==m}.forEach{it.callback.beforeHookedMethod(p)};handles.filter{it.active&&it.method==m}.forEach{it.callback.afterHookedMethod(p)};return p}}
''',
'Dex.kt': '''package t.mma.dexkit
object DexMethodCache {fun prefs(c:android.content.Context,n:String)=Any();fun runtimeKey(c:android.content.Context,l:ClassLoader)="test";fun load(p:Any,k:String,l:ClassLoader,n:String):java.lang.reflect.Method?=null;fun save(p:Any,k:String,n:String,m:java.lang.reflect.Method){}}
''',
'DexQuery.kt': '''package org.luckypray.dexkit.query
class FindMethod {fun matcher(m:org.luckypray.dexkit.query.matchers.MethodMatcher){}}
''',
'DexMatcher.kt': '''package org.luckypray.dexkit.query.matchers
class MethodMatcher{fun usingStrings(s:List<String>) {}}
''',
'Reflect.kt': '''package t.mma.utils
object KavaReflector {
fun declaredFields(c:Class<*>)=c.declaredFields.toList();fun declaredMethods(c:Class<*>)=c.declaredMethods.toList();fun isStatic(f:java.lang.reflect.Field)=java.lang.reflect.Modifier.isStatic(f.modifiers)
fun accessible(m:java.lang.reflect.Method)=m.apply{isAccessible=true}
fun readField(f:java.lang.reflect.Field?,o:Any?):Any?=runCatching{f?.isAccessible=true;f?.get(o)}.getOrNull()
fun readField(o:Any,n:String):Any? {var c:Class<*>?=o.javaClass;while(c!=null){val f=c.declaredFields.firstOrNull{it.name==n};if(f!=null)return readField(f,o);c=c.superclass};return null}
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
object WeChatApis {val current=Current();fun currentActivity():Current?=current;fun messageStore():Store?=null;fun account():Account?=Account();fun contacts():Contacts?=Contacts();fun media():Media?=Media()}
class Current{val activity=android.app.Activity();fun currentActivity()=activity}
class Store{fun getMessageById(id:Long):t.mma.hooks.api.model.WeChatMessage?=null}
class Account{fun selfWxId()="self"}
class Contacts{fun getGroupMemberDisplayName(t:String,s:String)=s;fun getDisplayName(s:String)=s}
class Media{fun voices():Voice?=Voice()}
class Voice{fun resolvePath(n:Any,f:String)=f}
''',
'Model.kt': '''package t.mma.hooks.api.model
class WeChatMessage(val msgId:Long,val msgSvrId:Long,val type:Int,val status:Int,val isSend:Int,val createTime:Long,val talker:String,val content:String,val imagePath:String,val reserved:String,val translated:String,val flag:Int,val source:String,val selfWxId:String) {fun isOutgoing()=isSend==1;fun isGroupChat()=talker.endsWith("@chatroom");fun sendTalker()=talker;fun bodyContent()=content;companion object{fun xmlAttr(c:String,k:String)="";fun xmlTag(c:String,k:String)=""}}
''',
'MessageApi.kt': '''package t.mma.hooks.api.message
object SingleMessageMenuLocator {fun menuCreateMethods(c:t.mma.hooks.core.FeatureContext,l:(String,Throwable?)->Unit)=listOf(com.tencent.mm.test.MenuCallbacks::class.java.getDeclaredMethod("create",com.tencent.mm.test.Menu::class.java,android.view.View::class.java,Any::class.java));fun menuClickMethods(c:t.mma.hooks.core.FeatureContext,l:(String,Throwable?)->Unit)=listOf(com.tencent.mm.test.MenuCallbacks::class.java.getDeclaredMethod("click",android.view.MenuItem::class.java,Integer.TYPE))}
''',
'MediaApi.kt': '''package t.mma.hooks.api.media
object VoiceMessageDurationResolver{fun resolve(n:Any,f:String,id:Long,c:List<String>,d:Int)=d}
''',
'Codec.kt': '''package t.mma.media
class AudioTransformBridge {fun silkToPcm(input:String,output:String,hz:Int):Int{java.io.File(output).writeBytes(ByteArray(96000));return 0}}
''',
'Ui.kt': '''package t.mma.ui.miuix
import android.app.Activity
data class VoicePanelAudio(val playablePath:String,val sourcePath:String,val realDurationMillis:Int,val format:String,val sampleRate:Int,val sourceBytes:Long,val pcmPath:String="",val pcmSampleRate:Int=24000,val retain:()->AutoCloseable={AutoCloseable{}})
object VoiceForwardMiuixDialog{interface DialogHandle{fun close();fun isShowing():Boolean}}
object VoicePreviewPanelDialog{var shows=0;var toggled:((Boolean)->Unit)?=null;var closed=0;fun show(activity:Activity,declaredDurationMillis:Int,sender:String,sentAtMillis:Long,takeoverEnabled:Boolean,onTakeoverChanged:(Boolean)->Unit,prepareAudio:()->VoicePanelAudio?,onDismiss:()->Unit):VoiceForwardMiuixDialog.DialogHandle{shows++;toggled=onTakeoverChanged;return object:VoiceForwardMiuixDialog.DialogHandle{var showing=true;override fun close(){if(showing){showing=false;closed++;onDismiss()}};override fun isShowing()=showing}}}
''',
'SettingsProvider.kt': '''package t.mma.hooks.items.voicepreview
class VoicePreviewSettingsProvider
''',
'Native.kt': '''package com.tencent.mm.storage
class Voice(@JvmField var type:Int=34,@JvmField var msgId:Long=1,@JvmField var field_imgPath:String=""){fun getType()=type;fun getMsgId()=msgId}
''',
'Host.kt': '''package com.tencent.mm.test
class Holder(val itemView:android.view.View)
class Adapter{fun bind(h:Holder,i:Int){}}
class Click{fun onClick(v:android.view.View){}}
class MenuCallbacks {fun create(m:Menu,v:android.view.View,i:Any){};fun click(item:android.view.MenuItem,i:Int){}}
class Item(override val itemId:Int,override val groupId:Int,val title:String):android.view.MenuItem {var icon=0;override fun setIcon(i:Int):android.view.MenuItem{icon=i;return this}}
class Menu {val items=mutableListOf<Item>();fun findItem(id:Int)=items.firstOrNull{it.itemId==id};fun add(g:Int,id:Int,o:Int,t:String)=Item(id,g,t).also{items+=it};fun removeItem(id:Int){items.removeAll{it.itemId==id}};fun size()=items.size;fun getItem(i:Int)=items[i]}
''',
'Test.kt': '''package t.mma.hooks.items.voicepreview
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import t.mma.hooks.core.HookRegistry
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
 val view=android.view.View().apply{id=1;tag=com.tencent.mm.storage.Voice()};val click=com.tencent.mm.test.Click();view.mListenerInfo.mOnClickListener=click
 val avatar=android.view.View().apply{id=2;tag=com.tencent.mm.storage.Voice()};avatar.mListenerInfo.mOnClickListener=click
 val row=android.view.ViewGroup().apply{children+=view;children+=avatar};val holder=com.tencent.mm.test.Holder(row);val adapter=com.tencent.mm.test.Adapter()
 var enabled=true;var takeover=false;var local=true;var intercepted=0
 val hooks=VoicePanelMessageClicks(t.mma.hooks.core.FeatureContext(),{enabled},{_,_->if(takeover&&local){intercepted++;true}else false},{_,e->if(e!=null)throw e})
 t.mma.hooks.api.core.WeChatApis.current.activity.window.decorView=row
 check(hooks.install());val bind=adapter.javaClass.getDeclaredMethod("bind",holder.javaClass,Integer.TYPE)
 // No bind callback is fired: install must scan rows that were already visible.

 val method=click.javaClass.getDeclaredMethod("onClick",android.view.View::class.java)
 HookRegistry.fire(method,click,view);check(intercepted==0)
 takeover=true;HookRegistry.fire(method,click,view);check(intercepted==1)
 HookRegistry.fire(method,click,avatar);check(intercepted==1)
 local=false;HookRegistry.fire(method,click,view);check(intercepted==1);local=true
 view.tag=com.tencent.mm.storage.Voice(msgId=2);HookRegistry.fire(method,click,view);check(intercepted==1)
 HookRegistry.fire(bind,adapter,holder,0);HookRegistry.fire(method,click,view);check(intercepted==2)
 (view.tag as com.tencent.mm.storage.Voice).type=1;HookRegistry.fire(bind,adapter,holder,0);HookRegistry.fire(method,click,view);check(intercepted==2)
 enabled=false;HookRegistry.fire(method,click,view);check(intercepted==2);hooks.close();check(HookRegistry.handles.none{it.active});hooks.close()
 // Export/save leases keep audio files alive across panel closure and are idempotent.
 val leasedWork=File(root,"leased")
 val leased=VoicePanelPreparation(silk,leasedWork,{_,_->}){_,dir,_->dir.mkdirs();File(dir,"audio").writeText("retained");audio}
 val leaseAudio=leased.prepare()!!;val first=leaseAudio.retain();val second=leaseAudio.retain()
 leased.close();check(leasedWork.exists());first.close();first.close();check(leasedWork.exists())
 val exporter=Thread{check(File(leasedWork,"audio").readText()=="retained");second.close()};exporter.start();exporter.join(3000)
 check(!exporter.isAlive&&!leasedWork.exists());check(runCatching{leaseAudio.retain()}.isFailure)
 // Exercise the actual private runtime through native menu callbacks, not a copied state machine.
 val p=t.mma.preferences.HchatStorage.prefs
 p.values[VoicePreviewSettings.KEY_ENABLE]=true;p.values[VoicePreviewSettings.KEY_TAKEOVER_ENABLE]=false
 val runtimeClass=Class.forName("t.mma.hooks.items.voicepreview.VoicePreviewRuntime")
 val ctor=runtimeClass.declaredConstructors.single().apply{isAccessible=true}
 val log:(String,Throwable?)->Unit={_,e->if(e!=null)throw e}
 val rt=ctor.newInstance(t.mma.hooks.core.FeatureContext(),log)
 fun runtime(name:String,vararg args:Any?):Any?=runtimeClass.declaredMethods.single{it.name==name}.apply{isAccessible=true}.invoke(rt,*args)
 check(runtime("install")==true)
 val callbacks=com.tencent.mm.test.MenuCallbacks();val create=callbacks.javaClass.getDeclaredMethod("create",com.tencent.mm.test.Menu::class.java,android.view.View::class.java,Any::class.java)
 val menuClick=callbacks.javaClass.getDeclaredMethod("click",android.view.MenuItem::class.java,Integer.TYPE)
 val message=com.tencent.mm.storage.Voice(msgId=3,field_imgPath=silk.absolutePath)
 view.tag=message;val menu=com.tencent.mm.test.Menu();HookRegistry.fire(create,callbacks,menu,view,Any())
 val entry=menu.findItem(0x48435650)!!;check(entry.title=="接管语音"&&entry.icon!=0)
 val clicked=HookRegistry.fire(menuClick,callbacks,entry,0);check(clicked.result=="native")
 check(p.getBoolean(VoicePreviewSettings.KEY_TAKEOVER_ENABLE,false)&&t.mma.ui.miuix.VoicePreviewPanelDialog.shows==1)
 val hidden=com.tencent.mm.test.Menu();HookRegistry.fire(create,callbacks,hidden,view,Any());check(hidden.items.isEmpty())
 // The panel callback disables takeover immediately, while keeping the master switch enabled.
 t.mma.ui.miuix.VoicePreviewPanelDialog.toggled!!(false)
 val restored=com.tencent.mm.test.Menu();HookRegistry.fire(create,callbacks,restored,view,Any());check(restored.findItem(0x48435650)!=null)
 p.values[VoicePreviewSettings.KEY_TAKEOVER_ENABLE]=true
 val shows=t.mma.ui.miuix.VoicePreviewPanelDialog.shows
 val success=HookRegistry.fire(method,click,view);check(success.result==null&&t.mma.ui.miuix.VoicePreviewPanelDialog.shows==shows+1)
 message.field_imgPath=File(root,"missing.amr").absolutePath
 check(HookRegistry.fire(method,click,view).result=="native")
 p.values[VoicePreviewSettings.KEY_TAKEOVER_ENABLE]=false;check(HookRegistry.fire(method,click,view).result=="native")
 p.values[VoicePreviewSettings.KEY_ENABLE]=false;check(runtime("interceptVoiceClick",view,message)==false)
 runtime("destroy");runtime("destroy");check(HookRegistry.handles.none{it.active})
 println("PASS actual runtime menu icon/title; persistent takeover; hidden/restored menu; native menu cleanup; bubble-only interception; missing-file passthrough; duplicate destroy; export leases and final release")
 println("PASS headers SILK/AMR/MP3/WAV; PCM real duration+WAV; source format; close during decode; no late files; exact bubble hooks; avatar/native missing-file passthrough; immediate takeover; stale tag/rebind; released hooks")
}
'''
}

with tempfile.TemporaryDirectory(prefix='.voice-panel-test-', dir=ROOT) as temp:
    target = Path(temp)
    (target / 'classes').mkdir()
    for name, text in STUBS.items():
        (target / name).write_text(text, encoding='utf-8')
    sources = list(target.glob('*.kt'))
    sources += [BASE / 'hooks/items/voicepreview' / name for name in [
        'VoicePreviewFeature.kt', 'VoicePreviewSettings.kt', 'VoicePanelAudioInspector.kt', 'VoicePanelMessageClicks.kt']]
    sources += [BASE / 'hooks/api/model/WeChatMessageTypes.kt']
    subprocess.run([JAVA, '-Xmx384m', '-cp', str(LIB / '*'),
                    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                    '-classpath', str(STDLIB), '-d', str(target / 'classes'), *map(str, sources)], check=True, timeout=90)
    subprocess.run([JAVA, '-cp', os.pathsep.join([str(target / 'classes'), str(STDLIB)]),
                    't.mma.hooks.items.voicepreview.TestKt', str(target / 'files')], check=True, timeout=20)
print('PASS complete production runtime/inspector/message-click directional compilation with host doubles')
