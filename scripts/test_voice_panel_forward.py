"""Compile/run the complete panel forwarder and shared repository, without Gradle/messages.
Android, contact/voice APIs and picker are synthetic edges; the production Kotlin
forwarder, repository, send policy and contact/label models run unchanged. No source
rewriting or actual WeChat API is loaded. Override VOICE_TEST_JAVA and
VOICE_TEST_KOTLIN_LIB (or KOTLIN_LIB_DIR) for another JDK/Kotlin installation.
"""
from pathlib import Path
from test_voice_panel_encrypted import audio_model
import hashlib
import os
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
TOOLCHAIN = ROOT.parents[1] / '.toolchain'
JAVA = (os.environ.get('VOICE_TEST_JAVA') or
        (str(Path(os.environ['JAVA_HOME']) / 'bin' / ('java.exe' if os.name == 'nt' else 'java'))
         if os.environ.get('JAVA_HOME') else None) or shutil.which('java') or
        str(TOOLCHAIN / 'jdk-21.0.13+9/bin/java.exe'))
lib_override = os.environ.get('VOICE_TEST_KOTLIN_LIB') or os.environ.get('KOTLIN_LIB_DIR')
LIB = Path(lib_override) if lib_override else next((TOOLCHAIN / 'gradle-home/wrapper/dists/gradle').glob('*/gradle-*/lib'))
STDLIB = next(LIB.glob('kotlin-stdlib-[0-9]*.jar'))
BASE = ROOT / 'app/src/main/java/t/mma'
SOURCES = [BASE / name for name in (
    'hooks/items/voicepreview/VoicePanelForwarder.kt',
    'hooks/items/selectedmessages/SelectedMessageContactRepository.kt',
    'hooks/items/selectedmessages/ForwardSendPolicy.kt',
    'hooks/api/model/WeChatContact.kt',
    'hooks/api/model/ContactLabelBean.kt',
)]

