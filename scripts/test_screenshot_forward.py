#!/usr/bin/env python3
"""Execute unchanged screenshot shortcut owners with explicit JVM host/service doubles.
No Gradle, network or device operations. Real production modern XC_MethodHook Java
is compiled and used, including returnEarly/null-result semantics. This exercises
native method discovery boundaries and hook ownership, not Android rendering.
"""
from pathlib import Path
import hashlib,json,os,subprocess,tempfile
import check_native_jump_bar_sdk as tools
ROOT=Path(__file__).resolve().parents[1]
MAIN=ROOT/'app/src/main/java/t/mma'
SOURCES=[MAIN/'hooks/items/screenshotforward'/name for name in (
    'ScreenshotForwardFeature.kt','ScreenshotForwardRuntime.kt','ScreenshotForwardSettings.kt',
    'ScreenshotForwardSettingsProvider.kt')]+[MAIN/'hooks/core/FeatureResourceScope.kt',
    ROOT/'app/src/modern/java/de/robv/android/xposed/XC_MethodHook.java']
FIXTURES={
 'Android.kt':'''package android.content
 data class PackageInfo(var versionName:String? = Context.versionName, var versionCode:Int = Context.versionCode, var longVersionCode:Long = versionCode.toLong())
 class PackageManager {fun getPackageInfo(name:String,flags:Int)=PackageInfo()}
 open class Context {val packageName:String="com.tencent.mm";val packageManager=PackageManager()
  companion object {var versionName:String="8.0.78";var versionCode:Int=3180}
 }
 interface SharedPreferences {fun getBoolean(k:String,d:Boolean):Boolean}
 class Prefs:SharedPreferences {val data=mutableMapOf<String,Boolean>();var fail=false
  override fun getBoolean(k:String,d:Boolean):Boolean {if(fail)error("read failed");return data[k]?:d}}
 ''',
 'Build.kt':'''package android.os
 object Build {object VERSION {const val SDK_INT=36}}
 ''',
'Activity.kt':'''package android.app
open class Activity:android.content.Context()
''',
'View.kt':'''package android.view
open class View {fun interface OnClickListener {fun onClick(view:View)}}
''',
'Prefs.kt':'''package t.mma.preferences
import android.content.*
object HchatStorage {val stores=mutableMapOf<String,Prefs>();fun preferences(c:Context,n:String)=stores.getOrPut(n){Prefs()}}
''',
'Events.kt':'''package t.mma.event
object Events {class DexReady}
''',
'UI.kt':'''package t.mma.ui
interface FeatureSettingsProvider {companion object {const val CATEGORY_ENHANCE="enhance"}}
open class SimpleFeatureSettingsProvider(val id:String,val title:String,val summary:String,val category:String,val newFeature:Boolean=false)
''',
'Core.kt':'''package t.mma.hooks.core
import android.content.Context
import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Member
open class BaseFeature {
 val releases=mutableListOf<()->Unit>();val providers=mutableListOf<Any>();val subscriptions=mutableListOf<()->Unit>()
 open fun featureId()="";open fun name()=""
 protected open fun onFeatureInit(c:FeatureContext) {};protected open fun onFeatureInstall(c:FeatureContext) {}
 fun start(c:FeatureContext){onFeatureInit(c);onFeatureInstall(c)}
 fun stop(){releases.asReversed().forEach{it()};releases.clear()}
 protected fun registerSettingsProvider(p:Any){providers+=p}
 protected fun trackResource(r:()->Unit){releases+=r}
 protected fun logError(s:String,t:Throwable?){}
 protected fun <E> subscribe(t:Class<E>,body:(E)->Unit) {subscriptions+={body(t.getDeclaredConstructor().newInstance())}}
}
class FeatureContext(val manager:DexManager=DexManager()) {
 fun hostContext()=Context();fun hostClassLoader()=javaClass.classLoader!!;fun dexKitManager()=manager
}
class DexManager {
 val bridge=org.luckypray.dexkit.query.Bridge()
 fun <T> withCurrentBridge(action:(org.luckypray.dexkit.query.Bridge)->T)=action(bridge)
}
object DexInstallScheduler {
 val tickets=mutableListOf<Ticket>()
 class Ticket {var task:(()->Boolean)?=null;var closed=false;fun schedule(body:()->Boolean){if(!closed)task=body};fun close(){closed=true};fun run()=if(closed)false else task?.invoke()?:false}
 fun installation(id:String,label:String)=Ticket().also{tickets+=it}
}
class HookRegistry private constructor() {
 data class Entry(val method:Member,val callback:XC_MethodHook,val handle:XC_MethodHook.Unhook)
 val entries=mutableListOf<Entry>();var fail=false;var installCalls=0
 fun hook(m:Member,c:XC_MethodHook):XC_MethodHook.Unhook {
  installCalls++;if(fail)error("hook failure")
  lateinit var h:XC_MethodHook.Unhook;h=XC_MethodHook.Unhook{entries.removeAll{it.handle===h}}
  entries+=Entry(m,c,h);return h
 }
 fun unhook(h:XC_MethodHook.Unhook?) {h?.unhook()}
 companion object {val instance=HookRegistry();fun get()=instance}
}
''',
'Cache.kt':'''package t.mma.dexkit
import android.content.*
import java.lang.reflect.Method
object DexMethodCache {
 var key="host|version|apk|patch|loader";var storedKey="";val stored=mutableMapOf<String,Method>();var saves=0;var clears=0
 fun prefs(c:Context,n:String):SharedPreferences=Prefs()
 fun runtimeKey(c:Context,l:ClassLoader)=key
 fun load(p:SharedPreferences,k:String,l:ClassLoader,n:String):Method?=if(k.isNotBlank()&&k==storedKey)stored[n] else null
 fun save(p:SharedPreferences,k:String,n:String,m:Method?) {if(k.isNotBlank()&&m!=null){storedKey=k;stored[n]=m;saves++}}
 fun clear(p:SharedPreferences,k:String,n:String) {stored.remove(n);storedKey=k;clears++}
 fun reset(){key="host|version|apk|patch|loader";stored.clear();storedKey="";saves=0;clears=0}
}
''',
'Match.kt':'''package org.luckypray.dexkit.query.matchers
class MethodMatcher {var strings=listOf<String>();fun usingEqStrings(vararg values:String){strings=values.toList()}}
''',
'Query.kt':'''package org.luckypray.dexkit.query
import java.lang.reflect.Method
import org.luckypray.dexkit.query.matchers.MethodMatcher
class FindMethod {var matcher:MethodMatcher?=null;fun matcher(m:MethodMatcher){matcher=m}}
class Data(val method:Method?,val fails:Boolean=false) {fun getMethodInstance(l:ClassLoader):Method {if(fails)error("resolve");return method!!}}
class Bridge {var data=listOf<Data>();var releases=listOf<Data>();var fail=false;var queries=0;val anchors=mutableListOf<List<String>>()
 fun findMethod(q:FindMethod):List<Data> {queries++;val strings=q.matcher!!.strings;anchors+=strings;if(fail)error("bridge");return if(strings.size==4)data else releases}}
''',
 'Config.kt':'''package com.tencent.mm.ui.screenshot
 interface Config
 class ConfigValue:Config
 class ConcreteConfig
 ''',
 'Request.kt':'''package zs5
 class w
 ''',
  'Provider.kt':'''package com.tencent.mm.ui.feature.api.screenshot
  import zs5.w
   class u0 {var providerId="screenshot_share";var nativeCalls=0;var failId=false
    fun getId():String {if(failId)error("provider id failure");return providerId}
    fun a(request:w):List<Any> {nativeCalls++;return listOf(Any())}}
  ''',
  'Empty.kt':'''package qa6
  class q0 private constructor():AbstractList<Any>() {
   override val size:Int get()=0
   override fun get(index:Int):Any=throw IndexOutOfBoundsException()
   companion object {@JvmField val d=q0()}
  }
  ''',
 'Reflector.kt':'''package t.mma.utils
 import java.lang.reflect.*
  object KavaReflector {
   fun loadClass(name:String?,loader:ClassLoader?):Class<*>?=runCatching{Class.forName(name,false,loader)}.getOrNull()
   fun declaredMethods(clazz:Class<*>?):List<Method> = clazz?.declaredMethods?.onEach{it.isAccessible=true}?.toList() ?: emptyList()
    fun findMethodRecursive(clazz:Class<*>?,name:String,vararg parameters:Class<*>):Method? {
     var current=clazz
     while(current!=null){current.declaredMethods.firstOrNull{it.name==name&&it.parameterTypes.contentEquals(parameters)}?.let{it.isAccessible=true;return it};current=current.superclass}
     return clazz?.methods?.firstOrNull{it.name==name&&it.parameterTypes.contentEquals(parameters)}?.also{it.isAccessible=true}
    }
    fun findFieldRecursive(clazz:Class<*>?,name:String):Field? {
     var current=clazz
     while(current!=null){runCatching{current.getDeclaredField(name)}.getOrNull()?.let{it.isAccessible=true;return it};current=current.superclass}
     return null
    }
   fun isStatic(field:Field?)=field!=null&&Modifier.isStatic(field.modifiers)
   fun isStatic(method:Method?)=method!=null&&Modifier.isStatic(method.modifiers)
   fun readField(field:Field?,receiver:Any?):Any?=field?.get(receiver)
   fun invokeOrThrow(method:Method?,receiver:Any?,vararg args:Any?):Any?=method?.invoke(receiver,*args)
  }
 ''',
'Native.kt':'''package com.tencent.mm.ui.feature.api.screenshot
import android.app.Activity
import android.view.View
import com.tencent.mm.ui.screenshot.Config
open class Service {
 var scope=true;var callback=true;var bottomSheet=false;var cleanupCalls=0;var failCleanup=false
 fun release(a:Activity) {cleanupCalls++;if(failCleanup)error("cleanup failure");if(bottomSheet)return;scope=false;callback=false}
 fun otherRelease(a:Activity) {}
 fun present(a:Activity,c:Config,l:View.OnClickListener) {}
 fun duplicate(a:Activity,c:Config,l:View.OnClickListener) {}
 fun wrongReturn(a:Activity,c:Config,l:View.OnClickListener)=true
 fun wrongCount(a:Activity,c:Config) {}
 fun wrongFirst(a:android.content.Context,c:Config,l:View.OnClickListener) {}
 fun wrongSecond(a:Activity,c:String,l:View.OnClickListener) {}
 fun wrongThird(a:Activity,c:Config,l:Runnable) {}
 fun wrongConcrete(a:Activity,c:com.tencent.mm.ui.screenshot.ConcreteConfig,l:View.OnClickListener) {}
 companion object {@JvmStatic fun staticEntry(a:Activity,c:Config,l:View.OnClickListener){}}
}
abstract class AbstractService {abstract fun present(a:Activity,c:Config,l:View.OnClickListener)}
''',
'Other.kt':'''package com.tencent.mm.ui.chatting
class Other {fun present(a:android.app.Activity,c:com.tencent.mm.ui.screenshot.Config,l:android.view.View.OnClickListener){}}
''',
'Test.kt':'''package t.mma.hooks.items.screenshotforward
import t.mma.hooks.core.*
import t.mma.dexkit.DexMethodCache as Cache
import t.mma.preferences.HchatStorage as Store
import org.luckypray.dexkit.query.Data
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodHook.MethodHookParam
import com.tencent.mm.ui.feature.api.screenshot.Service
import com.tencent.mm.ui.feature.api.screenshot.AbstractService
import android.app.Activity
import android.view.View
import com.tencent.mm.ui.screenshot.Config
fun main(){
 var checks=0
 fun verify(value:Boolean){checks++;check(value){"assertion $checks"}}
 val method=Service::class.java.getDeclaredMethod("present",Activity::class.java,Config::class.java,View.OnClickListener::class.java)
 val second=Service::class.java.getDeclaredMethod("duplicate",Activity::class.java,Config::class.java,View.OnClickListener::class.java)
 val release=Service::class.java.getDeclaredMethod("release",Activity::class.java)
 val registry=HookRegistry.get();val errors=mutableListOf<String>()
  fun cachePair() {Cache.storedKey=Cache.key+"|screenshot_forward_shortcut_v2";Cache.stored["show_screenshot_shortcut"]=method;Cache.stored["release_shortcut_without_bottom_sheet"]=release}
 fun fresh(data:List<Data> = listOf(Data(method))):Pair<FeatureContext,ScreenshotForwardRuntime> {
  Cache.reset();registry.fail=false
  val c=FeatureContext();c.manager.bridge.data=data;c.manager.bridge.releases=listOf(Data(release))
  return c to ScreenshotForwardRuntime(c){s,_->errors+=s}
 }
 val settings=Store.preferences(android.content.Context(),ScreenshotForwardSettings.PREFS_NAME)
 val unrelated=Store.preferences(android.content.Context(),"Hchat_other_feature_config").also{it.data["enable"]=true}
 verify(!ScreenshotForwardSettings.DEFAULT_ENABLE)
 verify(!ScreenshotForwardSettings.isEnabled(android.content.Context()))
 verify(ScreenshotForwardFeature.ID=="hide_screenshot_forward")
 for(m in Service::class.java.declaredMethods)verify(ScreenshotForwardRuntime.isShortcutMethod(m)==(m==method||m==second))
 verify(!ScreenshotForwardRuntime.isShortcutMethod(AbstractService::class.java.declaredMethods.single()))
 verify(!ScreenshotForwardRuntime.isShortcutMethod(com.tencent.mm.ui.chatting.Other::class.java.declaredMethods.single()))
 val (c,r)=fresh();verify(!r.install(false));verify(c.manager.bridge.queries==0)
 verify(r.install(true));verify(c.manager.bridge.queries==2)
 verify(c.manager.bridge.anchors.first().toSet()==setOf("MicroMsg.ScreenShotShareService","com.tencent.mm/.ScreenShotShareTongue","com.tencent.mm/.ScreenShotShareMask","forward_screenshot_btn"))
 verify(c.manager.bridge.anchors.last()==listOf("MicroMsg.ScreenShotShareService","releaseActiveSessionIfNoBottomSheet, keep active BottomSheet"))
  verify(Cache.stored["show_screenshot_shortcut"]==method&&Cache.stored["release_shortcut_without_bottom_sheet"]==release&&Cache.storedKey.endsWith("|screenshot_forward_shortcut_v2"))
 val entry=registry.entries.last()
 fun call(e:HookRegistry.Entry=entry,m:java.lang.reflect.Method=method,service:Any?=Service(),activity:Any?=Activity(),config:Any?=com.tencent.mm.ui.screenshot.ConfigValue()):MethodHookParam {
  val p=MethodHookParam();p.method=m;p.thisObject=service;p.args=arrayOf(activity,config,View.OnClickListener{})
  e.callback.callBeforeHookedMethod(p);return p
 }
 verify(!call().isReturnEarly)
 settings.data["enable"]=true
 verify(call().isReturnEarly&&call().result==null)
 val session=Service();verify(call(service=session).isReturnEarly);verify(!session.scope&&!session.callback&&session.cleanupCalls==1)
 repeat(50){session.scope=true;session.callback=true;verify(call(service=session).isReturnEarly);verify(!session.scope&&!session.callback)}
 val active=Service().also{it.bottomSheet=true};verify(call(service=active).isReturnEarly);verify(active.bottomSheet&&active.scope&&active.callback)
 val failing=Service().also{it.failCleanup=true};verify(!call(service=failing).isReturnEarly);verify(failing.scope&&failing.callback)
 verify(!call(service=null).isReturnEarly);verify(!call(service=Any()).isReturnEarly)
 verify(!call(activity=null).isReturnEarly);verify(!call(activity=Any()).isReturnEarly)
 verify(call(config=null).isReturnEarly)
 verify(!call(m=second).isReturnEarly)
 settings.fail=true;verify(!call().isReturnEarly);settings.fail=false
 settings.data["enable"]=false;verify(!call().isReturnEarly)
 val count=registry.installCalls;repeat(10){verify(r.install(true))};verify(registry.installCalls==count)
 // An unrelated hook survives destruction; stale feature callbacks do nothing.
 val otherHandle=registry.hook(second,object:XC_MethodHook(){})
 settings.data["enable"]=true;r.destroy();r.destroy()
 verify(registry.entries.any{it.handle===otherHandle});verify(registry.entries.none{it.handle===entry.handle})
 verify(!call().isReturnEarly);verify(!r.install(true));registry.unhook(otherHandle)
 verify(unrelated.data==mapOf("enable" to true))
 // Discovery is fail-open for zero/ambiguous/wrong-signature candidates and bridge errors.
 for(data in listOf(emptyList(),listOf(Data(method),Data(second)),listOf(Data(Service::class.java.declaredMethods.first{it.name=="wrongReturn"})),listOf(Data(null,true)))) {
  val (cx,rt)=fresh(data);val before=registry.entries.size;verify(!rt.install(true));verify(registry.entries.size==before);rt.destroy()
 }
 val (dupContext,dup)=fresh(listOf(Data(method),Data(method)));verify(dup.install(true));dup.destroy()
 val (bc,br)=fresh();bc.manager.bridge.fail=true;verify(!br.install(true));verify(errors.isNotEmpty());br.destroy()
 // Cache avoids DexKit, rejects invalid signatures, and separates changed host identity.
 val (cc,cr)=fresh();cachePair()
 verify(cr.install(false));verify(cc.manager.bridge.queries==0);cr.destroy()
 val (ic,ir)=fresh();cachePair();Cache.stored["show_screenshot_shortcut"]=second.declaringClass.declaredMethods.first{it.name=="wrongCount"}
 verify(!ir.install(false));verify(Cache.clears==2&&Cache.stored.isEmpty());verify(ir.install(true));ir.destroy()
  val (vc,vr)=fresh();cachePair();Cache.storedKey="old|screenshot_forward_shortcut_v2"
 verify(!vr.install(false));verify(vr.install(true));vr.destroy()
 val (mc,mr)=fresh();cachePair();Cache.stored.remove("release_shortcut_without_bottom_sheet")
 verify(!mr.install(false));verify(mr.install(true));mr.destroy()
 for(releases in listOf(emptyList(),listOf(Data(release),Data(Service::class.java.getDeclaredMethod("otherRelease",Activity::class.java))),listOf(Data(method)))) {
  val (cx,rt)=fresh();cx.manager.bridge.releases=releases;verify(!rt.install(true));verify(registry.entries.isEmpty());rt.destroy()
 }
 verify(ScreenshotForwardRuntime.isReleaseMethod(release,Service::class.java))
 verify(!ScreenshotForwardRuntime.isReleaseMethod(release,Any::class.java))
 verify(!ScreenshotForwardRuntime.isReleaseMethod(method,Service::class.java))
 val (kc,kr)=fresh();Cache.key="";verify(kr.install(true));verify(Cache.saves==0);kr.destroy()
  val (fc,fr)=fresh();registry.fail=true;verify(!fr.install(true));registry.fail=false;verify(fr.install(true));fr.destroy()
 // Feature registers one provider and owns installer/runtime resources across teardown.
 Cache.reset();val featureContext=FeatureContext();featureContext.manager.bridge.data=listOf(Data(method));featureContext.manager.bridge.releases=listOf(Data(release))
 val feature=ScreenshotForwardFeature();feature.start(featureContext);verify(feature.providers.size==1)
 val ticket=DexInstallScheduler.tickets.last();verify(ticket.run());verify(registry.entries.size==1)
 feature.subscriptions.forEach{it()};verify(ticket.run());verify(registry.entries.size==1)
 val stale=registry.entries.single();feature.stop();verify(ticket.closed&&registry.entries.isEmpty())
  verify(!call(e=stale).isReturnEarly);verify(!ticket.run());verify(unrelated.data==mapOf("enable" to true))
  // 8.0.80 uses only the screenshot_share provider. Native aggregation retains
   // other providers and performs its own common-session cleanup for global empty.
   android.content.Context.versionName="8.0.80";android.content.Context.versionCode=3220
   settings.data["enable"]=false
   val (providerContext,providerRuntime)=fresh()
  verify(!providerRuntime.install(false))
  verify(providerRuntime.install(true)&&providerContext.manager.bridge.queries==0)
  val providerMethod=com.tencent.mm.ui.feature.api.screenshot.u0::class.java.getDeclaredMethod("a",zs5.w::class.java)
  val providerEntry=registry.entries.last()
  verify(providerEntry.method==providerMethod)
  val shareProvider=com.tencent.mm.ui.feature.api.screenshot.u0()
   fun providerCall(id:String="screenshot_share",receiver:Any?=shareProvider,request:Any?=zs5.w()):MethodHookParam {
    shareProvider.providerId=id
    val p=MethodHookParam();p.method=providerMethod;p.thisObject=receiver;p.args=arrayOf(request)
   providerEntry.callback.callBeforeHookedMethod(p);return p
  }
  verify(!providerCall().isReturnEarly&&shareProvider.nativeCalls==0)
  settings.data["enable"]=true
  val hidden=providerCall()
  verify(hidden.isReturnEarly&&hidden.result===qa6.q0.d&&shareProvider.nativeCalls==0)
  val otherProviderActions=listOf("other-provider-action")
  verify(otherProviderActions+ (hidden.result as List<*>) == otherProviderActions)
   val wrongId=providerCall("another_provider")
   verify(!wrongId.isReturnEarly&&wrongId.result==null&&shareProvider.nativeCalls==0)
   verify(!providerCall(receiver=null).isReturnEarly&&!providerCall(receiver=Any()).isReturnEarly)
   verify(!providerCall(request=null).isReturnEarly&&!providerCall(request=Any()).isReturnEarly)
   shareProvider.failId=true;verify(!providerCall().isReturnEarly);shareProvider.failId=false
   settings.fail=true;verify(!providerCall().isReturnEarly);settings.fail=false
   settings.data["enable"]=false;verify(!providerCall().isReturnEarly)
   settings.data["enable"]=true;verify(providerCall().result===qa6.q0.d)
  verify(ScreenshotForwardRuntime.isProviderMethod(providerMethod,providerContext.hostClassLoader()))
  verify(!ScreenshotForwardRuntime.isProviderMethod(method,providerContext.hostClassLoader()))
  val cachedProvider=Cache.stored["show_screenshot_shortcut"]
  verify(cachedProvider==providerMethod&&Cache.storedKey.endsWith("|screenshot_forward_shortcut_v2"))
   providerRuntime.destroy();verify(!providerCall().isReturnEarly);verify(registry.entries.isEmpty())
  val (cachedContext,cachedRuntime)=fresh();android.content.Context.versionName="8.0.80";android.content.Context.versionCode=3220
  Cache.storedKey=Cache.key+"|screenshot_forward_shortcut_v2";Cache.stored["show_screenshot_shortcut"]=providerMethod
  verify(cachedRuntime.install(false)&&cachedContext.manager.bridge.queries==0)
  cachedRuntime.destroy();registry.entries.clear()
  android.content.Context.versionCode=3221
  val (_,wrongVersion)=fresh();verify(!wrongVersion.install(true));wrongVersion.destroy()
  android.content.Context.versionName="8.0.78";android.content.Context.versionCode=3180
  settings.data["enable"]=false
 println("PASS screenshot-forward production discovery/settings/returnEarly/lifecycle isolation: $checks assertions")
}
'''
}

