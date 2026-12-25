"""Compile complete production member Directory + Composer against explicit JVM collaborators.

The production files are compiled unmodified, never extracted or rewritten.
Android/host/view/dialog/sender APIs are deterministic synthetic fixtures; the actual
Type57 sender is covered separately by test_mention_all_pipeline.py.
"""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
FIXTURES = {
    'Outgoing.kt': '''package t.mma.hooks.api.message
object OutgoingAtMessageHook {var versionName="8.0.80";var versionCode=3220L;data class HostProfile(val talkerName:String="N0",val versionName:String,val versionCode:Long);fun hostProfile(c:t.mma.hooks.core.FeatureContext)=HostProfile(versionName=versionName,versionCode=versionCode)}
''',
    'Context.kt': '''package android.content
open class Context {open val applicationContext:Context get()=this}
open class ContextWrapper(val baseContext:Context):Context(){override val applicationContext get()=baseContext.applicationContext}
interface SharedPreferences {
 fun getBoolean(k:String,d:Boolean):Boolean
 fun registerOnSharedPreferenceChangeListener(l:OnSharedPreferenceChangeListener)
 fun unregisterOnSharedPreferenceChangeListener(l:OnSharedPreferenceChangeListener)
 fun interface OnSharedPreferenceChangeListener {fun onSharedPreferenceChanged(p:SharedPreferences,k:String?)}
}
class Prefs:SharedPreferences {
 var enabled=true;var textEnabled=false;val listeners=mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()
 override fun getBoolean(k:String,d:Boolean)=if(k=="text_enable")textEnabled else enabled
 override fun registerOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener){listeners+=l}
 override fun unregisterOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener){listeners-=l}
 fun toggle(value:Boolean){enabled=value;listeners.toList().forEach{it.onSharedPreferenceChanged(this,"enable")}}
 fun textMode(value:Boolean){textEnabled=value;if(value)enabled=false;listeners.toList().forEach{it.onSharedPreferenceChanged(this,"text_enable")}}
}
''',
    'Activity.kt': '''package android.app
import android.os.Bundle
open class Application:android.content.Context(){
 val callbacks=mutableListOf<ActivityLifecycleCallbacks>()
 fun registerActivityLifecycleCallbacks(c:ActivityLifecycleCallbacks){callbacks+=c}
 fun unregisterActivityLifecycleCallbacks(c:ActivityLifecycleCallbacks){callbacks-=c}
 interface ActivityLifecycleCallbacks {
  fun onActivityPaused(a:Activity);fun onActivityDestroyed(a:Activity)
  fun onActivityCreated(a:Activity,b:Bundle?);fun onActivityStarted(a:Activity);fun onActivityResumed(a:Activity)
  fun onActivityStopped(a:Activity);fun onActivitySaveInstanceState(a:Activity,b:Bundle)
 }
}
class Activity(app:Application):android.content.ContextWrapper(app){var isFinishing=false;var isDestroyed=false}
''',
    'Os.kt': '''package android.os
class Bundle
class Looper {companion object {
 val main=Looper();var current:Looper?=main
 fun getMainLooper()=main;fun myLooper()=current
}}
class Handler(l:Looper){fun post(r:Runnable):Boolean{Tasks.pending+=r;return true}}
object Tasks {val pending=mutableListOf<Runnable>();fun drain(){while(pending.isNotEmpty())pending.removeAt(0).run()}}
''',
    'View.kt': '''package android.view
open class View(val context:android.content.Context){
 class ListenerInfo {@JvmField var mOnLongClickListener:OnLongClickListener?=null}
 @JvmField val mListenerInfo=ListenerInfo()
 var isLongClickable=false
 fun interface OnLongClickListener {fun onLongClick(v:View):Boolean}
 fun setOnLongClickListener(l:OnLongClickListener?){mListenerInfo.mOnLongClickListener=l;if(l!=null)isLongClickable=true}
 fun performLongClick()=mListenerInfo.mOnLongClickListener?.onLongClick(this)==true
}
class ViewGroup(c:android.content.Context):View(c)
''',
    'Toast.kt': '''package android.widget
class Toast {fun show(){};companion object {const val LENGTH_SHORT=0;fun makeText(c:android.content.Context,t:String,d:Int)=Toast()}}
''',
    'Core.kt': '''package t.mma.hooks.core
class FeatureContext(val app:android.app.Application){fun hostContext():android.content.Context=app}
object DexInstallScheduler {
 val tickets=mutableListOf<Installation>()
 class Installation {var closed=false;var task:(()->Boolean)?=null
  fun schedule(f:()->Boolean){check(!closed);task=f};fun run()=task?.invoke();fun close(){closed=true;task=null}
 }
 fun installation(k:String,n:String)=Installation().also{tickets+=it}
}
''',
    'Bindings.kt': '''package t.mma.hooks.items.hideavatar
import android.view.View
import android.view.ViewGroup
object ChatAvatarBinding {
 data class Binding(val avatar:View,val mask:View?,val row:ViewGroup?,val message:Any,val username:String?)
 val subscribers=mutableMapOf<Any,(Binding)->Unit>()
 fun subscribe(c:t.mma.hooks.core.FeatureContext,o:Any,f:(Binding)->Unit):Boolean{subscribers[o]=f;return true}
 fun unsubscribe(o:Any){subscribers.remove(o)}
 fun emit(v:View,t:String,u:String,m:View?=null){val b=Binding(v,m,null,RowMessage(t),u);subscribers.values.toList().forEach{it(b)}}
 class RowMessage(val talker:String){fun N0()=talker}
}
''',
    'Sender.kt': '''package t.mma.hooks.items.hiddenat
object HiddenAtSettings {const val ENABLE="enable";const val TEXT_ENABLE="text_enable";fun preferences(c:android.content.Context)=Store.prefs;fun mode(p:android.content.SharedPreferences)=if(p.getBoolean(ENABLE,false))57 else if(p.getBoolean(TEXT_ENABLE,false))1 else 0}
object Store {val prefs=android.content.Prefs()}
internal class HiddenAtRuntime {
 data class Sent(val talker:String,val text:String,val users:List<String>,val textCard:Boolean)
 val sent=mutableListOf<Sent>()
 fun sendSelected(t:String,c:String,u:List<String>,textCard:Boolean=false):Boolean{sent+=Sent(t,c,u.toList(),textCard);return true}
}
''',
    'Utils.kt': '''package t.mma.utils
object HLog {fun e(s:String,t:Throwable){}}
object KavaReflector {
 fun readField(o:Any?,n:String):Any?=o?.let{runCatching{it.javaClass.getField(n).get(it)}.getOrNull()}
 fun invokeMethod(o:Any,n:String,vararg a:Any?):Any?=runCatching{o.javaClass.methods.first{it.name==n&&it.parameterCount==a.size}.invoke(o,*a)}.getOrNull()
}
''',
    'Apis.kt': '''package t.mma.hooks.api.core
object State {
 var self="self";var talker="room@chatroom";var raw:List<String>?=null;var fallback=listOf("alice")
 var roomQueries=0;var fallbackQueries=0;var nameQueries=0;val batches=mutableListOf<List<String>>()
 var names=mapOf("u1" to "群昵称");var switchAccount=false
}
object WeChatApis {fun contact()=Contact();fun chatPage():ChatPage?=ChatPage()}
class ChatPage {fun currentTalker()=State.talker}
class Contact {fun account():Account?=Account();fun contacts():Contacts?=Contacts();fun chatrooms():Chatrooms?=Chatrooms()}
class Account {fun selfWxId()=State.self}
data class Profile(val wxId:String,val nickname:String,val avatarUrl:String="",val avatarBackupUrl:String="")
class Chatrooms {fun getMemberIds(t:String):List<String>?{State.roomQueries++;return State.raw}}
class Contacts {
 fun getGroupMemberIds(t:String):List<String>{State.fallbackQueries++;return State.fallback}
 fun getGroupMemberRoomDisplayNames(t:String):Map<String,String>{State.nameQueries++;return State.names}
 fun getContactsByIds(ids:List<String>):List<Profile>{State.batches+=ids.toList();if(State.switchAccount)State.self="other";return ids.map{Profile(it,if(it=="u3")"" else "昵称-$it","avatar-$it","backup-$it")}}
}
''',
    'Draft.kt': '''package t.mma.hooks.items.mentionextension
import t.mma.ui.miuix.VoiceForwardMiuixDialog
class NativeMentionDraft(val valid:()->Boolean,val finish:()->Unit):VoiceForwardMiuixDialog.DialogHandle {
 companion object {
  var available=false;var last:NativeMentionDraft?=null
  fun install(c:t.mma.hooks.core.FeatureContext)=true
  fun capture(v:android.view.View,valid:()->Boolean,finish:()->Unit)=if(!available)null else NativeMentionDraft(valid,finish).also{last=it}
 }
 var resumed=false;var closed=false;var recipients=0;var label="";var send:((String)->Boolean)?=null
 fun resume(title:String,count:Int,submit:(String)->Boolean){check(!resumed&&valid());resumed=true;recipients=count;label=title;send=submit}
 override fun isShowing()=resumed&&!closed
 override fun close(){if(!closed){closed=true;finish()}}
}
''',
    'Dialogs.kt': '''package t.mma.ui.miuix
import android.app.Activity
object VoiceForwardMiuixDialog {interface DialogHandle {fun close();fun isShowing():Boolean}}
object MentionSelectionDialogs {
 data class Member(val id:String,val nickname:String,val avatarUrl:String="",val avatarBackupUrl:String="")
 class Session(val activity:Activity,val initial:List<Member>,val load:()->List<Member>,val valid:()->Boolean,
   val send:(String,List<Member>)->Boolean,val dismiss:()->Unit,
   val memoryAccount:String,val memoryTalker:String,val memoryKind:String,val composerTitle:String):VoiceForwardMiuixDialog.DialogHandle {
   var pick:((List<Member>)->Unit)?=null
   var showing=true
  override fun isShowing()=showing
  override fun close(){if(showing){showing=false;dismiss()}}
 }
 val sessions=mutableListOf<Session>()
 fun showComposer(activity:Activity,initialMembers:List<Member>,loadMembers:()->List<Member>,isValid:()->Boolean,
  onSend:(String,List<Member>)->Boolean,onDismiss:()->Unit,memoryAccount:String="",memoryTalker:String="",memoryKind:String="anonymous",composerTitle:String="匿名艾特",onNativeSelection:((List<Member>)->Unit)?=null):VoiceForwardMiuixDialog.DialogHandle=
  Session(activity,initialMembers,loadMembers,isValid,onSend,onDismiss,memoryAccount,memoryTalker,memoryKind,composerTitle).also{it.pick=onNativeSelection;sessions+=it}
}
''',
    'Memory.kt': '''package t.mma.hooks.items.mentionextension
internal object MentionSelectionMemory {
 @JvmStatic fun load(c:android.content.Context,k:String,a:String,t:String):List<String>?=error("Memory belongs to the real UI, not runtime")
 @JvmStatic fun save(c:android.content.Context,k:String,a:String,t:String,u:List<String>):Boolean=error("Memory belongs to the real UI, not runtime")
}
''',
    'Test.kt': '''package t.mma.hooks.items.hiddenat
import android.app.*
import android.os.*
import android.view.View
import t.mma.hooks.api.core.State
import t.mma.hooks.core.*
import t.mma.hooks.items.hideavatar.ChatAvatarBinding as Avatar
import t.mma.hooks.items.mentionextension.MentionMemberDirectory as Directory
import t.mma.hooks.items.mentionextension.NativeMentionDraft as Draft
import t.mma.ui.miuix.MentionSelectionDialogs as Ui
fun main(){
 // All eligible members remain selectable; only SQL IN batches are bounded.
 State.raw=(1..705).map{"u$it"}+listOf(" u1 ","self","filehelper","weixin","notify@all","room@chatroom","bad,id")
 val roster=Directory.load("room@chatroom")
 check(roster.size==705&&roster.last().id=="u705")
 check(State.batches.map{it.size}==listOf(200,200,200,105))
 check(roster[0].nickname=="群昵称"&&roster[1].nickname=="昵称-u2"&&roster[2].nickname=="u3")
 check(roster[0].avatarUrl=="avatar-u1"&&roster[0].avatarBackupUrl=="backup-u1")
 check(State.roomQueries==1&&State.fallbackQueries==0&&State.nameQueries==1)
 State.raw=emptyList();State.fallback=listOf("alice","alice","self")
 check(Directory.load("room@chatroom").map{it.id}==listOf("alice")&&State.fallbackQueries==1)
 check(runCatching{Directory.load("friend")}.isFailure)
 State.switchAccount=true;check(runCatching{Directory.load("room@chatroom")}.isFailure);State.switchAccount=false;State.self="self"
 for(id in listOf("self","", "filehelper","weixin","notify@all","announcement@all","r@chatroom","r@im.chatroom","a,b","a b","a<","a\\n"))check(!Directory.validId(id,"self"))
 println("PASS complete Directory: 705 visible, exact 200/200/200/105 batches, room-name/nickname/ID priority, avatars, dedup/self exclusion, fallback, account change")
 val app=Application();val activity=Activity(app);val sender=HiddenAtRuntime();val owner=HiddenAtComposerRuntime(FeatureContext(app),sender)
 owner.install();owner.install();check(Store.prefs.listeners.size==1&&app.callbacks.size==1)
 check(DexInstallScheduler.tickets.last().run()==true&&Avatar.subscribers.size==1)
 var nativeCalls=0;val native=View.OnLongClickListener{nativeCalls++;true};val avatar=View(activity)
 avatar.setOnLongClickListener(native);avatar.isLongClickable=false
 Avatar.emit(avatar,"friend","alice");check(avatar.mListenerInfo.mOnLongClickListener===native)
 val queries=State.roomQueries
 Avatar.emit(avatar,"room@chatroom","alice");check(State.roomQueries==queries)
 check(avatar.performLongClick());val first=Ui.sessions.last();check(first.initial.single().id=="alice"&&first.valid())
  check(first.memoryAccount=="self"&&first.memoryTalker=="room@chatroom")
 check(sender.sent.isEmpty());check(first.send("正文",listOf(Ui.Member("bob","鲍勃"))))
 check(sender.sent.single().users==listOf("bob")&&sender.sent.single().talker=="room@chatroom")
 State.talker="other@chatroom";check(!first.valid()&&!first.send("旧群",listOf(Ui.Member("alice","Alice"))))
 State.talker="room@chatroom";first.close()
 check(!first.valid()&&!first.send("已取消",listOf(Ui.Member("alice","Alice"))))
 check(sender.sent.size==1)
 check(avatar.performLongClick());val paused=Ui.sessions.last();State.self="other"
  check(paused.memoryAccount=="self"&&paused.memoryTalker=="room@chatroom"&&!paused.valid())
  State.self="self";app.callbacks.single().onActivityPaused(activity)
 check(!paused.showing&&!paused.valid()&&!paused.send("旧页面",listOf(Ui.Member("alice","Alice"))))
 // A private-chat row reusing this same view restores the native listener and flag.
 Avatar.emit(avatar,"friend","alice");check(avatar.mListenerInfo.mOnLongClickListener===native&&!avatar.isLongClickable)
 check(avatar.performLongClick()&&nativeCalls==1)
 Avatar.emit(avatar,"room@chatroom","alice");check(avatar.performLongClick());val stale=Ui.sessions.last()
 Looper.current=null;Store.prefs.toggle(false)
 check(!stale.valid()&&!stale.send("关停后",listOf(Ui.Member("alice","Alice"))))
 Store.prefs.toggle(true);check(DexInstallScheduler.tickets.last().run()==true)
 Looper.current=Looper.main
 // Rebind into the new generation before draining the queued old cleanup.
 Avatar.emit(avatar,"room@chatroom","bob");check(avatar.performLongClick());val fresh=Ui.sessions.last()
 Tasks.drain();check(fresh.showing&&fresh.valid()&&fresh.initial.single().id=="bob")
 check(fresh.memoryKind=="anonymous"&&fresh.composerTitle=="匿名艾特")
 Store.prefs.textMode(true)
 check(!fresh.showing&&!fresh.valid()&&!fresh.send("切换后旧回调",listOf(Ui.Member("alice","Alice"))))
 check(DexInstallScheduler.tickets.last().run()==true)
  // No native rebind or scrolling after switching: the same visible avatar works immediately.
  check(avatar.performLongClick());val textSession=Ui.sessions.last()
  check(textSession.initial.single().id=="bob")
 check(textSession.memoryKind=="text_hidden"&&textSession.composerTitle=="文本隐藏艾特")
 check(textSession.memoryAccount=="self"&&textSession.memoryTalker=="room@chatroom"&&textSession.valid())
 check(textSession.send("文本卡片",listOf(Ui.Member("bob","Bob"))))
 check(sender.sent.last().textCard&&sender.sent.last().text=="文本卡片"&&sender.sent.last().users==listOf("bob"))
 check(!sender.sent.first().textCard)
  textSession.close();Draft.available=true
  check(avatar.performLongClick());Ui.sessions.last().close();check(Draft.last?.resumed==false)
  check(avatar.performLongClick());val chosen=Ui.sessions.last();val draft=Draft.last!!
  val ids=mutableListOf(Ui.Member("alice","群昵称"),Ui.Member("bob","同名"));chosen.pick!!(ids);ids.clear()
  check(!draft.resumed&&sender.sent.size==2);chosen.close();check(draft.resumed&&draft.recipients==2&&sender.sent.size==2)
  check(draft.label=="文本隐藏艾特"&&draft.send!!("原生草稿")&&!draft.send!!("重复点击"));draft.close()
  check(sender.sent.last()==HiddenAtRuntime.Sent("room@chatroom","原生草稿",listOf("alice","bob"),true))
  check(avatar.performLongClick());val textStale=Ui.sessions.last();textStale.pick!!(textStale.initial);textStale.close()
  val staleDraft=Draft.last!!;check(staleDraft.isShowing())
  Store.prefs.toggle(true) // Conflicting restored flags prefer original mode.
  check(staleDraft.closed&&!staleDraft.send!!("失效"))
 check(!textStale.valid()&&!textStale.showing)
 check(DexInstallScheduler.tickets.last().run()==true)
  check(avatar.performLongClick());val finalSession=Ui.sessions.last()
  check(finalSession.memoryKind=="anonymous"&&finalSession.composerTitle=="匿名艾特")
  finalSession.pick!!(finalSession.initial);finalSession.close();val last=Draft.last!!
  check(last.label=="匿名艾特"&&last.send!!(""));check(sender.sent.last()==HiddenAtRuntime.Sent("room@chatroom","",listOf("bob"),false))
  owner.destroy();owner.destroy();Tasks.drain()
  check(last.closed&&!last.send!!("关闭"));println("PASS native selection: resume after dismissal only, immutable recipient IDs, cancel, no auto-send, empty text, mode change, single submit, destroy")
 check(!finalSession.showing&&!finalSession.valid()&&Avatar.subscribers.isEmpty()&&app.callbacks.isEmpty()&&Store.prefs.listeners.isEmpty())
  check(avatar.mListenerInfo.mOnLongClickListener===native&&!avatar.isLongClickable)
  // Initially OFF still remembers exact row bindings, without replacing native handlers.
  Store.prefs.enabled=false;Store.prefs.textEnabled=false
  val off=HiddenAtComposerRuntime(FeatureContext(app),sender);off.install()
  check(DexInstallScheduler.tickets.last().run()==true&&Avatar.subscribers.size==1)
  Avatar.emit(avatar,"room@chatroom","alice")
  check(avatar.mListenerInfo.mOnLongClickListener===native&&!avatar.isLongClickable)
  val offNative=nativeCalls;check(avatar.performLongClick()&&nativeCalls==offNative+1)
  Store.prefs.textMode(true);check(avatar.performLongClick());val reopened=Ui.sessions.last()
  check(reopened.valid()&&reopened.memoryKind=="text_hidden"&&reopened.initial.single().id=="alice")
  Store.prefs.textMode(false)
  check(!reopened.valid()&&!reopened.showing&&avatar.mListenerInfo.mOnLongClickListener===native&&!avatar.isLongClickable)
  // Recycled rows continue updating while OFF, including private-chat restoration.
  Avatar.emit(avatar,"friend","bob");Store.prefs.toggle(true)
  check(avatar.mListenerInfo.mOnLongClickListener===native)
  Store.prefs.toggle(false);Avatar.emit(avatar,"room@chatroom","bob");Store.prefs.toggle(true)
  check(avatar.performLongClick()&&Ui.sessions.last().initial.single().id=="bob")
  val replacement=View.OnLongClickListener{true};avatar.setOnLongClickListener(replacement)
  Store.prefs.textMode(true);check(avatar.mListenerInfo.mOnLongClickListener===replacement)
  off.destroy();check(avatar.mListenerInfo.mOnLongClickListener===replacement)
  // Existing 8.0.78 behavior is retained, not silently moved onto the new branch.
  t.mma.hooks.api.message.OutgoingAtMessageHook.versionName="8.0.78"
  t.mma.hooks.api.message.OutgoingAtMessageHook.versionCode=3180
  Store.prefs.enabled=false;Store.prefs.textEnabled=false
  val legacy=HiddenAtComposerRuntime(FeatureContext(app),sender);legacy.install()
  check(Avatar.subscribers.isEmpty())
  Store.prefs.toggle(true);check(DexInstallScheduler.tickets.last().run()==true)
  Avatar.emit(avatar,"room@chatroom","alice");Store.prefs.textMode(true)
  check(avatar.mListenerInfo.mOnLongClickListener===replacement)
  check(DexInstallScheduler.tickets.last().run()==true);legacy.destroy()
  println("PASS 8080 visible-avatar mode/OFF/ON transitions without rebind, disabled row recycling, native replacement ownership, legacy 8078 lifecycle retained")
 println("PASS complete Composer: captured memory account/room, private passthrough, no roster work on bind, selected-only send, account/group change/cancel/pause/disable stale callbacks, old-generation cleanup preserves fresh session, native listener/flag restore, idempotent cleanup")
}
''',
}