STUBS = {
'Context.kt': '''package android.content
open class Context
''',
'Activity.kt': '''package android.app
import android.os.Bundle
import android.os.Looper
class Application {
 interface ActivityLifecycleCallbacks {
  fun onActivityCreated(activity:Activity,state:Bundle?)
  fun onActivityStarted(activity:Activity)
  fun onActivityResumed(activity:Activity)
  fun onActivityPaused(activity:Activity)
  fun onActivityStopped(activity:Activity)
  fun onActivitySaveInstanceState(activity:Activity,state:Bundle)
  fun onActivityDestroyed(activity:Activity)
 }
 val callbacks=linkedSetOf<ActivityLifecycleCallbacks>()
 fun registerActivityLifecycleCallbacks(callback:ActivityLifecycleCallbacks) {
  check(Looper.myLooper()===Looper.getMainLooper());check(callbacks.add(callback))
 }
 fun unregisterActivityLifecycleCallbacks(callback:ActivityLifecycleCallbacks) {
  check(Looper.myLooper()===Looper.getMainLooper());check(callbacks.remove(callback))
 }
 fun destroy(activity:Activity) {
  activity.isDestroyed=true;callbacks.toList().forEach{it.onActivityDestroyed(activity)}
 }
}
class Activity:android.content.Context() {
 @Volatile var isFinishing=false;@Volatile var isDestroyed=false
 val application=Application()
}
''',
'Os.kt': '''package android.os
import java.util.concurrent.ConcurrentLinkedQueue
class Bundle
class Looper private constructor() {
 companion object {
  private val main=Looper();private val owner=Thread.currentThread()
  fun getMainLooper()=main
  fun myLooper():Looper?=if(Thread.currentThread()===owner)main else null
 }
}
class Handler(looper:Looper) {
 fun post(task:Runnable):Boolean {queue.add(task);return true}
 companion object {
  private val queue=ConcurrentLinkedQueue<Runnable>()
  fun drain() {check(Looper.myLooper()===Looper.getMainLooper());while(true)(queue.poll()?:return).run()}
 }
}
''',
'Text.kt': '''package android.text
object TextUtils {fun isEmpty(value:CharSequence?)=value.isNullOrEmpty()}
''',
'Toast.kt': '''package android.widget
import android.os.Looper
class Toast(private val value:String) {
 fun show(){check(Looper.myLooper()===Looper.getMainLooper());messages+=value}
 companion object {
  const val LENGTH_SHORT=0;val messages=mutableListOf<String>()
  fun makeText(context:android.content.Context,value:String,length:Int)=Toast(value)
 }
}
''',
'Contact.kt': '''package t.mma.hooks.api.contact
import t.mma.hooks.api.model.WeChatContact
import t.mma.hooks.api.model.ContactLabelBean
import android.os.Looper
class WeChatContactApi {
 @Volatile var isAvailable=true
 @Volatile var query:()->Unit={}
 @Volatile var queries=0
 @Volatile var pickerFailure=false
 var friends=listOf(contact("friend"),contact("friend"),contact(""))
 var officials=listOf(contact("gh_official"))
 var groups=listOf(contact("room@chatroom"))
 fun getContactLabelList():List<ContactLabelBean> {
  check(Looper.myLooper()==null){"Contacts queried on main"};queries++;query()
  return listOf(ContactLabelBean("label","同事",listOf("friend")))
 }
 fun getPickerContacts():List<WeChatContact> {check(!pickerFailure){"synthetic contact failure"};return friends}
 fun getPickerOfficialAccounts()=officials
 fun getPickerGroups()=groups
 companion object {
  fun contact(id:String)=WeChatContact(id,"昵称:$id","alias:$id","备注:$id","avatar:$id","backup:$id","","","",0,1)
 }
}
''',
'Conversation.kt': '''package t.mma.hooks.api.conversation
class WeChatConversationApi {fun getRecentConversationUsernames(limit:Int)=listOf("room@chatroom","friend")}
''',
'Api.kt': '''package t.mma.hooks.api.core
import t.mma.hooks.api.contact.WeChatContactApi
import t.mma.hooks.api.conversation.WeChatConversationApi
import t.mma.hooks.api.media.WeChatVoiceApi
object WeChatApis {
 @Volatile var contactsApi:WeChatContactApi?=WeChatContactApi()
 @Volatile var voice:WeChatVoiceApi?=WeChatVoiceApi()
 @Volatile var mediaAvailable=true
 fun contact()=this
 fun contacts()=contactsApi
 fun conversations()=WeChatConversationApi()
 fun media():Media?=if(mediaAvailable)Media() else null
}
class Media {fun voices()=WeChatApis.voice}
''',
'Voice.kt': '''package t.mma.hooks.api.media
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import android.os.Looper
class WeChatVoiceApi {
 data class Send(val target:String,val path:String,val duration:Int,val nano:Long,val bytes:List<Byte>)
 val sends=CopyOnWriteArrayList<Send>()
 @Volatile var ready=true
 @Volatile var result=true
 @Volatile var failure=false
 @Volatile var readiness:()->Unit={}
 @Volatile var sending:()->Unit={}
 fun canSendSilently():Boolean {check(Looper.myLooper()==null);readiness();return ready}
 fun send(target:String,path:String,duration:Int):Boolean {
  check(Looper.myLooper()==null){"Send called on main"}
  sends+=Send(target,path,duration,System.nanoTime(),File(path).readBytes().toList())
  sending();check(!failure){"synthetic send exception"};return result
 }
}
''',
'Ui.kt': '''package t.mma.ui.miuix
import android.app.Activity
import android.os.Looper
import t.mma.hooks.api.model.WeChatContact
fun WeChatContact.pickerDisplayName(group:Boolean)=displayName()
object VoiceForwardMiuixDialog {
 interface DialogHandle {fun close();fun isShowing():Boolean}
 data class ContactItem(
  val id:String,val label:String,val group:Boolean,val avatarUrl:String="",
  val avatarBackupUrl:String="",val labels:List<String> = emptyList(),
  val official:Boolean=false,val searchAliases:List<String> = emptyList()
 )
 class Picker(
  val activity:Activity,val contacts:List<ContactItem>,val confirm:(List<ContactItem>)->Unit,
  val dismiss:()->Unit,val request:(()->Unit)?
 ):DialogHandle {
  var showing=true
  override fun close(){if(showing){showing=false;dismiss()}}
  override fun isShowing()=showing
  fun select(targets:List<ContactItem>){request?.invoke();close();late.add{confirm(targets)}}
 }
 val pickers=mutableListOf<Picker>();val late=mutableListOf<()->Unit>()
 var failShow=false;var emptyHandle=false
 fun showContacts(
  activity:Activity,contacts:List<ContactItem>,onConfirm:(List<ContactItem>)->Unit,
  onDismiss:()->Unit,title:String="选择转发对象",confirmText:String="发送",
  showGroupFilter:Boolean=true,onConfirmRequest:(()->Unit)?=null,
  initialSelectedIds:Set<String> = emptySet(),allowEmpty:Boolean=false,
  singleSelection:Boolean=false,showClearSelectionAction:Boolean=false,maxSelection:Int=Int.MAX_VALUE,
  preparedConversationGroups:List<Any>?=null
 ):DialogHandle {
  check(Looper.myLooper()===Looper.getMainLooper()){ "Picker shown off main" }
  check(!failShow){"synthetic picker exception"}
  return Picker(activity,contacts,onConfirm,onDismiss,onConfirmRequest).also{
   pickers+=it;if(emptyHandle)it.close()
  }
 }
 fun confirmPending(){val tasks=late.toList();late.clear();tasks.forEach{it()}}
}
''',
'Test.kt': '''package t.mma.hooks.items.voicepreview
import android.app.Activity
import android.os.Handler
import android.widget.Toast
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.contact.WeChatContactApi
import t.mma.hooks.api.media.WeChatVoiceApi
import t.mma.hooks.items.selectedmessages.ForwardSendPolicy
import t.mma.hooks.items.selectedmessages.SelectedMessageContactRepository
import t.mma.ui.miuix.VoiceForwardMiuixDialog as Picker
import t.mma.ui.miuix.VoicePanelAudio

private fun await(label:String,predicate:()->Boolean) {
 val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(4)
 while(System.nanoTime()<deadline){Handler.drain();if(predicate())return;Thread.sleep(2)}
 Handler.drain();check(predicate()){ "Timeout: $label" }
}
private fun idle(duration:Long=80) {
 val end=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(duration)
 while(System.nanoTime()<end){Handler.drain();Thread.sleep(2)}
 Handler.drain()
}
private fun checkNoResources(activity:Activity) {
 await("lifecycle cleanup"){activity.application.callbacks.isEmpty()}
 val probe=SelectedMessageContactRepository.openSession()
 check(probe.cached(false)==null){"repository session leak"};probe.close()
}
private class Fixture(val source:File) : AutoCloseable {
 val activity=Activity();val contacts=WeChatContactApi();val voice=WeChatVoiceApi()
 val errors=mutableListOf<String>();val forwarder:VoicePanelForwarder
 init {
  Handler.drain();Picker.pickers.clear();Picker.late.clear();Picker.failShow=false;Picker.emptyHandle=false
  Toast.messages.clear();WeChatApis.contactsApi=contacts;WeChatApis.voice=voice;WeChatApis.mediaAvailable=true
  forwarder=VoicePanelForwarder{s,_->synchronized(errors){errors+=s}}
  check(contacts.queries==0&&Picker.pickers.isEmpty()&&activity.application.callbacks.isEmpty())
 }
 fun forward(path:String=source.path,duration:Int=1789)=forwarder.forward(activity,path,duration)
 fun picker():Picker.Picker {await("picker"){Picker.pickers.isNotEmpty()};return Picker.pickers.single()}
 fun toast(text:String) {await("toast $text"){Toast.messages.any{it.contains(text)}}}
 override fun close(){forwarder.close();forwarder.close();Handler.drain();checkNoResources(activity)}
}
fun main(args:Array<String>) {
 val root=File(args[0]);root.mkdirs()
 val source=File(root,"original voice.amr");source.writeBytes("\\u0002#!SILK_V3原始语音".toByteArray())
 val original=source.readBytes().toList()
 // Confirmation uses actual picker ordering: request -> dismiss -> next-frame callback.
 Fixture(source).use { f ->
  f.forward();val p=f.picker();check(f.contacts.queries==1&&f.voice.sends.isEmpty())
  check(p.contacts.map{it.id}==listOf("room@chatroom","friend"))
  check(p.contacts.none{it.official});check(p.contacts.last().labels==listOf("同事"))
  repeat(4){f.forward()};idle();check(Picker.pickers.size==1&&f.contacts.queries==1)
  val friend=p.contacts.last();val room=p.contacts.first()
  p.select(listOf(friend,friend,Picker.ContactItem("","",false),Picker.ContactItem("unknown","",false),Picker.ContactItem("gh_official","",false),room))
  check(f.voice.sends.isEmpty()&&f.activity.application.callbacks.size==1)
  repeat(3){f.forward()};check(Picker.pickers.size==1)
  Picker.confirmPending();p.confirm(listOf(room)) // stale/repeated confirm is consumed once
  f.toast("语音转发完成: 2/2")
  check(f.voice.sends.map{it.target}==listOf("friend","room@chatroom"))
  check(f.voice.sends.all{it.path==source.path&&it.duration==1789&&it.bytes==original})
  val interval=TimeUnit.NANOSECONDS.toMillis(f.voice.sends[1].nano-f.voice.sends[0].nano)
  check(interval>=ForwardSendPolicy.MIN_SEND_INTERVAL_MS){"Send interval=$interval"}
  checkNoResources(f.activity)
 }
 check(source.readBytes().toList()==original)
 println("PASS lazy load, main-thread picker, background API, exact original path/duration, whitelist/dedupe, confirm ordering and send interval")

 Fixture(source).use { f ->
  f.forward();val p=f.picker();p.close();p.request?.invoke();p.confirm(p.contacts)
  idle();check(f.voice.sends.isEmpty());checkNoResources(f.activity)
  f.forward(duration=2244);val second=run{await("second picker"){Picker.pickers.size==2};Picker.pickers.last()}
  second.select(second.contacts.take(1));Picker.confirmPending();f.toast("语音转发成功")
  check(f.voice.sends.single().duration==2244)
 }
 println("PASS cancel sends zero, stale picker callback rejected and same owner remains reusable")

 // Block the real repository query; repeated clicks must coalesce and close/destroy
 // must close its session even while host contact retrieval is still finishing.
 for(destroy in listOf(false,true)) {
  Fixture(source).use { f ->
   val entered=CountDownLatch(1);val release=CountDownLatch(1);val exited=CountDownLatch(1)
   f.contacts.query={entered.countDown();try{while(!release.await(10,TimeUnit.MILLISECONDS))Unit}catch(_:InterruptedException){release.await(3,TimeUnit.SECONDS)};exited.countDown()}
   f.forward();check(entered.await(3,TimeUnit.SECONDS));repeat(8){f.forward()}
   check(f.contacts.queries==1&&Picker.pickers.isEmpty())
   if(destroy)f.activity.application.destroy(f.activity) else f.forwarder.close()
   release.countDown();check(exited.await(3,TimeUnit.SECONDS));idle()
   check(Picker.pickers.isEmpty()&&f.voice.sends.isEmpty());checkNoResources(f.activity)
  }
 }
 println("PASS delayed contact load plus close/Activity destroy, duplicate-load prevention and no late picker/send")

 // If loading finishes while the main queue is occupied, teardown wins over its queued show.
 Fixture(source).use { f ->
  val queried=CountDownLatch(1);f.contacts.query={queried.countDown()}
  f.forward();check(queried.await(3,TimeUnit.SECONDS))
  val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3)
  var cached=false
  while(System.nanoTime()<deadline&&!cached) {
   val probe=SelectedMessageContactRepository.openSession();cached=probe.cached(false)!=null;probe.close()
   if(!cached)Thread.sleep(2)
  }
  check(cached);check(Picker.pickers.isEmpty());f.forwarder.close();Handler.drain()
  check(Picker.pickers.isEmpty()&&f.voice.sends.isEmpty());checkNoResources(f.activity)
 }
 // Destroy during a delayed readiness recheck must prevent the subsequent new send.
 Fixture(source).use { f ->
  f.forward();val p=f.picker();val entered=CountDownLatch(1);val release=CountDownLatch(1)
  f.voice.readiness={entered.countDown();release.await(3,TimeUnit.SECONDS)}
  p.select(p.contacts);Picker.confirmPending();check(entered.await(3,TimeUnit.SECONDS))
  f.activity.application.destroy(f.activity);release.countDown();idle()
  check(f.voice.sends.isEmpty());checkNoResources(f.activity)
 }
 println("PASS teardown beats queued main-thread picker and delayed API readiness before send")

 for(destroy in listOf(false,true)) {
  Fixture(source).use { f ->
   f.forward();val p=f.picker();p.select(p.contacts)
   if(destroy)f.activity.application.destroy(f.activity) else f.forwarder.close()
   Picker.confirmPending();p.confirm(p.contacts);idle()
   check(f.voice.sends.isEmpty());checkNoResources(f.activity)
  }
 }
 Fixture(source).use { f ->
  f.forward();val p=f.picker();f.forwarder.close();check(!p.showing)
  p.select(p.contacts);Picker.confirmPending();idle();check(f.voice.sends.isEmpty())
  f.forward();idle();check(Picker.pickers.size==1)
 }
 println("PASS closed/destroyed picker and delayed confirm cancellation; repeated close and post-close forward")

 // Source errors are specific and occur before loading contacts or showing a picker.
 val missing=File(root,"missing.amr")
 val empty=File(root,"empty.amr").also{it.writeBytes(byteArrayOf())}
 for((path,duration,message) in listOf(
  Triple("",1789,"路径为空"),Triple(missing.path,1789,"已丢失"),
  Triple(source.path,0,"时长无效"),Triple(source.path,-1,"时长无效"),
  Triple(empty.path,1789,"文件为空"),Triple(root.path,1789,"已丢失")
 )) {
  Fixture(source).use { f ->
   f.forward(path,duration);f.toast(message)
   check(f.contacts.queries==0&&Picker.pickers.isEmpty()&&f.voice.sends.isEmpty());checkNoResources(f.activity)
  }
 }
 Fixture(source).use { f ->
  val transient=File(root,"transient.amr").also{it.writeBytes(source.readBytes())}
  f.forward(transient.path);val p=f.picker();check(transient.delete())
  p.select(p.contacts);Picker.confirmPending();f.toast("已丢失");check(f.voice.sends.isEmpty())
 }
 println("PASS blank/missing/empty source, invalid duration and original disappearance after picker")

 for(mode in 0..2) {
  Fixture(source).use { f ->
   when(mode){0->WeChatApis.mediaAvailable=false;1->WeChatApis.voice=null;2->f.voice.ready=false}
   f.forward();f.toast("API 未就绪")
   check(f.contacts.queries==0&&Picker.pickers.isEmpty()&&f.voice.sends.isEmpty())
  }
 }
 Fixture(source).use { f ->
  f.forward();val p=f.picker();f.voice.ready=false;p.select(p.contacts);Picker.confirmPending()
  f.toast("API 未就绪");check(f.voice.sends.isEmpty())
 }
 for(throws in listOf(false,true)) {
  Fixture(source).use { f ->
   f.voice.result=false;f.voice.failure=throws;f.forward();val p=f.picker()
   p.select(p.contacts.take(1));Picker.confirmPending();f.toast(if(throws)"发送失败" else "转发失败")
   check(f.voice.sends.size==1);checkNoResources(f.activity)
  }
 }
 Fixture(source).use { f ->
  f.voice.readiness={error("synthetic readiness failure")};f.forward();f.toast("联系人加载失败")
  check(Picker.pickers.isEmpty()&&f.voice.sends.isEmpty())
 }
 println("PASS media/voice/API not ready initially and after confirm, false/throw send failures and readiness exception cleanup")

 for(mode in 0..3) {
  Fixture(source).use { f ->
   when(mode){
    0->f.contacts.pickerFailure=true
    1->{f.contacts.friends=emptyList();f.contacts.groups=emptyList()}
    2->Picker.failShow=true
    3->Picker.emptyHandle=true
   }
   f.forward()
   if(mode<3)f.toast(when(mode){0->"联系人加载失败";1->"没有可用";else->"选择器打开失败"})
   else await("empty handle cleanup"){f.activity.application.callbacks.isEmpty()}
   check(f.voice.sends.isEmpty());checkNoResources(f.activity)
  }
 }
 Fixture(source).use { f ->
  f.forward();val p=f.picker();p.select(listOf(Picker.ContactItem("unknown","",false)))
  Picker.confirmPending();f.toast("没有有效");check(f.voice.sends.isEmpty())
 }
 println("PASS contact/picker failures, empty contacts/handle, forged-only selections and session/dialog/lifecycle release")

 // The original panel need not exist. A whole batch owns only this explicit action;
 // destroy/close during its interval prevents every remaining target and unblocks promptly.
 for(destroy in listOf(false,true)) {
  Fixture(source).use { f ->
   f.forward();val p=f.picker();p.select(p.contacts);Picker.confirmPending()
   await("first send"){f.voice.sends.size==1}
   if(destroy)f.activity.application.destroy(f.activity) else f.forwarder.close()
   idle(ForwardSendPolicy.MIN_SEND_INTERVAL_MS+80)
   check(f.voice.sends.size==1);checkNoResources(f.activity)
  }
 }
 // A send already entered may finish after destroy, but no new target/source may start.
 Fixture(source).use { f ->
  val entered=CountDownLatch(1);val release=CountDownLatch(1)
  f.voice.sending={entered.countDown();release.await(3,TimeUnit.SECONDS)}
  f.forward();val p=f.picker();p.select(p.contacts);Picker.confirmPending()
  check(entered.await(3,TimeUnit.SECONDS));f.activity.application.destroy(f.activity)
  release.countDown();idle(ForwardSendPolicy.MIN_SEND_INTERVAL_MS+80)
  check(f.voice.sends.size==1&&f.voice.sends.single().path==source.path);checkNoResources(f.activity)
 }
 println("PASS close/Activity destroy during batch wait/in-flight send, no remaining target and no original deletion")

 Fixture(source).use { f ->
  f.activity.isFinishing=true;f.forward();f.activity.isFinishing=false
  f.activity.isDestroyed=true;f.forward();idle()
  check(f.contacts.queries==0&&Picker.pickers.isEmpty()&&f.voice.sends.isEmpty())
 }
 Fixture(source).use { f ->
  val other=File(root,"other.amr").also{it.writeText("different original")}
  f.forward();val p=f.picker();f.forward(other.path,9999)
  p.select(p.contacts.take(1));Picker.confirmPending();f.toast("语音转发成功")
  check(f.voice.sends.single().path==source.path&&f.voice.sends.single().duration==1789)
  checkNoResources(f.activity);Toast.messages.clear()
  f.forward(other.path,9999);await("next source picker"){Picker.pickers.size==2}
  val next=Picker.pickers.last();next.select(next.contacts.takeLast(1));Picker.confirmPending();f.toast("语音转发成功")
  check(f.voice.sends.last().path==other.path&&f.voice.sends.last().duration==9999)
 }
  check(source.exists()&&source.readBytes().toList()==original)
  println("PASS invalid activities, concurrent click source isolation, next-operation source exactness and original bytes unchanged")

  // Selected encrypted tracks are session-owned, unlike the historical host original.
  // Operation lease must bridge picker and a synchronous native send after panel closure.
  for(destroy in listOf(false,true)) {
   val owned=File(root,"owned-$destroy.amr").apply { writeBytes(source.readBytes()) }
   Fixture(owned).use { f ->
    val leases=java.util.concurrent.atomic.AtomicInteger(0);val closed=java.util.concurrent.atomic.AtomicBoolean(false)
    val released=CountDownLatch(1)
    val selected=VoicePanelAudio(owned.path,owned.path,1234,"SILK",24000,owned.length(),retain={
     check(!closed.get()||leases.get()>0);leases.incrementAndGet()
     val once=java.util.concurrent.atomic.AtomicBoolean(false)
     AutoCloseable { if(once.compareAndSet(false,true)&&leases.decrementAndGet()==0&&closed.get()){owned.delete();released.countDown()} }
    })
    val bridge=selected.retain();closed.set(true)
    f.forwarder.forward(f.activity,selected);bridge.close()
    val p=f.picker();check(owned.exists()&&leases.get()==1)
    val entered=CountDownLatch(1);val resume=CountDownLatch(1);val consumed=CountDownLatch(1)
    f.voice.sending={entered.countDown();while(resume.count>0){try{resume.await(3,TimeUnit.SECONDS)}catch(_:InterruptedException){}}
     check(owned.readBytes().toList()==original);consumed.countDown()}
    p.select(p.contacts);Picker.confirmPending();check(entered.await(3,TimeUnit.SECONDS))
    if(destroy)f.activity.application.destroy(f.activity) else f.forwarder.close()
    check(owned.exists()&&leases.get()==1) { "in-flight send lost session-owned selected track" }
    resume.countDown();check(consumed.await(3,TimeUnit.SECONDS));check(released.await(3,TimeUnit.SECONDS))
    Handler.drain();check(!owned.exists()&&leases.get()==0&&f.voice.sends.size==1)
   }
  }
  val cancelledOwned=File(root,"owned-cancel.amr").apply { writeBytes(source.readBytes()) }
  Fixture(cancelledOwned).use { f ->
   val release=java.util.concurrent.atomic.AtomicInteger()
   val selected=VoicePanelAudio(cancelledOwned.path,cancelledOwned.path,1234,"SILK",24000,cancelledOwned.length(),retain={AutoCloseable{release.incrementAndGet();cancelledOwned.delete()}})
   f.forwarder.forward(f.activity,selected);val p=f.picker();check(cancelledOwned.exists())
   p.close();Handler.drain();check(!cancelledOwned.exists()&&release.get()==1&&f.voice.sends.isEmpty())
  }
   println("PASS selected-track lease: panel-close bridge through picker, in-flight send close/destroy preserves source until consumer exits, cancel releases once")
  // 8080 floating callers bind an account guard; legacy overloads above retain their original behavior.
  for(stage in listOf("before-load","picking","after-confirm","readiness")) {
   Fixture(source).use { f ->
    val valid=java.util.concurrent.atomic.AtomicBoolean(stage!="before-load")
    val releases=java.util.concurrent.atomic.AtomicInteger()
    val selected=VoicePanelAudio(source.path,source.path,1234,"SILK",24000,source.length(),retain={AutoCloseable{releases.incrementAndGet()}})
    f.forwarder.forward(f.activity,selected){valid.get()}
    if(stage!="before-load") {
     val p=f.picker()
     when(stage) {
      "picking" -> {valid.set(false);f.forwarder.cancelPending();check(!p.showing);p.select(p.contacts);Picker.confirmPending()}
      "after-confirm" -> {p.select(p.contacts);valid.set(false);Picker.confirmPending()}
      "readiness" -> {
       val entered=CountDownLatch(1);val resume=CountDownLatch(1)
       f.voice.readiness={entered.countDown();resume.await(3,TimeUnit.SECONDS)}
       p.select(p.contacts);Picker.confirmPending();check(entered.await(3,TimeUnit.SECONDS))
       valid.set(false);f.forwarder.cancelPending();resume.countDown()
      }
     }
    }
    idle();check(f.voice.sends.isEmpty()){stage};check(releases.get()==1){stage};checkNoResources(f.activity)
   }
  }
  println("PASS floating account guard: invalid before load, picker cancellation, account switch after confirm, readiness recheck, zero cross-account sends and exact lease cleanup")
}
''',
}