def digest(p):return hashlib.sha256(p.read_bytes()).hexdigest()
def main():
 report=ROOT/'build/reports/screenshot-forward';report.mkdir(parents=True,exist_ok=True)
 summary={'status':'running','passed':False,'real_modern_xposed_java':True,'android_boundary_doubles':True,'gradle_invoked':False,'device_tested':False}
 result_file=report/'result.json'
 def save():result_file.write_text(json.dumps(summary,indent=2),encoding='utf-8')
 save() # A failed rerun must never leave an earlier passed:true result visible.
 before={};copies={}
 try:
  before={p.relative_to(ROOT).as_posix():digest(p) for p in SOURCES}
  tcs=tools.existing_toolchains(None);java,javac=tools.discover_jdk(tcs)
  jars,compiler,version,stdlib,annotations=tools.discover_compiler(tcs)
  run=Path(tempfile.mkdtemp(prefix='run-',dir=report));out=run/'classes';out.mkdir()
  summary['run_dir']=str(run);summary['kotlin_version']=version
  files=[]
  for p in SOURCES:
   target=run/p.name;target.write_bytes(p.read_bytes());files.append(target)
   copies[p.relative_to(ROOT).as_posix()]=digest(target)
  for name,body in FIXTURES.items():
   p=run/name;p.write_text(body,encoding='utf-8');files.append(p)
  def execute(cmd,name):
   (run/(name+'-command.json')).write_text(json.dumps(cmd,indent=2),encoding='utf-8')
   with (run/(name+'.log')).open('w',encoding='utf-8') as stream:
    result=subprocess.run(cmd,stdout=stream,stderr=subprocess.STDOUT,timeout=180)
   summary[name+'_exit_code']=result.returncode
   summary[name+'_log_sha256']=digest(run/(name+'.log'))
   if result.returncode:print((run/(name+'.log')).read_text(encoding='utf-8'));raise RuntimeError(name+' exit '+str(result.returncode))
  execute([str(javac),'-encoding','UTF-8','-d',str(out),*map(str,[p for p in files if p.suffix=='.java'])],'javac')
  options=['-jvm-target','17','-no-stdlib','-no-reflect','-nowarn','-classpath',os.pathsep.join(map(str,[out,stdlib,annotations])),'-d',str(out),*map(str,[p for p in files if p.suffix=='.kt'])]
  argsfile=run/'kotlin.args';argsfile.write_text('\n'.join(tools.sdk.arg_quote(x) for x in options),encoding='utf-8')
  execute([str(java),'-Xmx768m','-cp',os.pathsep.join(str(f/'*') for f in dict.fromkeys(p.parent for p in jars)),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','@'+str(argsfile)],'compile')
  execute([str(java),'-cp',os.pathsep.join(map(str,[out,stdlib])),'t.mma.hooks.items.screenshotforward.TestKt'],'behavior')
  print((run/'behavior.log').read_text(encoding='utf-8'))
  summary.update(status='passed',passed=True)
 except BaseException as error:
  summary.update(status='failed',passed=False,error=repr(error))
  raise
 finally:
  after={p.relative_to(ROOT).as_posix():digest(p) if p.is_file() else None for p in SOURCES}
  unchanged=bool(before) and before==after and (not copies or before==copies)
  summary.update(sources_sha256_before=before,compiled_copy_sha256=copies,sources_sha256_after=after,production_sources_unchanged=unchanged)
  if before and not unchanged:summary.update(status='sources_changed',passed=False)
  save()
  if summary['status']=='sources_changed':raise AssertionError('Production source snapshot changed')
if __name__=='__main__':main()
