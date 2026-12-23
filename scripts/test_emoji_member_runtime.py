"""Run complete production EmojiAtRuntime against explicit JVM host doubles.
Covers two-stage selection, exact native args, cancel, pause/migration, account
changes and stale callbacks. Not Android rendering or WeChat/network execution.
"""
from pathlib import Path
import os, shutil, subprocess
ROOT=Path(__file__).resolve().parents[1]
BASE=ROOT/'app/src/main/java/t/mma'
FIXTURES={
'Android.kt':'''package android.content
open class Context {open val applicationContext:Context get()=this;val packageName="com.tencent.mm";val packageManager=PackageManager()}
class PackageManager {fun getPackageInfo(p:String,f:Int)=PackageInfo()}
class PackageInfo {val versionName="8.0.78";val versionCode=3180}
interface SharedPreferences {fun getBoolean(k:String,d:Boolean):Boolean;fun registerOnSharedPreferenceChangeListener(l:OnSharedPreferenceChangeListener);fun unregisterOnSharedPreferenceChangeListener(l:OnSharedPreferenceChangeListener);fun interface OnSharedPreferenceChangeListener{fun onSharedPreferenceChanged(p:SharedPreferences,k:String?)}}
class Prefs:SharedPreferences {var enabled=true;val listeners=mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>();override fun getBoolean(k:String,d:Boolean)=enabled;override fun registerOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener){listeners+=l};override fun unregisterOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener){listeners-=l};fun toggle(v:Boolean){enabled=v;listeners.toList().forEach{it.onSharedPreferenceChanged(this,"enable")}}}
''',
'Activity.kt':'''package android.app
open class Application:android.content.Context(){val callbacks=mutableListOf<ActivityLifecycleCallbacks>();override val applicationContext get()=this
 fun registerActivityLifecycleCallbacks(l:ActivityLifecycleCallbacks){callbacks+=l};fun unregisterActivityLifecycleCallbacks(l:ActivityLifecycleCallbacks){callbacks-=l}
 interface ActivityLifecycleCallbacks {fun onActivityResumed(a:Activity);fun onActivityDestroyed(a:Activity);fun onActivityPaused(a:Activity);fun onActivityCreated(a:Activity,s:android.os.Bundle?);fun onActivityStarted(a:Activity);fun onActivityStopped(a:Activity);fun onActivitySaveInstanceState(a:Activity,s:android.os.Bundle)}
 fun resume(a:Activity){callbacks.toList().forEach{it.onActivityResumed(a)}};fun pause(a:Activity){callbacks.toList().forEach{it.onActivityPaused(a)}};fun destroy(a:Activity){a.isDestroyed=true;callbacks.toList().forEach{it.onActivityDestroyed(a)}}
}
class Activity:android.content.Context(){var isFinishing=false;var isDestroyed=false;val window=Window();var focused=false;fun hasWindowFocus()=focused}
class Window {val decorView=android.view.View()}
''',
'View.kt':'''package android.view
class View {fun postOnAnimation(r:Runnable){Frames.queue+=r}}
object Frames {val queue=mutableListOf<Runnable>();fun drain(){while(queue.isNotEmpty())queue.removeAt(0).run()}}
''',
'Os.kt':'''package android.os
class Bundle
class Looper {companion object {val main=Looper();fun getMainLooper()=main;fun myLooper()=main}}
class Handler(l:Looper){fun post(r:Runnable):Boolean{Tasks.queue+=r;return true};fun postDelayed(r:Runnable,d:Long)=true;fun removeCallbacks(r:Runnable){}}
object Tasks {val queue=mutableListOf<Runnable>();fun drain(){while(queue.isNotEmpty())queue.removeAt(0).run()}}
object SystemClock {fun elapsedRealtime()=0L}
''',
'Toast.kt':'''package android.widget
class Toast {fun show(){};companion object {const val LENGTH_SHORT=0;fun makeText(c:android.content.Context,t:String,d:Int)=Toast()}}
''',
'Xposed.kt':'''package de.robv.android.xposed
open class XC_MethodHook {open fun beforeHookedMethod(p:MethodHookParam){};open fun afterHookedMethod(p:MethodHookParam){}
  class MethodHookParam {var thisObject:Any=Any();var args:Array<Any?> = emptyArray();var result:Any?=null;private val extras=mutableMapOf<String,Any?>();fun hasThrowable()=false;fun setObjectExtra(k:String,v:Any?){extras[k]=v};fun getObjectExtra(k:String)=extras[k]}
 class Unhook {var closed=false}
}
''',
'Core.kt':'''package t.mma.hooks.core
class FeatureContext(val app:android.app.Application){fun hostContext():android.content.Context=app}
object DexInstallScheduler {class Installation {var task:(()->Boolean)?=null;fun schedule(f:()->Boolean){task=f};fun close(){task=null}};val tickets=mutableListOf<Installation>();fun installation(k:String,l:String)=Installation().also{tickets+=it};fun run(){tickets.toList().forEach{it.task?.invoke()}}}
object HookRegistry {val callbacks=linkedMapOf<java.lang.reflect.Member,de.robv.android.xposed.XC_MethodHook>();fun get()=this;fun hook(m:java.lang.reflect.Member,c:de.robv.android.xposed.XC_MethodHook):de.robv.android.xposed.XC_MethodHook.Unhook {callbacks[m]=c;return de.robv.android.xposed.XC_MethodHook.Unhook()};fun unhook(h:de.robv.android.xposed.XC_MethodHook.Unhook){h.closed=true}}
''',
'Api.kt':'''package t.mma.hooks.api.core
object WeChatApis {var self="self";var talker="room@chatroom";var current:android.app.Activity?=null;fun contact()=Contact();fun chatPage()=ChatPage();fun currentActivity()=Current()}
class Contact {fun account()=Account()};class Account {fun selfWxId()=WeChatApis.self};class ChatPage {fun currentTalker()=WeChatApis.talker};class Current {fun currentActivity()=WeChatApis.current}
''',
'Outgoing.kt':'''package t.mma.hooks.api.message
object OutgoingAtMessageHook {data class HostProfile(val talkerName:String="N0",val directionName:String="z0",val directionIsField:Boolean=false,val versionName:String="8.0.78",val versionCode:Long=3180L);fun hostProfile(c:t.mma.hooks.core.FeatureContext)=HostProfile();fun readDirection(m:Any,p:HostProfile):Int?=null;interface Observer{fun before(p:de.robv.android.xposed.XC_MethodHook.MethodHookParam);fun after(p:de.robv.android.xposed.XC_MethodHook.MethodHookParam)};fun register(m:java.lang.reflect.Method,k:String,o:Observer):java.io.Closeable=java.io.Closeable{}}
''',
'Utils.kt':'''package t.mma.utils
object HLog {fun i(s:String){};fun e(s:String,t:Throwable){}}
object KavaReflector {fun readField(o:Any?,n:String):Any?=null;fun writeField(o:Any?,n:String,v:Any?)=true;fun invokeMethod(o:Any?,n:String,vararg a:Any?):Any?=null;fun findMethodRecursive(c:Class<*>,n:String,vararg t:Class<*>)=c.methods.firstOrNull{it.name==n};fun invokeOrThrow(m:java.lang.reflect.Method,o:Any,vararg a:Any?):Any?=m.invoke(o,*a)}
''',
'Directory.kt':'''package t.mma.hooks.items.mentionextension
object MentionMemberDirectory {fun load(t:String)=listOf(t.mma.ui.miuix.MentionSelectionDialogs.Member("alice","群A"),t.mma.ui.miuix.MentionSelectionDialogs.Member("bob","群B"));fun validId(id:String,self:String)=id.isNotBlank()&&id!=self&&id!="notify@all"}
'''.replace('fun load(t:String)','fun load(room:String)'),
'Dialogs.kt':'''package t.mma.ui.miuix
object VoiceForwardMiuixDialog {interface DialogHandle{fun close();fun isShowing():Boolean}}
object MentionSelectionDialogs {
 data class Member(val id:String,val nickname:String,val avatarUrl:String="",val avatarBackupUrl:String="")
 class Page(val choice:((Int)->Unit)?=null,val members:((List<Member>)->Unit)?=null,val valid:()->Boolean={true},val dismiss:()->Unit,val memoryAccount:String="",val memoryTalker:String=""):VoiceForwardMiuixDialog.DialogHandle {var closed=false;override fun close(){if(!closed){closed=true;dismiss()}};override fun isShowing()=!closed;fun pick(i:Int){close();choice!!(i)};fun confirm(v:List<Member>){if(valid()){close();members!!(v)}}}
 val pages=mutableListOf<Page>()
 fun showEmojiChoices(a:android.app.Activity,onSelected:(Int)->Unit,onDismiss:()->Unit={}):VoiceForwardMiuixDialog.DialogHandle=Page(choice=onSelected,dismiss=onDismiss).also{pages+=it}
 fun showMembers(a:android.app.Activity,initialMembers:List<Member> = emptyList(),loadMembers:()->List<Member>,isValid:()->Boolean,confirmText:String="发送",onSelected:(List<Member>)->Unit,onDismiss:()->Unit={},memoryAccount:String="",memoryTalker:String=""):VoiceForwardMiuixDialog.DialogHandle=Page(members=onSelected,valid=isValid,dismiss=onDismiss,memoryAccount=memoryAccount,memoryTalker=memoryTalker).also{pages+=it}
}
''',
'Memory.kt':'''package t.mma.hooks.items.mentionextension
internal object MentionSelectionMemory {
 @JvmStatic fun load(c:android.content.Context,k:String,a:String,t:String):List<String>?=error("Memory belongs to the real UI, not runtime")
 @JvmStatic fun save(c:android.content.Context,k:String,a:String,t:String,u:List<String>):Boolean=error("Memory belongs to the real UI, not runtime")
}
''',
 'Locator.kt':'''package t.mma.hooks.items.emojiat
object EmojiAtSettings {const val ENABLE="enable";val prefs=android.content.Prefs();fun preferences(c:android.content.Context)=prefs}
internal class EmojiAtLocator(c:t.mma.hooks.core.FeatureContext){data class Modern(val gate:java.lang.reflect.Method,val entries:List<java.lang.reflect.Method>,val task:java.lang.reflect.Constructor<*>,val prepare:java.lang.reflect.Method,val dispatch:java.lang.reflect.Method,val scene:java.lang.reflect.Constructor<*>);data class Targets(val send:java.lang.reflect.Method,val storage:java.lang.reflect.Method,val scene:java.lang.reflect.Constructor<*>,val serialize:java.lang.reflect.Method,val talkerName:String="N0",val modern:Modern?=null);fun locate()=TARGET;companion object{val TARGET=Targets(Host::class.java.getDeclaredMethod("send",String::class.java,Any::class.java,Any::class.java,Any::class.java,Any::class.java,Integer.TYPE),Host::class.java.getDeclaredMethod("storage",Any::class.java),Host::class.java.getDeclaredConstructor(),Host::class.java.getDeclaredMethod("serialize"))}}
class Host {var sends=0;var arguments:List<Any?> = emptyList();fun send(t:String,e:Any?,m:Any?,id:Any?,x:Any?,i:Int){sends++;arguments=listOf(t,e,m,id,x,i)};fun storage(m:Any)=1L;fun serialize()=0}
''',
'Test.kt':'''package t.mma.hooks.items.emojiat
import android.os.Tasks
import android.view.Frames
import t.mma.hooks.api.core.WeChatApis as Api
import t.mma.hooks.core.*
import t.mma.ui.miuix.MentionSelectionDialogs as Ui
import de.robv.android.xposed.XC_MethodHook.MethodHookParam
fun main(){
 val app=android.app.Application();val a=android.app.Activity();Api.current=a
 val runtime=EmojiAtRuntime(FeatureContext(app));runtime.install();Tasks.drain();DexInstallScheduler.run()
 val target=EmojiAtLocator.TARGET;val host=Host();val emoji=Any();val ext=Any();val msg=Any()
 fun offer(){val p=MethodHookParam();p.thisObject=host;p.args=arrayOf("room@chatroom",emoji,msg,Any(),ext,7);HookRegistry.callbacks[target.send]!!.beforeHookedMethod(p);Tasks.drain()}
 // A paused but alive API candidate is not enough to acquire/show a request.
 offer();check(Ui.pages.isEmpty()&&host.sends==0)
 app.resume(a);Tasks.drain();val first=Ui.pages.last();first.pick(1);Tasks.drain();check(host.sends==0);Frames.drain()
 val members=Ui.pages.last();check(members!==first&&members.valid());check(members.memoryAccount=="self"&&members.memoryTalker=="room@chatroom");members.confirm(listOf(Ui.Member("bob","群B")));Tasks.drain()
 check(host.sends==1&&host.arguments[1]===emoji&&host.arguments[2]===msg&&host.arguments[4]===ext&&host.arguments[5]==7)
 members.members!!(listOf(Ui.Member("alice","群A")));check(host.sends==1)
 offer();Ui.pages.last().close();Tasks.drain();check(host.sends==1)
 offer();Ui.pages.last().pick(1);Tasks.drain();Frames.drain();Ui.pages.last().close();Tasks.drain();check(host.sends==1)
 // The picker scope remains captured if the account changes while it is open.
 offer();Ui.pages.last().pick(1);Tasks.drain();Frames.drain();val captured=Ui.pages.last()
 Api.self="new-account";check(captured.memoryAccount=="self"&&captured.memoryTalker=="room@chatroom"&&!captured.valid())
 captured.confirm(listOf(Ui.Member("bob","群B")));captured.members!!(listOf(Ui.Member("bob","群B")));Tasks.drain();check(host.sends==1)
 Api.self="self"
 // Account belongs to interception, not the later choice.
 offer();val oldAccount=Ui.pages.last();Api.self="new-account";oldAccount.pick(0);Tasks.drain();check(host.sends==1);Api.self="self"
 offer();val stale=Ui.pages.last();app.pause(a);Tasks.drain();val count=Ui.pages.size;offer();check(Ui.pages.size==count)
 stale.choice!!(0);check(host.sends==1)
 val b=android.app.Activity();Api.current=b;app.resume(b);Tasks.drain();Ui.pages.last().pick(0);Tasks.drain();check(host.sends==2)
 Ui.pages.last().close();Tasks.drain() // cancel the second queued request
 offer();val disabled=Ui.pages.last();EmojiAtSettings.prefs.toggle(false);Tasks.drain();disabled.choice!!(0);Frames.drain();check(host.sends==2)
 runtime.destroy();Tasks.drain();check(app.callbacks.isEmpty())
 println("PASS full EmojiAtRuntime: captured memory account/room, two-stage confirm only, selected callbacks, retained native objects, cancel both layers, duplicate suppression, paused-gap queue, host migration, account change, disable and destroy")
}
'''
}
def main():
 report=ROOT/'build/reports/emoji-member-runtime'; report.mkdir(parents=True,exist_ok=True)
 fixtures=report/'fixtures';fixtures.mkdir(exist_ok=True)
 for name,text in FIXTURES.items():(fixtures/name).write_text(text,encoding='utf-8')
 tool=next((p/'.toolchain' for p in ROOT.parents if (p/'.toolchain').is_dir()),None)
 lib=Path(os.environ.get('KOTLIN_LIB_DIR','/tmp/pl-kotlin-libs'))
 if not lib.is_dir() and tool:lib=tool/'folded-kotlin'
 java=shutil.which('java') or str(tool/'jdk-21.0.13+9/bin/java.exe')
 if tool:java=str(tool/'jdk-21.0.13+9/bin'/('java.exe' if os.name=='nt' else 'java'))
 std=next(lib.glob('kotlin-stdlib-*.jar'));jar=report/'runtime.jar'
 sources=[BASE/'hooks/items/emojiat'/n for n in ('EmojiAtRuntime.kt','EmojiAtState.kt','EmojiAtChoiceQueue.kt')]+[BASE/'hooks/core/IdleSerialExecutor.kt',*fixtures.glob('*.kt')]
 subprocess.run([java,'-Dfile.encoding=UTF-8','-cp',str(lib/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(jar),*map(str,sources)],check=True,timeout=120)
 subprocess.run([java,'-cp',os.pathsep.join((str(jar),str(std))),'t.mma.hooks.items.emojiat.TestKt'],check=True,timeout=30)
if __name__=='__main__':main()