def main():
    toolchain = next((parent / '.toolchain' for parent in (ROOT, *ROOT.parents)
                      if (parent / '.toolchain').is_dir()), None)
    configured = os.environ.get('KOTLIN_LIB_DIR') or os.environ.get('VOICE_TEST_KOTLIN_LIB')
    if configured:
        lib = Path(configured)
    elif Path('/tmp/pl-kotlin-libs').is_dir():
        lib = Path('/tmp/pl-kotlin-libs')
    elif toolchain:
        lib = next((toolchain / 'gradle-home/wrapper/dists/gradle').glob('*/gradle-*/lib'))
    else:
        raise FileNotFoundError('Set KOTLIN_LIB_DIR to the cached Kotlin compiler JAR directory')
    java = os.environ.get('VOICE_TEST_JAVA')
    if not java and os.environ.get('JAVA_HOME'):
        java = str(Path(os.environ['JAVA_HOME']) / 'bin' / ('java.exe' if os.name == 'nt' else 'java'))
    java = java or shutil.which('java') or (str(toolchain / 'jdk-21.0.13+9/bin/java.exe') if toolchain else 'java')
    stdlib = next(lib.glob('kotlin-stdlib-[0-9]*.jar'))
    reports = ROOT / 'build/reports/mention-member-runtime'
    reports.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=reports) as td:
        tmp = Path(td)
        for name, text in FIXTURES.items():
            (tmp / name).write_text(text, encoding='utf-8')
        production = ROOT / 'app/src/main/java/t/mma/hooks/items'
        sources = [production / 'hiddenat/HiddenAtComposerRuntime.kt',
                   production / 'mentionextension/MentionMemberDirectory.kt']
        jar = tmp / 'test.jar'
        subprocess.run([str(java), '-Xmx512m', '-cp', str(lib / '*'),
                        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                        '-classpath', str(stdlib), '-d', str(jar), *map(str, sources),
                        *map(str, tmp.glob('*.kt'))], check=True, timeout=120)
        subprocess.run([str(java), '-cp', os.pathsep.join((str(jar), str(stdlib))),
                        't.mma.hooks.items.hiddenat.TestKt'], check=True, timeout=30)


if __name__ == '__main__':
    main()