# Guard every existing production input, including read-only UI/API edges.
WATCHED = SOURCES + [BASE / name for name in (
    'ui/miuix/VoiceForwardMiuixDialog.kt',
    'hooks/api/media/WeChatVoiceApi.java',
    'hooks/items/voicepreview/VoicePreviewFeature.kt',
)]
before = {p: hashlib.sha256(p.read_bytes()).hexdigest() for p in WATCHED}
try:
    with tempfile.TemporaryDirectory(prefix='.voice-panel-forward-', dir=ROOT) as temp:
        target = Path(temp)
        for name, text in STUBS.items():
            (target / name).write_text(text, encoding='utf-8')
        (target / 'Audio.kt').write_text(audio_model(), encoding='utf-8')
        files = target / 'files'
        files.mkdir()
        jar = target / 'test.jar'
        subprocess.run([JAVA, '-Xmx384m', '-cp', str(LIB / '*'),
                        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn',
                        '-no-stdlib', '-no-reflect', '-jvm-target', '17',
                        '-classpath', str(STDLIB), '-d', str(jar),
                        *map(str, target.glob('*.kt')), *map(str, SOURCES)],
                       check=True, timeout=90)
        subprocess.run([JAVA, '-cp', os.pathsep.join(map(str, [jar, STDLIB])),
                        't.mma.hooks.items.voicepreview.TestKt', str(files)],
                       check=True, timeout=30)
finally:
    assert all(hashlib.sha256(p.read_bytes()).hexdigest() == digest
               for p, digest in before.items()), 'Production source changed during test; rerun required'
print('PASS complete production panel forwarder/repository/policy/contact models; production input paths unchanged')
