"""Compile complete production HiddenAt feature/runtime against synthetic host APIs. No Gradle/device."""
from pathlib import Path
import subprocess, tempfile
r = Path(__file__).resolve().parents[1]
import os, shutil

def kotlin_tools(root):
    candidates = [root / '.toolchain', root.parent / '.toolchain']
    tool = next((p for p in candidates if (p / 'folded-kotlin').exists() and any(p.glob('jdk-*/bin/java.exe'))), None)
    configured = os.environ.get('KOTLIN_LIB_DIR') or os.environ.get('PL_KOTLIN_LIBS')
    if configured:
        lib = Path(configured)
    elif tool and (tool / 'folded-kotlin').exists():
        lib = tool / 'folded-kotlin'
    elif Path('/tmp/pl-kotlin-libs').is_dir():
        lib = Path('/tmp/pl-kotlin-libs')
    else:
        raise FileNotFoundError('Set KOTLIN_LIB_DIR to cached Kotlin compiler dependencies')
    java = os.environ.get('JAVA')
    if not java:
        java_path = next(tool.glob('jdk-*/bin/java.exe'), None) if tool else None
        java = str(java_path) if java_path else shutil.which('java')
    return java, lib, next(lib.glob('kotlin-stdlib-[0-9]*.jar'))

fixtures = {
'Android.kt': '''package android.content
open class Context
interface SharedPreferences {
 fun getString(k:String,d:String?):String?
 fun getBoolean(k:String,d:Boolean):Boolean
 fun edit():Editor
 interface Editor {fun putBoolean(k:String,v:Boolean):Editor;fun apply()}
 fun registerOnSharedPreferenceChangeListener(l:OnSharedPreferenceChangeListener)
 fun unregisterOnSharedPreferenceChangeListener(l:OnSharedPreferenceChangeListener)
 fun interface OnSharedPreferenceChangeListener {fun onSharedPreferenceChanged(p:SharedPreferences,k:String?)}
}
class Prefs:SharedPreferences {
 var enabled=true;var textEnabled=false;var command="#aa";var failRegister=false;var failUnregister=false;var registrations=0;var removals=0
 var changeKey:String?="enable"
 val listeners=mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()
 override fun getString(k:String,d:String?)=command
 override fun getBoolean(k:String,d:Boolean)=if(k=="text_enable")textEnabled else enabled
 override fun edit():SharedPreferences.Editor=object:SharedPreferences.Editor {
  val changes=linkedMapOf<String,Boolean>()
  override fun putBoolean(k:String,v:Boolean)=apply{changes[k]=v}
  override fun apply(){changes.forEach{(k,v)->if(k=="text_enable")textEnabled=v else enabled=v};changes.keys.forEach{k->listeners.toList().forEach{it.onSharedPreferenceChanged(this@Prefs,k)}}}
 }
 override fun registerOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener){registrations++;listeners+=l;if(failRegister)error("register")}
 override fun unregisterOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener){removals++;listeners-=l;if(failUnregister)error("unregister")}
 fun toggle(v:Boolean,key:String?=changeKey){enabled=v;listeners.toList().forEach{it.onSharedPreferenceChanged(this,key)}}
}
''',
'Clock.kt': '''package android.os
object SystemClock {fun elapsedRealtime()=0L}
''',
'Xposed.kt': '''package de.robv.android.xposed
open class XC_MethodHook {
 class MethodHookParam {var thisObject:Any=Any();var args:Array<Any?> = emptyArray();var result:Any?=null;fun hasThrowable()=false}
 class Unhook {var releases=0;var fail=false;fun release(){releases++;if(fail)error("unhook")}}
 open fun beforeHookedMethod(p:MethodHookParam){}
 open fun afterHookedMethod(p:MethodHookParam){}
}
''',
'Core.kt': '''package t.mma.hooks.core
class FeatureContext {fun hostContext()=android.content.Context();fun hostClassLoader()=javaClass.classLoader;fun loadPackageParam()=Package()}
class Package {val processName="wechat";val packageName="wechat"}
open class BaseFeature {open fun featureId()="";open fun name()="";open fun isEnabled(c:FeatureContext)=true;open fun onFeatureInstall(c:FeatureContext){};open fun onFeatureDestroy(c:FeatureContext){}}
object DexInstallScheduler {
 val tickets=mutableListOf<Installation>()
 class Installation {var closed=false;var closes=0;var failClose=false;var installer:(()->Boolean)?=null;var old:(()->Boolean)?=null
  fun schedule(task:()->Boolean){check(!closed);installer=task;old=task}
  fun run()=installer?.invoke()
  fun close(){closes++;closed=true;installer=null;if(failClose)error("ticket close")}
 }
 fun installation(k:String,l:String)=Installation().also{tickets+=it}
}
object HookRegistry {
 val handles=mutableListOf<de.robv.android.xposed.XC_MethodHook.Unhook>();var calls=0;var failAt=0;var reenter:(()->Unit)?=null
 fun get()=this
 fun hook(m:java.lang.reflect.Member,c:de.robv.android.xposed.XC_MethodHook):de.robv.android.xposed.XC_MethodHook.Unhook {
  calls++;if(calls==failAt)error("hook install")
  return de.robv.android.xposed.XC_MethodHook.Unhook().also {handles+=it;val f=reenter;reenter=null;f?.invoke()}
 }
 fun unhook(h:de.robv.android.xposed.XC_MethodHook.Unhook){h.release()}
}
''',
'Storage.kt': '''package t.mma.preferences
object HchatStorage {var prefs=android.content.Prefs();var allPrefs=android.content.Prefs().also{it.enabled=false};fun preferences(c:android.content.Context,n:String)=if(n=="Hchat_hidden_at_config") prefs else allPrefs}
''',
'Utils.kt': '''package t.mma.utils
object HLog {var fail=false;fun e(s:String,t:Throwable){if(fail)error("logger")}}
class Host {fun U(x:Host)=true;fun a(x:Any)="";fun insert(x:Any)=1L;@JvmField var G=""}
object KavaReflector {
 fun loadClass(n:String,c:ClassLoader):Class<*>?=Host::class.java
 fun findMethodRecursive(c:Class<*>,n:String,vararg p:Class<*>):java.lang.reflect.Method?=when(n){"U"->Host::class.java.getDeclaredMethod("U",Host::class.java);"a"->Host::class.java.getDeclaredMethod("a",Any::class.java);else->null}
 fun invokeOrThrow(m:java.lang.reflect.Method?,o:Any,vararg args:Any?):Any?=null
 fun findFieldRecursive(c:Class<*>,n:String)=Host::class.java.getDeclaredField("G")
 fun readField(f:java.lang.reflect.Field,o:Any):Any?=""
  fun writeField(f:java.lang.reflect.Field,o:Any,v:Any?){}
  fun isAbstract(m:java.lang.reflect.Method)=false
  fun isStatic(m:java.lang.reflect.Method)=false
}
''',
'Apis.kt': '''package t.mma.hooks.api.core
object WeChatApis {fun contact()=Contact();fun messages():Messages?=Messages()}
class Contact {fun account():Account?=Account();fun contacts():Contacts?=Contacts();fun chatrooms()=Chatrooms()}
class Account {fun selfWxId()="self"}
class ContactProfile(val wxId:String,val nickname:String="",val avatarUrl:String="",val avatarBackupUrl:String="")
class Chatrooms {fun getMemberIds(t:String):List<String>?=null}
class Contacts {fun getGroupMemberIds(t:String)=listOf("alice","self");fun getGroupMemberDisplayName(t:String,i:String)=i;fun getDisplayName(i:String)=i;fun getGroupMemberRoomDisplayNames(t:String)=emptyMap<String,String>();fun getContactsByIds(ids:List<String>)=ids.map{ContactProfile(it)}}
class Messages {fun canSendXml()=true;fun sendAppMsgXmlWithLocalId(t:String,x:String)=1L}
''',
 'MemberUi.kt': '''package t.mma.ui.miuix
class MentionSelectionDialogs {data class Member(val id:String,val nickname:String,val avatarUrl:String="",val avatarBackupUrl:String="")}
''',
 'Composer.kt': '''package t.mma.hooks.items.hiddenat
internal class HiddenAtComposerRuntime(c:t.mma.hooks.core.FeatureContext,s:HiddenAtRuntime){fun install(){};fun destroy(){}}
''',
 'Outgoing.kt': '''package t.mma.hooks.api.message
 object OutgoingAtMessageHook {
   data class HostProfile(val talkerName:String="N0",val directionName:String="z0",val directionIsField:Boolean=false,
    val routeName:String="U",val sourceOwner:String="vu1.d1",val sourceName:String="a",val routeStatic:Boolean?=null,
    val sourceUsesMessageFieldFallback:Boolean=false)
  interface Observer {fun before(p:de.robv.android.xposed.XC_MethodHook.MethodHookParam);fun after(p:de.robv.android.xposed.XC_MethodHook.MethodHookParam)}
  class Handle:java.io.Closeable {var closes=0;var fail=false;override fun close(){closes++;if(fail)error("observer")}}
  val handles=mutableListOf<Handle>();var failRegister=false
  fun hostProfile(c:t.mma.hooks.core.FeatureContext)=HostProfile()
  fun readDirection(m:Any,p:HostProfile):Int?=null
  fun locateSource(c:t.mma.hooks.core.FeatureContext,p:HostProfile,m:Class<*>)=t.mma.utils.Host::class.java.getDeclaredMethod("insert",Any::class.java)
 fun locate(c:t.mma.hooks.core.FeatureContext)=t.mma.utils.Host::class.java.getDeclaredMethod("insert",Any::class.java)
 fun register(m:java.lang.reflect.Method,k:String,o:Observer):java.io.Closeable {if(failRegister)error("observer install");return Handle().also{handles+=it}}
}
''',
'Test.kt': '''package t.mma.hooks.items.hiddenat
import t.mma.hooks.core.*
import t.mma.preferences.HchatStorage
import t.mma.hooks.api.message.OutgoingAtMessageHook as Out
fun main(){
 val c=FeatureContext()
 HchatStorage.prefs=android.content.Prefs();HchatStorage.allPrefs=android.content.Prefs().also{it.enabled=false};val p=HchatStorage.prefs;val a=HiddenAtRuntime(c)
 a.install();a.install();check(p.registrations==1&&HchatStorage.allPrefs.registrations==1);val listener=p.listeners.single();val ticket=DexInstallScheduler.tickets.last();check(ticket.run()==true)
 val observer=Out.handles.last();val hooks=HookRegistry.handles.takeLast(2);observer.fail=true;hooks.forEach{it.fail=true};ticket.failClose=true;p.failUnregister=true;HchatStorage.allPrefs.failUnregister=true;t.mma.utils.HLog.fail=true
 a.destroy();a.destroy();check(p.removals==1&&observer.closes==1&&ticket.closes==1&&hooks.all{it.releases==1});check(p.listeners.isEmpty()&&HchatStorage.allPrefs.listeners.isEmpty())
 val count=DexInstallScheduler.tickets.size;p.enabled=true;listener.onSharedPreferenceChanged(p,"enable");a.install();check(DexInstallScheduler.tickets.size==count&&p.registrations==1&&HchatStorage.allPrefs.registrations==1)
 check(ticket.old!!.invoke());check(HookRegistry.handles.takeLast(2)==hooks)
 t.mma.utils.HLog.fail=false;HchatStorage.prefs=android.content.Prefs();val b=HiddenAtRuntime(c);b.install();val retry=DexInstallScheduler.tickets.last();HookRegistry.failAt=HookRegistry.calls+2
 check(retry.run()==false);check(HookRegistry.handles.last().releases==1);HookRegistry.failAt=0;check(retry.run()==true)
 val before=HookRegistry.handles.takeLast(2);HchatStorage.prefs.toggle(false);check(retry.closed&&before.all{it.releases==1});HchatStorage.prefs.toggle(true);val next=DexInstallScheduler.tickets.last();check(next!==retry&&next.run()==true);b.destroy()
 HchatStorage.prefs=android.content.Prefs().also{it.failRegister=true;it.failUnregister=true};HchatStorage.allPrefs=android.content.Prefs().also{it.enabled=false};val d=HiddenAtRuntime(c);var failed=false;try{d.install()}catch(_:IllegalStateException){failed=true};check(failed&&HchatStorage.prefs.removals==1&&HchatStorage.prefs.listeners.isEmpty());d.destroy()
 HchatStorage.prefs=android.content.Prefs().also{it.enabled=false}
 HchatStorage.allPrefs=android.content.Prefs().also{it.enabled=true}
 val allOnly=HiddenAtRuntime(c);allOnly.install();val allOnlyTicket=DexInstallScheduler.tickets.last()
 check(allOnlyTicket.run()==true)
 HchatStorage.prefs.toggle(true);check(!allOnlyTicket.closed)
 HchatStorage.allPrefs.toggle(false);check(!allOnlyTicket.closed)
 HchatStorage.prefs.toggle(false);check(allOnlyTicket.closed)
HchatStorage.allPrefs.toggle(true);val allReenabled=DexInstallScheduler.tickets.last();check(allReenabled!==allOnlyTicket&&allReenabled.run()==true)
 allOnly.destroy()
 HchatStorage.prefs=android.content.Prefs();HchatStorage.allPrefs=android.content.Prefs().also{it.enabled=false};val reentrant=HiddenAtRuntime(c);reentrant.install();val reentrantTicket=DexInstallScheduler.tickets.last();val offset=HookRegistry.handles.size;HookRegistry.reenter={reentrant.destroy()};reentrantTicket.run();check(reentrantTicket.closed&&HookRegistry.handles.drop(offset).all{it.releases==1})
 HchatStorage.prefs=android.content.Prefs();HchatStorage.allPrefs=android.content.Prefs().also{it.failRegister=true}
 val secondFailure=HiddenAtRuntime(c)
 check(runCatching{secondFailure.install()}.isFailure)
 check(HchatStorage.prefs.removals==1&&HchatStorage.allPrefs.removals==1)
 check(HchatStorage.prefs.listeners.isEmpty()&&HchatStorage.allPrefs.listeners.isEmpty())
 secondFailure.destroy();check(HchatStorage.prefs.removals==1&&HchatStorage.allPrefs.removals==1)
 println("PASS full production HiddenAt runtime: independent switches, idempotent install/destroy, ticket ownership, disable/re-enable, partial hook rollback/retry, both listener registration failures, multi-cleanup plus logger failure, stale listeners and stale installer")
}
'''
}
_tmp_root = next((candidate / 'ct-tmp' for candidate in (r / '.toolchain', r.parent / '.toolchain') if (candidate / 'ct-tmp').exists()), r.parent / '.toolchain' / 'ct-tmp')
_tmp_root.mkdir(parents=True, exist_ok=True)
with tempfile.TemporaryDirectory(dir=_tmp_root) as td:
 p=Path(td)
 for name, text in fixtures.items(): (p/name).write_text(text,encoding='utf-8')
 src=r/'app/src/main/java/t/mma/hooks/items/hiddenat/HiddenAtFeature.kt'
 prod=src.parent
 sources=[src,prod/'HiddenAtState.kt',prod/'HiddenAtText.kt',
          r/'app/src/main/java/t/mma/hooks/items/mentionall/MentionAllSettings.kt',
          r/'app/src/main/java/t/mma/hooks/items/mentionall/MentionAllCommand.kt',
          r/'app/src/main/java/t/mma/hooks/items/mentionextension/MentionMemberDirectory.kt']
 java,lib,std=kotlin_tools(r)
 classes=p/'classes'
 classes.mkdir()
 compiler_cp=os.pathsep.join(map(str,lib.glob('*.jar')))
 subprocess.run([str(java),'-Xmx512m','-cp',compiler_cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(classes),*map(str,sources),*map(str,p.glob('*.kt'))],check=True,timeout=120)
 subprocess.run([str(java),'-cp',os.pathsep.join((str(classes),str(std))),'t.mma.hooks.items.hiddenat.TestKt'],check=True,timeout=30)
