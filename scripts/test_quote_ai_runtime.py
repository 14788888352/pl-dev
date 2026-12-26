"""Run production Runtime/TaskState/Trigger with deterministic host/Panel/Client doubles.

No Gradle, network, Android runtime, or live WeChat. Handler work is explicitly
pumped; client latches and executor barriers establish ordering before assertions.
The real Panel/CompareView and network implementation have separate test suites.
"""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / "app/src/main/java/t/mma/hooks/items/quoteai"
SOURCES = [BASE / name for name in (
    "QuoteAiTrigger.kt", "QuoteAiRuntime.kt", "QuoteAiTaskState.kt", "QuoteAiCache.kt",
    "QuoteAiNativeBackend.kt", "QuoteAiOriginalResolver.kt",
    "xiaowei/XiaoweiContracts.kt",
)] + [ROOT / "app/src/main/java/t/mma/hooks/api/model" / name
     for name in ("WeChatMessage.kt", "WeChatMessageTypes.kt")]


def compiler_tools() -> tuple[str, Path, Path]:
    explicit = os.environ.get("JAVA")
    java_home = os.environ.get("JAVA_HOME")
    java = explicit or (str(Path(java_home) / "bin" / ("java.exe" if os.name == "nt" else "java")) if java_home else shutil.which("java"))
    candidates = [Path(os.environ["KOTLIN_LIB_DIR"])] if os.environ.get("KOTLIN_LIB_DIR") else []
    candidates.append(Path("/tmp/pl-kotlin-libs"))
    for ancestor in ROOT.parents:
        toolchain = ancestor / ".toolchain"
        if toolchain.is_dir():
            if not java:
                java = next((str(p) for p in toolchain.glob("jdk*/bin/java.exe")), None)
            candidates.extend(p.parent for p in toolchain.glob("gradle-home/wrapper/dists/gradle/*/gradle-*/lib/kotlin-compiler-embeddable-*.jar"))
    for lib in candidates:
        std = next(lib.glob("kotlin-stdlib-[0-9]*.jar"), None)
        if std and java:
            return java, lib, std
    raise RuntimeError("Set JAVA/JAVA_HOME and KOTLIN_LIB_DIR to a JDK and compiler JARs")


def source_hashes(paths: list[Path]) -> dict[str, str]:
    return {str(p.relative_to(ROOT)): hashlib.sha256(p.read_bytes()).hexdigest() for p in paths}


STUBS = {
    "Context.kt": '''package android.content
object HostVersion { var name:String?="8.0.80";var code=3220L }
class PackageInfo { var versionName:String?=HostVersion.name; var longVersionCode=HostVersion.code; var versionCode=HostVersion.code.toInt() }
class PackageManager { fun getPackageInfo(name:String,flags:Int)=PackageInfo() }
open class Context(val cacheDir: java.io.File) {
 val packageManager=PackageManager(); val packageName="com.tencent.mm"
}
''',
    "Activity.kt": '''package android.app
class Decor {
 var isAttachedToWindow=true; var windowToken:Any?=Any()
 fun postOnAnimation(action:()->Unit){frames.add(action)}
 companion object {
  private val frames=java.util.concurrent.ConcurrentLinkedQueue<()->Unit>()
  fun pendingFrames()=frames.size
  // A frame is separate from Handler dispatch; nested animation work waits again.
  fun drainFrame():Int {val batch=mutableListOf<()->Unit>();while(true){batch+=frames.poll()?:break};batch.forEach{it()};return batch.size}
 }
}
class Window { var decorView:Decor?=Decor() }
open class Activity:android.content.Context(java.io.File(".")) { var isFinishing=false;var isDestroyed=false;var window:Window?=Window() }
''',
    "Toast.kt": '''package android.widget
class Toast(private val message:String) {
 fun show(){shown+=message}
 companion object {
  const val LENGTH_SHORT=0;val shown=mutableListOf<String>()
  fun makeText(activity:android.app.Activity,message:String,duration:Int)=Toast(message)
 }
}
''',
    "Handler.kt": '''package android.os
object Build { object VERSION { const val SDK_INT=34 } }
class Looper private constructor() { companion object {private val main=Looper();fun getMainLooper()=main} }
class Handler(looper:Looper) {
 fun post(action:()->Unit):Boolean { pending.add(action);return true }
 companion object {
  private val pending=java.util.concurrent.ConcurrentLinkedQueue<()->Unit>()
  fun drain():Int {var n=0;while(true){val action=pending.poll()?:break;action();check(++n<10000){"Handler loop"}};return n}
 }
}
''',
    "Apis.kt": '''package t.mma.hooks.api.core
import android.app.Activity
import t.mma.hooks.api.model.WeChatMessage
object WeChatApis {
  val accountApi=Account();val messages=Messages();val mediaApi=Media();val contactsApi=Contacts()
  val lifecycleApi=Lifecycle();val activityApi=CurrentActivity();val chatApi=ChatPage()
 fun account():Account?=accountApi
 fun message()=messages
 fun media():Media?=mediaApi
 fun lifecycle():Lifecycle?=lifecycleApi
  fun currentActivity():CurrentActivity?=activityApi
  fun chatPage():ChatPage?=chatApi
  fun contacts():Contacts?=contactsApi
}
class Contacts {
 @Volatile var displayNamePrefix="name:"
 fun getDisplayName(id:String):String = displayNamePrefix+id
}
class Account {
 @Volatile var id="account-a";val fields=java.util.concurrent.CopyOnWriteArrayList<Int>()
 fun selfWxId()="account-a" // Deliberately stale: Runtime must read the live profile field.
 fun getSelfProfileField(field:Int):String {fields+=field;return id}
}
class Messages {val senderApi=Sender();val storeApi=Store();fun sender():Sender?=senderApi;fun store():Store?=storeApi}
class Sender {
 val sent=java.util.concurrent.CopyOnWriteArrayList<Pair<String,String>>()
 @Volatile var accepted=true
 @Volatile var hook:((String,String)->Boolean)?=null
 fun sendText(talker:String,text:String):Boolean {sent+=talker to text;return hook?.invoke(talker,text)?:accepted}
}
class Store {
 @Volatile var original:WeChatMessage?=null
 val byId=java.util.concurrent.ConcurrentHashMap<Long,WeChatMessage>()
 val requests=java.util.concurrent.CopyOnWriteArrayList<Pair<String,Long>>()
 val intervalRows=java.util.concurrent.CopyOnWriteArrayList<WeChatMessage>()
 val intervalQueries=java.util.concurrent.CopyOnWriteArrayList<List<Any>>()
 fun getMessageBySvrId(talker:String,id:Long):WeChatMessage? {requests+=talker to id;return original}
 fun getMessageById(id:Long):WeChatMessage? {return byId[id]}
 fun getMessagesBetween(talker:String,start:Long,end:Long,limit:Int):List<WeChatMessage> {
  intervalQueries+=listOf(talker,start,end,limit)
  return intervalRows.filter{it.talker==talker&&it.createTime in start..end}.take(limit)
 }
}
class Media {val api=Images();fun images():Images?=api}
class Images {
 val sent=java.util.concurrent.CopyOnWriteArrayList<Pair<String,String>>()
 @Volatile var accepted=true
 @Volatile var hook:((String,String)->Boolean)?=null
 fun sendOriginal(talker:String,path:String):Boolean {sent+=talker to path;return hook?.invoke(talker,path)?:accepted}
}
class CurrentActivity {@Volatile var value:Activity?=Activity();fun currentActivity()=value}
class ChatPage {@Volatile var talker="source-chat";fun currentTalker()=talker}
class Lifecycle {
 class Event(val activity:Activity,val destroy:Boolean){fun isDestroy()=destroy}
 inner class Subscription(private val listener:(Event)->Unit){fun unsubscribe(){listeners.remove(listener)}}
 val listeners=java.util.concurrent.CopyOnWriteArrayList<(Event)->Unit>()
 fun subscribe(listener:(Event)->Unit):Subscription {listeners+=listener;return Subscription(listener)}
 fun event(activity:Activity,destroy:Boolean=true){listeners.forEach{it(Event(activity,destroy))}}
}
''',
    "Account.kt": '''package t.mma.hooks.api.contact
object WeChatAccountApi {const val FIELD_WXID=2}
''',
    "Log.kt": '''package t.mma.utils
object HLog {val errors=java.util.concurrent.CopyOnWriteArrayList<String>();fun e(message:String,error:Throwable?=null){errors+=message}}
''',
    "QuoteAiFakes.kt": '''package t.mma.hooks.items.quoteai
import android.content.Context
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import t.mma.hooks.api.model.WeChatMessage
class QuoteAiException(message:String):java.io.IOException(message)
data class QuoteAiConfig(val apiKey:String="secret-key",val imageApiKey:String="image-secret")
data class QuoteAiInput(val question:String,val quotedText:String,val imageFile:File?=null,val editImage:Boolean=false,val generateImage:Boolean=false,val emojiSource:Boolean=false)
data class QuoteAiResult(val text:String="",val images:List<File> = emptyList())
object QuoteAiSettings {
 const val DEFAULT_KEYWORD="#豆包"
 const val DEFAULT_IMAGE_KEYWORD="#豆饱"
 @Volatile var enabled=true
 @Volatile var longPress=false
 @Volatile var xiaowei=false
 @Volatile var rejectModelLoad=false
 @Volatile var rejectKeywordRead=false
 val modelLoads=AtomicInteger();val keywordReads=AtomicInteger()
 @Volatile var config=QuoteAiConfig()
  fun longPressEnabled(c:Context)=longPress
  fun isXiaoweiTakeover(c:Context)=xiaowei
  @Volatile var nativeKeyword="#小微"
  fun xiaoweiKeyword(c:Context)=nativeKeyword
 @Volatile var chatValue=DEFAULT_KEYWORD
 @Volatile var imageValue=DEFAULT_IMAGE_KEYWORD
 fun isEnabled(c:Context)=enabled
 fun keyword(c:Context):String {keywordReads.incrementAndGet();check(!rejectKeywordRead){"Model keyword read in native mode"};return chatValue}
 fun imageKeyword(c:Context):String {keywordReads.incrementAndGet();check(!rejectKeywordRead){"Model image keyword read in native mode"};return imageValue}
 // Only Settings is doubled: production Trigger owns all matching and routing decisions.
 fun keywordsValidationError(chatKeyword:String,imageKeyword:String):String? {
  val chat=chatKeyword.trim();val image=imageKeyword.trim()
  if(chat.isBlank()||chat.any(Char::isWhitespace))return "invalid chat keyword"
  if(image.isBlank()||image.any(Char::isWhitespace))return "invalid image keyword"
  fun overlaps(first:String,second:String):Boolean {
   if(!second.startsWith(first))return false
   val suffix=second.substring(first.length)
   return suffix.isEmpty()||suffix.first() in "：:，,"
  }
  return if(overlaps(chat,image)||overlaps(image,chat))"ambiguous keywords" else null
 }
 fun load(c:Context):QuoteAiConfig {modelLoads.incrementAndGet();check(!rejectModelLoad){"Model config read in native mode"};return config}
}
// Host descriptor probing is tested separately. Runtime tests inject explicit adapters.
internal class QuoteAiXiaoweiBackend(context:Context) : QuoteAiNativeBackend by QuoteAiNativeBackend.Unavailable
class Plan(val gated:Boolean=false,val ignoreInterrupt:Boolean=false,
 val error:Exception?=null,val result:(File)->QuoteAiResult={QuoteAiResult("AI answer")}) {
 val entered=CountDownLatch(1);val release=CountDownLatch(if(gated)1 else 0);val returned=CountDownLatch(1)
 val interruptions=AtomicInteger();@Volatile var progress:((String)->Unit)?=null
 @Volatile var input:QuoteAiInput?=null;@Volatile var directory:File?=null;@Volatile var client:QuoteAiClient?=null
 @Volatile var config:QuoteAiConfig?=null
 fun emit(text:String){progress?.invoke(text)}
}
class QuoteAiClient {
 val cancellations=AtomicInteger()
 init {created.incrementAndGet()}
 fun cancel(){cancellations.incrementAndGet()}
 fun execute(config:QuoteAiConfig,input:QuoteAiInput,dir:File,onProgress:(String)->Unit):QuoteAiResult {
  val plan=plans.poll()?:error("No configured client plan")
  calls+=plan;plan.client=this;plan.config=config;plan.input=input;plan.directory=dir;plan.progress=onProgress;plan.entered.countDown()
  try {
   while(true){try{plan.release.await();break}catch(error:InterruptedException){plan.interruptions.incrementAndGet();if(!plan.ignoreInterrupt)throw error}}
   plan.error?.let{throw it};return plan.result(dir)
  } finally {plan.returned.countDown()}
 }
 companion object {
  val created=AtomicInteger();val failureReasons=AtomicInteger()
  val plans=ConcurrentLinkedQueue<Plan>();val calls=CopyOnWriteArrayList<Plan>()
  fun failureReason(error:Throwable,config:QuoteAiConfig):String {failureReasons.incrementAndGet();return error.message.orEmpty()}
 }
}
object QuoteAiEmojiSource {
 val prepared=CopyOnWriteArrayList<WeChatMessage>()
 @Volatile var failure:Exception?=null
 fun identity(message:WeChatMessage)=message.imagePath.ifBlank{WeChatMessage.currentEmojiMd5(message.bodyContent()).orEmpty()}
 fun prepare(message:WeChatMessage,dir:File,onProgress:(String)->Unit={},timeoutMillis:Long=45_000,isActive:()->Boolean={true}):File {
  if(!isActive())throw java.io.InterruptedIOException("表情读取已取消")
  prepared+=message;failure?.let{throw it};onProgress("源图：原表情 · 123KB")
  return File(dir,"quoted-emoji").also{it.writeText("original emoji bytes")}
 }
}
object QuoteAiImageSource {
  val prepared=CopyOnWriteArrayList<WeChatMessage>()
  val quotedContents=CopyOnWriteArrayList<String>()
  val expectedAccounts=CopyOnWriteArrayList<String>()
  @Volatile var beforeAccess:(()->Unit)?=null
  @Volatile var failure:Exception?=null
  @Volatile var sourceInfo="源图：高清原图 · 2048×1536 · 1234KB"
  fun prepare(message:WeChatMessage,dir:File,onProgress:(String)->Unit={},quotedImageContent:String="",expectedAccount:String=message.selfWxId,allow8080OutgoingStoredPath:Boolean=false,isActive:()->Boolean={true}):File {
   expectedAccounts+=expectedAccount;beforeAccess?.invoke()
   if(!isActive())throw java.io.InterruptedIOException("原图读取已取消")
   failure?.let{throw it}
   prepared+=message;quotedContents+=quotedImageContent;onProgress("正在自动下载引用原图");onProgress(sourceInfo)
  return File(dir,"quoted").also{it.writeText("original image")}
 }
}
''',
    "Panel.kt": '''package t.mma.hooks.items.quoteai
import android.app.Activity
internal class QuoteAiTaskPanel private constructor(val activity:Activity,initial:QuoteAiTaskSnapshot,val actions:Actions) {
 enum class Mode {CHAT,EDIT,GENERATE}
 class Prompt(val label:String,val image:Boolean,val emoji:Boolean,private val callback:(String,Mode)->Unit):AutoCloseable {
  var closed=false
  // Production closes before dispatch. Still allow forged late callbacks to probe the runtime guard.
  fun submit(text:String,mode:Mode){close();callback(text,mode)}
  override fun close(){closed=true}
 }
  interface Actions {fun cancel();fun send(text:String,imageIndex:Int);fun generate(prompt:String);fun presentationChanged(visible:Boolean){};fun adoptCurrentText(revision:Long,text:String){}}
 val snapshots=java.util.concurrent.CopyOnWriteArrayList<QuoteAiTaskSnapshot>().also{it+=initial}
  @Volatile var closed=false
  var closeCalls=0
  fun render(snapshot:QuoteAiTaskSnapshot){check(!closed){"Render after panel close"};snapshots+=snapshot}
   fun close(){if(closed)return;closed=true;closeCalls++;actions.presentationChanged(false);if(cancelOnClose){closeCancellations++;actions.cancel()}}
   fun presentation(visible:Boolean){actions.presentationChanged(visible)}
 fun latest()=snapshots.last()
 companion object {
   val shown=java.util.concurrent.CopyOnWriteArrayList<QuoteAiTaskPanel>();var reject=false
   var cancelOnClose=false;var closeCancellations=0
  val prompts=mutableListOf<Prompt>();var rejectPrompt=false
  fun prompt(activity:Activity,sourceLabel:String,image:Boolean,emoji:Boolean,onSubmit:(String,Mode)->Unit):AutoCloseable? {
   if(rejectPrompt)return null
   return Prompt(sourceLabel,image,emoji,onSubmit).also{prompts+=it}
  }
  fun show(activity:Activity,snapshot:QuoteAiTaskSnapshot,actions:Actions):QuoteAiTaskPanel? {
   if(reject)return null
   return QuoteAiTaskPanel(activity,snapshot,actions).also{shown+=it}
  }
 }
}
''',
    "Main.kt": r'''package t.mma.hooks.items.quoteai
import android.app.Activity
import android.content.Context
import android.os.Handler
import android.widget.Toast
import t.mma.hooks.items.quoteai.QuoteAiTaskPanel.Mode
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.model.WeChatMessage
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Future
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport

private var assertions=0
private var group=""
private val counts=linkedMapOf<String,Int>()
private var identity=5000L
private lateinit var root:File
private val sender get()=WeChatApis.messages.senderApi
private val images get()=WeChatApis.mediaApi.api
fun expect(value:Boolean,label:String){check(value){"$group: $label"};assertions++;counts[group]=(counts[group]?:0)+1}
fun until(label:String,condition:()->Boolean){
 val end=System.nanoTime()+5_000_000_000L
 while(true){Handler.drain();if(condition()){expect(true,label);return};check(System.nanoTime()<end){"$group: timeout: $label"};LockSupport.parkNanos(1_000_000L)}
}
fun exception(label:String,action:()->Unit){var threw=false;try{action()}catch(e:IllegalArgumentException){threw=true};expect(threw,label)}
fun quote(id:Long=++identity,title:String="#豆包 问题",out:Int=1,type:Int=1,
  time:Long=System.currentTimeMillis(),talker:String="source-chat",account:String="account-a",quoteContent:String="quoted text",
  referExtra:String="",cover:String="",quotedSvr:Long=88,strId:String="")=WeChatMessage(
 id,0,49,1,out,time,talker,
  "<msg><appmsg><title><![CDATA[$title]]></title><type>57</type>$cover<refermsg><type>$type</type><svrid>$quotedSvr</svrid>${if(strId.isBlank()) "" else "<strid>$strId</strid>"}<content><![CDATA[$quoteContent]]></content>$referExtra</refermsg></appmsg></msg>",
  "","","",0,"",account)
fun original(talker:String="source-chat",account:String="account-a",svr:Long=88,type:Int=1,id:Long=900,out:Int=0)=
 WeChatMessage(id,svr,type,1,out,System.currentTimeMillis(),talker,"native original text","","","",0,"",account)
fun field(target:Any,name:String):Any?=target.javaClass.getDeclaredField(name).let{it.isAccessible=true;it.get(target)}
private fun executor(runtime:QuoteAiRuntime,name:String="worker")=field(runtime,name) as ThreadPoolExecutor
@Suppress("UNCHECKED_CAST") private fun sessions(runtime:QuoteAiRuntime)=field(runtime,"sessions") as Map<String,Any>
private fun future(runtime:QuoteAiRuntime,panel:QuoteAiTaskPanel)=field(sessions(runtime).getValue(panel.latest().id),"future") as Future<*>
private fun idle(runtime:QuoteAiRuntime){
 Handler.drain()
 // Occupy every thread with an ordered barrier: activeCount/queue alone miss firstTask
 // during worker startup, and one sentinel can overtake a not-yet-started second worker.
 for(name in listOf("worker","failures")){
  val pool=executor(runtime,name)
  if(pool.isShutdown)continue
  val entered=CountDownLatch(pool.corePoolSize);val release=CountDownLatch(1)
  try{
   repeat(pool.corePoolSize){pool.execute{entered.countDown();release.await()}}
   until("$name ordered barriers entered"){entered.count==0L}
  }finally{release.countDown()}
  until("$name barriers completed"){pool.activeCount==0&&pool.queue.isEmpty()}
 }
 until("worker and failure queues drained") {listOf(executor(runtime),executor(runtime,"failures")).all{it.activeCount==0&&it.queue.isEmpty()}}
 Handler.drain()
}
fun plan(value:Plan=Plan()):Plan {QuoteAiClient.plans.add(value);return value}
private fun panel(runtime:QuoteAiRuntime,message:WeChatMessage=quote()):QuoteAiTaskPanel {
 val before=QuoteAiTaskPanel.shown.size;runtime.onMessage(message)
 until("review panel created"){QuoteAiTaskPanel.shown.size==before+1};return QuoteAiTaskPanel.shown.last()
}
fun entered(plan:Plan){until("client entered"){plan.entered.count==0L}}
private fun ready(runtime:QuoteAiRuntime,panel:QuoteAiTaskPanel){until("panel READY"){panel.latest().phase==QuoteAiTaskPhase.READY};idle(runtime)}
fun output(directory:File,name:String)=File(directory,name).also{it.writeText("result image $name")}
private fun withRuntime(name:String,takeover:Boolean=false,nativeBackend:QuoteAiNativeBackend=QuoteAiNativeBackend.Unavailable,
 hostName:String?="8.0.80",hostCode:Long=3220L,action:(QuoteAiRuntime,Context)->Unit){
  group=name;Handler.drain();android.app.Decor.drainFrame();sender.sent.clear();sender.accepted=true;sender.hook=null;images.sent.clear();images.accepted=true;images.hook=null
  WeChatApis.accountApi.id="account-a";WeChatApis.accountApi.fields.clear();WeChatApis.contactsApi.displayNamePrefix="name:";WeChatApis.messages.storeApi.original=null;WeChatApis.messages.storeApi.byId.clear();WeChatApis.messages.storeApi.requests.clear()
  WeChatApis.messages.storeApi.intervalRows.clear();WeChatApis.messages.storeApi.intervalQueries.clear()
 WeChatApis.activityApi.value=Activity();WeChatApis.chatApi.talker="source-chat";QuoteAiSettings.enabled=true
  QuoteAiSettings.longPress=false;QuoteAiSettings.config=QuoteAiConfig();QuoteAiSettings.xiaowei=takeover
  QuoteAiSettings.nativeKeyword="#小微"
 QuoteAiSettings.rejectModelLoad=false;QuoteAiSettings.rejectKeywordRead=false
 QuoteAiSettings.modelLoads.set(0);QuoteAiSettings.keywordReads.set(0);QuoteAiClient.created.set(0);QuoteAiClient.failureReasons.set(0)
 QuoteAiTaskPanel.prompts.clear();QuoteAiTaskPanel.rejectPrompt=false;Toast.shown.clear()
 QuoteAiSettings.chatValue=QuoteAiSettings.DEFAULT_KEYWORD;QuoteAiSettings.imageValue=QuoteAiSettings.DEFAULT_IMAGE_KEYWORD
  QuoteAiTaskPanel.shown.clear();QuoteAiTaskPanel.reject=false;QuoteAiTaskPanel.cancelOnClose=false;QuoteAiTaskPanel.closeCancellations=0;QuoteAiClient.plans.clear();QuoteAiClient.calls.clear();QuoteAiImageSource.prepared.clear();QuoteAiImageSource.quotedContents.clear()
  QuoteAiImageSource.expectedAccounts.clear();QuoteAiImageSource.beforeAccess=null
  QuoteAiImageSource.failure=null
 QuoteAiImageSource.sourceInfo="源图：高清原图 · 2048×1536 · 1234KB"
 QuoteAiEmojiSource.prepared.clear();QuoteAiEmojiSource.failure=null
 android.content.HostVersion.name=hostName;android.content.HostVersion.code=hostCode
  val context=Context(File(root,name).also{it.mkdirs()});val runtime=QuoteAiRuntime(context,nativeBackend)
 try{action(runtime,context)}finally{
   sender.hook=null;images.hook=null;QuoteAiClient.calls.forEach{it.release.countDown()};QuoteAiClient.plans.forEach{it.release.countDown()}
   runtime.close();until("closed executors terminate"){executor(runtime).isTerminated&&executor(runtime,"failures").isTerminated};android.app.Decor.drainFrame();Handler.drain()
  expect(WeChatApis.lifecycleApi.listeners.isEmpty(),"lifecycle subscription released")
 }
}
fun testTrigger(){
 group="trigger";val now=System.currentTimeMillis()
 fun route(title:String,type:Int,chat:String="#豆包",image:String="#豆饱",question:String,
  edit:Boolean=false,generate:Boolean=false,label:String=title){
  val command=QuoteAiTrigger.match(quote(title=title,type=type),chat,image)
  expect(command==QuoteAiTrigger.Command(question,edit,generate),"route $label: $command")
 }
 expect(QuoteAiSettings.DEFAULT_KEYWORD=="#豆包"&&QuoteAiSettings.DEFAULT_IMAGE_KEYWORD=="#豆饱","distinct default keyword contract")
 expect(QuoteAiTrigger.match(quote(),"#豆包")==QuoteAiTrigger.Command("问题",false,false),"two-argument chat compatibility")
 expect(QuoteAiTrigger.match(quote(title="#豆饱 城市",type=3),"#豆包")==QuoteAiTrigger.Command("城市",true,false),"two-argument default image edit")
 expect(QuoteAiTrigger.match(quote(title="#豆饱 城市"),"#豆包")==QuoteAiTrigger.Command("城市",false,true),"two-argument default image generation")
 for(keyword in listOf("#豆包","#豆饱")){
  for(title in listOf("${keyword}子 请总结","前文$keyword 请总结","$keyword/生成","$keyword。总结","$keyword!总结","$keyword?总结"))
   expect(QuoteAiTrigger.match(quote(title=title),"#豆包","#豆饱")==null,"strict keyword boundary $title")
  for(separator in listOf(" ","：",":",",","，","\n","\t","\r\n","\u3000"))
   route(" \t$keyword${separator}请总结",3," #豆包 "," #豆饱 ","请总结",edit=keyword=="#豆饱",label="separator $keyword/$separator")
  expect(QuoteAiTrigger.match(quote(title="$keyword question",out=0),"#豆包","#豆饱")==null,"incoming rejected $keyword")
  expect(QuoteAiTrigger.match(original(out=1),"#豆包","#豆饱")==null,"outgoing non quote rejected $keyword")
 }
 for((chat,image) in listOf("" to "#豆饱"," " to "#豆饱","#豆包" to "","#豆包" to "\t"))
  for(title in listOf("#豆包 问题","#豆饱 图片"))
   expect(QuoteAiTrigger.match(quote(title=title),chat,image)==null,"empty pair fails closed $chat/$image")
 route("#豆包",1,question="",label="empty chat question reaches runtime failure")
 route("#豆饱",3,question="",edit=true,label="empty image edit reaches runtime failure")
 route("#豆饱",1,question="",generate=true,label="empty image generation reaches runtime failure")
 val chatQuestions=listOf("图片的风格是什么？","为什么这里添加了文字？","这张图片是什么","怎么修改图片","如何生成图片","这是什么颜色","有没有去掉文字",
  "把背景换成蓝色","/edit please","/EDIT","戴上红鼻子","穿上红外套","换上蓝帽子","改图","生成一张猫","/generate blue sky","/GENERATE","生新图 红色星球","生图 红色星球","生成新图 红色星球","请画一张猫","帮我从零生成星空")
 for(type in listOf(1,3))for(question in chatQuestions)
  route("#豆包 $question",type,question=question,label="chat never infers image task type=$type/$question")
 val editQuestions=listOf("蓝色背景","红鼻子","问题","图片的风格是什么？","为什么生成图片","怎么修改图片","改图","/edit please","/EDIT","戴上红鼻子","穿上红外套","换上蓝帽子",
  "/generatex sky","这张图片是什么","生物图是什么","先聊一聊 /generate sky","豆包 生成图片")
 for(question in editQuestions)
  route("#豆饱 $question",3,question=question,edit=true,label="quoted image selects edit without guessing $question")
 val generateQuestions=listOf("/generate blue sky","/GENERATE","生新图 红色星球","生图 红色星球","生成新图 红色星球","生成一张猫","请画一张猫","帮我从零生成星空")
 for(question in generateQuestions)
  route("#豆饱 $question",3,question=question,generate=true,label="explicit new image bypasses quote $question")
 for(type in listOf(0,1,34,43,49))for(question in listOf("蓝色城市","改图","/edit please","为什么生成图片","/generate blue sky"))
  route("#豆饱 $question",type,question=question,generate=true,label="non-image quote selects generation type=$type/$question")
 route("#豆饱 蓝色背景",0x10003,question="蓝色背景",edit=true,label="image quote subtype lower bits")
 for(type in listOf(47,0x1002f)) {
  route("#豆饱 戴上红鼻子",type,question="戴上红鼻子",edit=true,label="emoji quote edits source")
  route("#豆饱 /generate cat",type,question="/generate cat",generate=true,label="emoji explicit generate remains source-free")
  route("#豆包 改图",type,question="改图",label="emoji chat remains chat")
 }
 for((chat,image) in listOf("@聊天" to "@画图","chat" to "image","#豆" to "#豆饱","#豆饱" to "#豆","#豆饱" to "#豆包")){
  route("$chat 改图",3,chat,image,"改图",label="custom chat exact $chat/$image")
  route("$image 蓝色背景",3,chat,image,"蓝色背景",edit=true,label="custom image exact $chat/$image")
  route("$image 城市",1,chat,image,"城市",generate=true,label="custom generation $chat/$image")
  expect(QuoteAiTrigger.match(quote(title="${chat}子 问题"),chat,image)==null,"custom chat prefix boundary $chat/$image")
  expect(QuoteAiTrigger.match(quote(title="${image}子 图片"),chat,image)==null,"custom image prefix boundary $chat/$image")
 }
 route("#对话 改图",3," #对话 "," #绘图 ","改图",label="trim custom chat")
 route("#绘图 蓝色背景",3," #对话 "," #绘图 ","蓝色背景",edit=true,label="trim custom image")
 for(title in listOf("#豆包 改图","#豆饱 蓝色背景"))
  expect(QuoteAiTrigger.match(quote(title=title,type=3),"#对话","#绘图")==null,"custom values replace defaults $title")
 for((chat,image) in listOf("#相同" to "#相同"," #相同 " to "#相同","#豆" to "#豆:图","#豆:图" to "#豆","#豆" to "#豆：图","#豆" to "#豆,图","#豆" to "#豆，图","#bad chat" to "#图片","#聊天" to "#bad\timage")){
  for(title in listOf("$chat 改图","$image 蓝色背景"))
   expect(QuoteAiTrigger.match(quote(title=title,type=3),chat,image)==null,"ambiguous or invalid pair fails closed $chat/$image")
 }
 route("#豆包 #豆饱 城市",3,question="#豆饱 城市",label="chat keyword only selected from title start")
 route("#豆饱 #豆包 城市",3,question="#豆包 城市",edit=true,label="image keyword only selected from title start")
 expect(!QuoteAiTrigger.isFresh(now-120_000,now,now),"historical quote")
 expect(QuoteAiTrigger.isFresh(now/1000,now,now),"seconds timestamp")
 expect(!QuoteAiTrigger.isFresh(0,now,now),"missing timestamp")
 expect(!QuoteAiTrigger.isFresh(now+30_001,now,now),"future bound outside")
 expect(QuoteAiTrigger.isFresh(now+30_000,now,now),"future bound inclusive")
 expect(QuoteAiTrigger.isFresh(now-60_000,now-90_000,now),"age bound inclusive")
 expect(!QuoteAiTrigger.isFresh(now-60_001,now-90_000,now),"age bound outside")
 expect(QuoteAiTrigger.isFresh(now-1000,now,now),"start grace inclusive")
 expect(!QuoteAiTrigger.isFresh(now-1001,now,now),"start grace outside")
 expect(QuoteAiClaims.claim("a","b",1,now),"first identity")
 expect(!QuoteAiClaims.claim("a","b",1,now),"duplicate identity")
 expect(QuoteAiClaims.claim("a","c",1,now),"talker identity")
 expect(QuoteAiClaims.claim("b","b",1,now),"account identity")
 expect(!QuoteAiClaims.claim("","b",1,now)&&!QuoteAiClaims.claim("a","",1,now)&&!QuoteAiClaims.claim("a","b",0,now),"invalid identities")
 expect(QuoteAiClaims.claim("a","b",1,now+86_400_001),"claim TTL expiry")
 expect((1..1025).all{QuoteAiClaims.claim("bounded","chat",it.toLong(),now)},"bounded claim insertion")
 expect(QuoteAiClaims.claim("bounded","chat",1,now),"oldest identity evicted at 1024")
 val emoji="x".repeat(2999)+"😀"+"z".repeat(3010)
 val parts=QuoteAiRuntime.textParts(emoji)
 expect(parts.joinToString("")==emoji&&parts.all{it.length<=3000},"lossless emoji chunks")
 expect(parts.none{it.isNotEmpty()&&Character.isHighSurrogate(it.last())},"surrogate boundary")
 expect(QuoteAiRuntime.textParts("").isEmpty(),"empty chunk list")
}
fun testState(){
 group="state";val dir=File(root,"state").also{it.mkdirs()};val old=output(dir,"old");val one=output(dir,"one");val two=output(dir,"two")
 fun state(image:Boolean=false)=QuoteAiTaskState(QuoteAiTaskSnapshot("task",description="question",imageTask=image))
 val s=state();expect(s.snapshot().phase==QuoteAiTaskPhase.PREPARING,"initial phase")
 val quality="源图：完整接收图 · 1280×960 · 456KB"
 expect(s.snapshot().sourceInfo.isEmpty(),"source quality defaults empty for existing callers")
 expect(!s.progress(9,quality)&&s.snapshot().sourceInfo.isEmpty(),"wrong revision cannot set source quality")
 expect(s.progress(0,quality)&&s.snapshot().sourceInfo==quality,"fixed source-info progress retained")
 expect(!s.beginSend("early",0),"pre-ready send rejected")
 expect(!s.progress(9,"连接"),"wrong revision progress rejected")
 expect(s.progress(0,"连接模型",old)&&s.snapshot().phase==QuoteAiTaskPhase.CONNECTING,"connecting mapping")
 expect(s.progress(0,"模型处理")&&s.snapshot().phase==QuoteAiTaskPhase.WORKING,"working mapping")
 expect(s.snapshot().sourceInfo==quality,"connecting and working retain source quality")
 expect(s.progress(0,"下载结果")&&s.snapshot().phase==QuoteAiTaskPhase.DOWNLOADING,"download mapping")
 expect(s.fail(0,"e".repeat(200))&&s.snapshot().error.length==120,"bounded failure")
 expect(s.snapshot().sourceInfo==quality,"download and failure retain source quality")
 expect(!s.complete(0,QuoteAiResult("late"))&&s.snapshot().phase==QuoteAiTaskPhase.FAILED,"completion cannot resurrect failed state")
 expect(!s.progress(0,"late progress"),"failed progress rejected")
 expect(s.regenerate("  ")==null,"blank generation rejected")
 expect(s.regenerate("  new prompt  ")==1L,"generation increments revision")
 val fresh=s.snapshot()
 expect(fresh.description=="new prompt"&&!fresh.generationMode&&fresh.imageTask,"quoted source selects image editing")
 expect(fresh.originalImage==old&&fresh.resultImages.isEmpty()&&fresh.resultText.isEmpty()&&fresh.error.isEmpty(),"generation retains original and clears results")
 expect(fresh.sourceInfo==quality,"regenerate retains original quality")
 expect(!s.complete(0,QuoteAiResult(images=listOf(old)))&&!s.progress(0,"late",old)&&!s.fail(0,"late"),"old generation mutations rejected")
 expect(!s.progress(0,"源图：高清原图 · stale")&&s.snapshot().sourceInfo==quality,"stale revision cannot overwrite retained quality")
 expect(s.progress(1,"连接模型")&&s.snapshot().sourceInfo==quality,"retry connection retains quality")
 expect(s.progress(1,"模型处理中")&&s.snapshot().sourceInfo==quality,"retry working retains quality")
 expect(s.complete(1,QuoteAiResult(images=listOf(one,two))),"image generation READY")
 expect(s.snapshot().sourceInfo==quality,"READY retains quality")
 expect(!s.progress(1,"源图：高清原图 · late")&&s.snapshot().sourceInfo==quality,"READY ignores late quality metadata")
 expect(!s.progress(1,"late",old)&&!s.complete(1,QuoteAiResult(images=listOf(old))),"READY immutable against late progress/completion")
 expect(!s.beginSend("",-1)&&!s.beginSend("",2),"image index bounds")
 one.delete();expect(!s.beginSend("",0),"missing result file rejected")
 expect(s.beginSend("",1),"chosen image accepted")
 expect(!s.beginSend("",1),"send double tap rejected")
 expect(s.regenerate("again")==null&&!s.complete(1,QuoteAiResult(images=listOf(two))),"sending blocks regeneration and completion")
 expect(!s.sent(0)&&s.sent(1),"matching send revision only")
 expect(!s.accepts(1)&&!s.cancel()&&!s.fail(1,"late"),"sent terminal state")
 val text=state();exception("empty response rejected"){text.complete(0,QuoteAiResult())}
 expect(text.complete(0,QuoteAiResult("original")),"text READY")
 expect(!text.beginSend(" \n\t",0),"blank edited text rejected")
 expect(text.beginSend("edited",0)&&text.snapshot().resultText=="edited","send stores edited text")
 val automatic=state();expect(automatic.complete(0,QuoteAiResult(images=listOf(two)))&&automatic.snapshot().imageTask,"image response selects image send path")
 val image=state(true);exception("image task needs image result"){image.complete(0,QuoteAiResult("text only"))}
 val cancelled=state();expect(cancelled.progress(0,quality),"cancel fixture source quality stored")
 expect(cancelled.cancel()&&cancelled.snapshot().revision==1L,"cancel revokes revision")
 expect(!cancelled.cancel()&&!cancelled.complete(0,QuoteAiResult("late"))&&!cancelled.progress(1,"late")&&cancelled.regenerate("new")==null,"cancel terminal state")
 expect(!cancelled.progress(0,"源图：stale")&&!cancelled.progress(1,"源图：late")&&cancelled.snapshot().sourceInfo==quality,"cancel blocks old and current revision metadata writes")
}
fun testReview(){withRuntime("review") {runtime,_ ->
 val p=plan(Plan(gated=true));val msg=quote();val ui=panel(runtime,msg);entered(p)
 expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"no send before READY")
 ui.actions.send("early",0);expect(ui.latest().phase!=QuoteAiTaskPhase.SENDING,"busy send refused")
 runtime.onMessage(msg);expect(QuoteAiClient.calls.size==1,"duplicate insert ignored")
 p.release.countDown();ready(runtime,ui)
 expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"READY never auto sends")
 expect(p.input?.quotedText=="quoted text","quoted text passed")
 ui.actions.send(" \n\t",0);expect(sender.sent.isEmpty(),"blank edited text refused")
 WeChatApis.chatApi.talker="another-chat"
 ui.actions.send("  edited answer 😀  ",0);ui.actions.send("duplicate answer",0);idle(runtime)
 expect(sender.sent.toList()==listOf("source-chat" to "  edited answer 😀  "),"edited text only once to original talker")
 expect(ui.closed&&sessions(runtime).isEmpty(),"successful send closes review and session")
 expect(WeChatApis.accountApi.fields.isNotEmpty()&&WeChatApis.accountApi.fields.all{it==2},"live account field used")
 runtime.onMessage(msg);expect(QuoteAiClient.calls.size==1,"sent identity stays claimed")
}}
fun testFilterAndOriginal(){withRuntime("filter-original") {runtime,_ ->
 val ignored=listOf(quote(out=0),quote(time=System.currentTimeMillis()-100_000),quote(time=System.currentTimeMillis()+120_000),quote(id=0),quote(talker=""),quote(account="account-b"),quote(title="#豆包子 query"))
 ignored.forEach(runtime::onMessage);runtime.onMessage(null);Handler.drain()
 expect(QuoteAiTaskPanel.shown.isEmpty()&&QuoteAiClient.calls.isEmpty()&&sender.sent.isEmpty(),"incoming/history/future/identity/keyword filters")
 QuoteAiSettings.enabled=false;runtime.onMessage(quote());Handler.drain();expect(QuoteAiTaskPanel.shown.isEmpty(),"disabled runtime")
 QuoteAiSettings.enabled=true
 for(bad in listOf(original(talker="foreign"),original(account="account-b"),original(svr=99))){
  WeChatApis.messages.storeApi.original=bad;val p=plan();val ui=panel(runtime);ready(runtime,ui)
  expect(p.input?.quotedText=="quoted text","foreign native original rejected");ui.actions.cancel();Handler.drain()
 }
 WeChatApis.messages.storeApi.original=original();val p=plan();val ui=panel(runtime);ready(runtime,ui)
 expect(p.input?.quotedText=="native original text","matching stored original used");ui.actions.cancel();Handler.drain()
 val msg=quote();val p2=plan();val ui2=panel(runtime,msg);ready(runtime,ui2);runtime.close();Handler.drain()
 val before=QuoteAiClient.calls.size;runtime.onMessage(quote());expect(QuoteAiClient.calls.size==before,"closed runtime ignores messages")
 val reopened=QuoteAiRuntime(Context(File(root,"toggle").also{it.mkdirs()}));try{reopened.onMessage(msg);Handler.drain();expect(QuoteAiClient.calls.size==before,"toggle keeps identity claim")}finally{reopened.close()}
 expect(p2.returned.count==0L,"toggle test finished active client")
}}
fun testImages(){withRuntime("images") {runtime,_ ->
 val p=plan(Plan(gated=true,result={dir->QuoteAiResult("caption",listOf(output(dir,"a.png"),output(dir,"b.png")))}))
 val ui=panel(runtime,quote(title="#豆饱 戴上红鼻子",type=3,quoteContent="<msg><img imgpath=\"cached-original\" /></msg>"));entered(p)
 expect(p.input?.editImage==true&&p.input?.imageFile?.isFile==true&&!p.input!!.generateImage,"image edit input routed")
 expect(p.input?.quotedText=="[引用图片]"&&QuoteAiImageSource.prepared.size==1,"original image prepared once")
  expect(QuoteAiImageSource.quotedContents.single().contains("imgpath="),"quoted image XML forwarded for direct path reuse")
 expect(ui.latest().originalImage==p.input?.imageFile,"original preview published")
 p.release.countDown();ready(runtime,ui);expect(images.sent.isEmpty()&&sender.sent.isEmpty(),"image READY never auto sends")
 ui.actions.send("",-1);ui.actions.send("",2);expect(images.sent.isEmpty(),"invalid image selections refused")
 val selected=ui.latest().resultImages[1];ui.actions.send("ignored caption",1);ui.actions.send("",1);idle(runtime)
 expect(images.sent.toList()==listOf("source-chat" to selected.absolutePath),"only selected image manually sent once")
 expect(sender.sent.isEmpty(),"image caption is not auto sent")
 expect(selected.isFile&&p.input!!.imageFile!!.isFile&&p.directory!!.isDirectory,"async host-send paths retained after send")
}}
fun testEmojiEdits(){withRuntime("emoji-edits") {runtime,_ ->
 val md5="a".repeat(32);val content="<msg><emoji md5=\"$md5\" /></msg>"
 val stored=WeChatMessage(904,88,47,1,0,System.currentTimeMillis(),"source-chat",content,md5,"","",0,"","account-a")
 WeChatApis.messages.storeApi.original=stored
 val first=plan(Plan(gated=true,result={dir->QuoteAiResult(images=listOf(output(dir,"emoji-first.png")))}))
 val ui=panel(runtime,quote(title="#豆饱 戴上红鼻子",type=47,quoteContent="<emoji md5=\"${"b".repeat(32)}\"/>",cover="<img imgpath=\"outer-cover\"/>"));entered(first)
 expect(first.input?.editImage==true&&first.input?.emojiSource==true&&!first.input!!.generateImage,"emoji uses image edit connection and scoped compatibility")
 expect(QuoteAiEmojiSource.prepared.single()===stored&&QuoteAiImageSource.prepared.isEmpty(),"verified native emoji owns source; never ImgInfo2 or cover")
 expect(ui.latest().imageTask&&ui.latest().sourceInfo.contains("原表情")&&ui.latest().originalImage==first.input?.imageFile,"emoji uses image review and source quality")
 first.release.countDown();ready(runtime,ui)
 expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"emoji edit result remains manual")
 val source=first.input!!.imageFile;val next=plan(Plan(result={dir->QuoteAiResult(images=listOf(output(dir,"emoji-next.png")))}))
 ui.actions.generate("换成蓝帽子");ready(runtime,ui)
 expect(next.input?.emojiSource==true&&next.input?.imageFile==source&&next.input?.editImage==true,"new prompt retains original emoji and compatibility flag")
 expect(QuoteAiEmojiSource.prepared.size==1,"emoji not fetched again on re-edit")
 val selected=ui.latest().resultImages.single();ui.actions.send("",0);ui.actions.send("",0);idle(runtime)
 expect(images.sent.toList()==listOf("source-chat" to selected.absolutePath),"existing image send path remains exactly once")
}}
fun testEmojiMetadataTypeInference(){withRuntime("emoji-metadata-type-inference") {runtime,_ ->
  val md5="e".repeat(32)
  val p=plan(Plan(result={dir->QuoteAiResult(images=listOf(output(dir,"inferred-emoji.png")))}))
  val ui=panel(runtime,quote(title="#豆饱 修改表情",type=3,quoteContent="<msg><emoji md5=\"$md5\"/></msg>"));ready(runtime,ui)
  expect(p.input?.emojiSource==true,"selected sticker MD5 repairs a misreported quote type")
  expect(QuoteAiEmojiSource.prepared.size==1&&QuoteAiImageSource.prepared.isEmpty(),"inferred type 47 never invokes ImgInfo2")
  val selected=QuoteAiEmojiSource.prepared.single()
  expect(selected.isEmoji()&&WeChatMessage.currentEmojiMd5(selected.bodyContent())==md5,"only the selected reference MD5 enters the emoji source")
  ui.actions.cancel();idle(runtime)
 }}
fun testEmojiIsolation(){withRuntime("emoji-isolation") {runtime,_ ->
 val content="<msg><emoji md5=\"${"c".repeat(32)}\" /></msg>"
 for(bad in listOf<WeChatMessage?>(null,original(talker="foreign",type=47),original(account="account-b",type=47),original(svr=99,type=47))){
  WeChatApis.messages.storeApi.original=bad
  val p=plan(Plan(result={dir->QuoteAiResult(images=listOf(output(dir,"transient.png")))}))
  val ui=panel(runtime,quote(title="#豆饱 修改表情",type=0x1002f,quoteContent=content,cover="<img imgpath=\"outer-cover\"/>"));ready(runtime,ui)
  val transient=QuoteAiEmojiSource.prepared.last()
  expect(transient.msgId==0L&&transient.msgSvrId==88L&&transient.isEmoji(),"missing/foreign emoji remains transient with original server identity")
  expect(transient.content.contains("c".repeat(32))&&!transient.content.contains("outer-cover")&&p.input?.emojiSource==true,"only selected refermsg content reaches emoji resolver")
  ui.actions.cancel();idle(runtime)
 }
 WeChatApis.messages.storeApi.original=null
 for(poison in listOf("<refermsg><emoji md5=\"${"b".repeat(32)}\"/></refermsg>","<!-- <emoji md5=\"${"b".repeat(32)}\"/> -->")) {
  plan(Plan(result={dir->QuoteAiResult(images=listOf(output(dir,"isolated.png")))}))
  val safe=panel(runtime,quote(title="#豆饱 修改表情",type=47,quoteContent=poison,cover="<emoji md5=\"outer-wrong\"/>"));ready(runtime,safe)
  expect(QuoteAiEmojiSource.prepared.last().content.isBlank(),"nested or commented emoji is excluded before source adapter")
  safe.actions.cancel();idle(runtime)
 }
 val meta=plan(Plan(result={dir->QuoteAiResult(images=listOf(output(dir,"meta.png")))}))
 val metaUi=panel(runtime,quote(title="#豆饱 修改表情",type=47,quoteContent="[动画表情]",referExtra=content,cover="<emoji md5=\"outer-wrong\"/>"));ready(runtime,metaUi)
 expect(QuoteAiEmojiSource.prepared.last().content.contains("c".repeat(32))&&!QuoteAiEmojiSource.prepared.last().content.contains("outer-wrong"),"selected sibling emoji metadata supplements placeholder; outer emoji excluded")
 expect(meta.input?.emojiSource==true,"selected metadata emoji remains edit")
 metaUi.actions.cancel();idle(runtime)
 val native=WeChatMessage(905,88,47,1,1,System.currentTimeMillis(),"source-chat","[表情]","a".repeat(32),"","",0,"","account-a")
 for(row in listOf(null,original(type=47),native)){
  WeChatApis.messages.storeApi.original=row
  val chat=plan();val chatUi=panel(runtime,quote(title="#豆包 识别这个表情",type=47,quoteContent=content,
   referExtra="<imgpath>/untrusted</imgpath><msgsource><emoji md5='${"d".repeat(32)}'/></msgsource>"));ready(runtime,chatUi)
  val chosen=QuoteAiEmojiSource.prepared.last()
  if(row===native)expect(chosen===row,"stored identity always wins") else expect(chosen.msgId==0L&&chosen.imagePath.isEmpty()&&chosen.msgSource.isEmpty()&&
   QuoteAiEmojiSource.identity(chosen)=="c".repeat(32),"missing native identity accepts only selected sticker digest")
  expect(chat.input==QuoteAiInput("识别这个表情","[引用图片]",chatUi.latest().originalImage,emojiSource=true)&&
   chat.input!!.imageFile!!.readText()=="original emoji bytes"&&!chatUi.latest().imageTask,"chat sends original emoji on vision connection and reviews text")
  chatUi.actions.cancel();idle(runtime)
 }
 val prepared=QuoteAiEmojiSource.prepared.size
 val fresh=plan(Plan(result={dir->QuoteAiResult(images=listOf(output(dir,"fresh.png")))}));val freshUi=panel(runtime,quote(title="#豆饱 生新图 蓝色猫",type=47));ready(runtime,freshUi)
 expect(fresh.input?.generateImage==true&&fresh.input?.imageFile==null&&fresh.input?.emojiSource==false&&QuoteAiEmojiSource.prepared.size==prepared,"explicit fresh generation bypasses emoji")
 freshUi.actions.cancel();idle(runtime)
 QuoteAiEmojiSource.failure=java.io.IOException("原表情暂不可读")
 for(title in listOf("#豆饱 修改表情","#豆包 这个表情是什么意思")){
  val before=QuoteAiClient.calls.size;val failed=panel(runtime,quote(title=title,type=47,quoteContent=content))
  until("missing emoji fails"){failed.latest().phase==QuoteAiTaskPhase.FAILED};idle(runtime)
  expect(QuoteAiEmojiSource.prepared.last()===native&&QuoteAiClient.calls.size==before&&failed.latest().error.contains("原表情"),"unreadable native sticker never switches identity or degrades to text")
  failed.actions.cancel();Handler.drain()
 }
}}
fun testSourceQuality(){
 for((index,quality) in listOf("源图：高清原图 · 2048×1536 · 1234KB","源图：完整接收图 · 1280×960 · 456KB").withIndex()){
  withRuntime("source-quality-$index") {runtime,_ ->
   QuoteAiImageSource.sourceInfo=quality
   val first=plan(Plan(gated=true,result={dir->QuoteAiResult(images=listOf(output(dir,"quality-first.png")))}))
   val ui=panel(runtime,quote(title="#豆饱 修改背景",type=3));entered(first)
   expect(ui.latest().sourceInfo==quality&&ui.latest().phase==QuoteAiTaskPhase.CONNECTING,"source metadata survives connecting publication")
   first.emit("模型处理中");Handler.drain()
   expect(ui.latest().sourceInfo==quality&&ui.latest().phase==QuoteAiTaskPhase.WORKING,"source quality remains visible during model processing")
   first.release.countDown();ready(runtime,ui)
   expect(ui.latest().sourceInfo==quality,"initial READY preserves selected quality")
   val failed=plan(Plan(gated=true,error=java.io.IOException("retry failure")))
   ui.actions.generate("失败的新描述");entered(failed)
   expect(ui.latest().revision==1L&&ui.latest().sourceInfo==quality&&ui.latest().phase==QuoteAiTaskPhase.CONNECTING,"regeneration retains source quality without another source request")
   val rendered=ui.snapshots.size;first.emit("源图：高清原图 · obsolete");Handler.drain()
   expect(ui.snapshots.size==rendered&&ui.latest().sourceInfo==quality,"stale runtime progress cannot relabel quality")
   failed.emit("模型处理中");Handler.drain();failed.release.countDown()
   until("generation failed with retained source"){ui.latest().phase==QuoteAiTaskPhase.FAILED};idle(runtime)
   expect(ui.latest().sourceInfo==quality,"failed generation retains source quality")
   val retry=plan(Plan(gated=true,result={dir->QuoteAiResult(images=listOf(output(dir,"quality-retry.png")))}))
   ui.actions.generate("重试描述");entered(retry)
   expect(ui.latest().revision==2L&&ui.latest().sourceInfo==quality,"retry keeps immutable input quality")
   retry.emit("模型处理中");Handler.drain()
   expect(ui.latest().phase==QuoteAiTaskPhase.WORKING&&ui.latest().sourceInfo==quality,"retry working keeps quality")
   failed.emit("源图：obsolete failure");Handler.drain()
   expect(ui.latest().sourceInfo==quality,"previous failed revision cannot replace retry quality")
   retry.release.countDown();ready(runtime,ui)
   expect(ui.latest().sourceInfo==quality&&QuoteAiImageSource.prepared.size==1,"retry READY reuses same source and diagnostics")
   ui.actions.cancel();Handler.drain();val cancelledRender=ui.snapshots.size
   retry.emit("源图：late cancelled metadata");Handler.drain()
   expect(ui.closed&&ui.latest().phase==QuoteAiTaskPhase.CANCELLED&&ui.latest().sourceInfo==quality&&ui.snapshots.size==cancelledRender,"cancel gates metadata callbacks and preserves terminal source info")
  }
 }
}
fun testReceivedImageRouting(){withRuntime("received-image-routing") {runtime,_ ->
 val room="fixture@chatroom"
 val content="<msg><img cdnmidimgurl=\"normal-cdn\" aeskey=\"fixture-key\" length=\"1234\" /></msg>"
 WeChatApis.chatApi.talker=room
 for(outgoing in listOf(false,true)){
  val stored=WeChatMessage(901L+(if(outgoing)1 else 0),88,3,1,if(outgoing)1 else 0,
   System.currentTimeMillis(),room,if(outgoing)content else "other-member:\n$content","image-token","","",0,"","account-a")
  WeChatApis.messages.storeApi.original=stored
  val start=QuoteAiImageSource.prepared.size
  val p=plan(Plan(result={dir->QuoteAiResult(images=listOf(output(dir,"result-${stored.msgId}.png")))}))
  val ui=panel(runtime,quote(title="#豆饱 蓝色头发",type=3,talker=room,quoteContent=content));ready(runtime,ui)
  expect(QuoteAiImageSource.prepared.size==start+1&&QuoteAiImageSource.prepared.last()===stored,"same stored image reaches resolver for outgoing=$outgoing")
  expect(WeChatApis.messages.storeApi.requests.last()==(room to 88L),"image lookup uses original room and server ID for outgoing=$outgoing")
  expect(QuoteAiImageSource.prepared.last().isOutgoing()==outgoing,"source direction preserved for outgoing=$outgoing")
  expect(stored.bodyContent()==content&&stored.getImageMsg()?.midImgUrl=="normal-cdn","incoming group prefix does not hide image XML")
  expect(p.input?.editImage==true&&p.input?.imageFile?.isFile==true,"received or self image uses same editing route")
  expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"image preview does not auto send")
  ui.actions.cancel();idle(runtime)
 }
}}
fun testOutgoingLocalImageRouting(){withRuntime("outgoing-local-image-routing") {runtime,_ ->
  val room="fixture@chatroom"
  val localId=1201L
  val content="<msg><img imgpath=\"local-image\" /></msg>"
  val stored=WeChatMessage(localId,0,3,1,1,System.currentTimeMillis(),room,content,"local-image","","",0,"","account-a")
  WeChatApis.chatApi.talker=room
  WeChatApis.messages.storeApi.byId[localId]=stored
  val p=plan(Plan(result={dir->QuoteAiResult(images=listOf(output(dir,"local-result.png")))}))
  val ui=panel(runtime,quote(title="#豆饱 蓝色头发",type=3,out=1,talker=room,quoteContent=content,
    quotedSvr=0,strId=localId.toString()))
  ready(runtime,ui)
  expect(QuoteAiImageSource.prepared.last()===stored,"outgoing quote strid resolves the local image row")
  expect(WeChatApis.messages.storeApi.requests.isEmpty(),"local image path does not fall through to server-ID lookup")
  expect(QuoteAiImageSource.prepared.last().isOutgoing()&&p.input?.editImage==true,"local outgoing row keeps image edit routing")
  ui.actions.cancel();idle(runtime)
}}
fun testOutgoingMissingIdImageRouting(){
 for(kind in listOf("unique","href","ambiguous","foreign-account","other-host"))withRuntime("outgoing-missing-id-$kind",
  hostName=if(kind=="other-host")"8.0.78" else "8.0.80",hostCode=if(kind=="other-host")3180L else 3220L) {runtime,_ ->
  val room="missing-id@chatroom";WeChatApis.chatApi.talker=room
  val time=System.currentTimeMillis()-1_000;val md5="a".repeat(32)
  val content="<msg><img md5=\"$md5\" imgpath=\"quote-poison\" /></msg>"
  val stored=WeChatMessage(2201L,0L,3,1,1,time,room,content,"actual-stored-image","","",0,"","account-a")
  val foreign=WeChatMessage(2202L,0L,3,1,1,time,room,content,"foreign-image","","",0,"","account-b")
  val duplicate=WeChatMessage(2203L,0L,3,1,1,time,room,content,"duplicate-image","","",0,"","account-a")
  val store=WeChatApis.messages.storeApi
  store.intervalRows+=if(kind=="foreign-account")foreign else stored
  if(kind=="ambiguous")store.intervalRows+=duplicate
  val p=plan()
  val selected=if(kind=="href")content.replace("imgpath=\"quote-poison\"","href=\"vfs://selected-original\"") else content
  val ui=panel(runtime,quote(title="#豆包 识别这张图片",type=3,talker=room,quotedSvr=0,quoteContent=selected,
   referExtra="<fromusr>account-a</fromusr><chatusr>$room</chatusr><createtime>$time</createtime>"))
  ready(runtime,ui)
  val resolved=QuoteAiImageSource.prepared.single()
  if(kind=="unique"||kind=="href"){
   expect(resolved===stored&&resolved.imagePath=="actual-stored-image","unique exact timestamp/digest recovers only stored outgoing row")
   expect(store.intervalQueries.single()==listOf(room,time,time,32),"missing-ID query is current room, exact time and bounded")
  }else{
   expect(resolved.msgId==0L&&resolved!==stored&&resolved!==foreign&&resolved!==duplicate,"ambiguous/foreign/non-target references never borrow a stored row")
   expect(if(kind=="other-host")store.intervalQueries.isEmpty() else store.intervalQueries.isNotEmpty(),"only exact target host runs recovery query")
  }
  expect(p.input?.imageFile?.isFile==true&&p.input?.editImage==false,"recovered source retains chat recognition route")
  expect(store.requests.isEmpty()&&sender.sent.isEmpty()&&images.sent.isEmpty(),"no fabricated server identity or automatic sending")
  ui.actions.cancel();idle(runtime)
 }
}
fun testImagePreparationGate(){
 for(kind in listOf("account","disable"))withRuntime("image-preparation-$kind") {runtime,_ ->
  val stored=original(type=3,account="")
  WeChatApis.messages.storeApi.original=stored
  QuoteAiImageSource.beforeAccess={
   if(kind=="account")WeChatApis.accountApi.id="account-b" else QuoteAiSettings.enabled=false
  }
  val ui=panel(runtime,quote(title="#豆饱 蓝色头发",type=3))
  until("revoked image preparation closes review"){ui.closed};idle(runtime)
  expect(QuoteAiImageSource.expectedAccounts.single()=="account-a","Runtime supplies immutable task account even when stored source has no account")
  expect(QuoteAiImageSource.prepared.isEmpty(),"preparation gate cancels before host image access without requiring progress")
  expect(QuoteAiClient.calls.isEmpty()&&sender.sent.isEmpty()&&images.sent.isEmpty(),"revoked image preparation has no model or send side effect")
 }
}
fun testMissingReferenceMetadata(){withRuntime("missing-reference-metadata") {runtime,_ ->
 val room="fixture@chatroom";WeChatApis.chatApi.talker=room
 val source="<msgsource><img cdnthumburl=\"thumb-cdn\" cdnthumbaeskey=\"thumb-key\" /></msgsource>"
 val extra="<fromusr>other-member</fromusr><chatusr>$room</chatusr><imgpath>vfs://received/原图</imgpath>$source<image href=\"vfs://received/预览\"/>"
 val cover="<img imgpath=\"outer-cover\" href=\"outer-href\"/><msgsource><img imgpath=\"outer-source\"/></msgsource>"
 for(stored in listOf<WeChatMessage?>(null,original(talker="foreign",type=3),original(account="account-b",type=3),original(svr=99,type=3))){
  WeChatApis.messages.storeApi.original=stored
  val p=plan(Plan(result={dir->QuoteAiResult(images=listOf(output(dir,"metadata.png")))}))
  val ui=panel(runtime,quote(title="#豆饱 蓝色头发",type=3,talker=room,quoteContent="[图片]",referExtra=extra,cover=cover+"<img fromusername='account-a'/>"));ready(runtime,ui)
  val resolved=QuoteAiImageSource.prepared.last();val metadata=QuoteAiImageSource.quotedContents.last()
  expect(resolved.msgId==0L&&resolved.msgSvrId==88L&&resolved.isIncoming(),"missing/foreign stored image remains transient; no fabricated local ID")
  expect(resolved.talker==room&&resolved.selfWxId=="account-a"&&resolved.sendTalker()=="other-member","transient source keeps actual chat/account/quoted sender")
  expect(resolved.imagePath=="vfs://received/原图"&&resolved.msgSource==source.removePrefix("<msgsource>").removeSuffix("</msgsource>"),"selected path and msgsource survive unavailable store")
  expect(metadata.contains("<img imgpath=\"vfs://received/预览\"/>")&&resolved.bodyContent()==metadata,"image href normalized into Source imgpath contract")
  expect(!metadata.contains("outer-")&&!resolved.content.contains("outer-"),"outer appmsg cover/source excluded from both Source inputs")
  expect(p.input?.editImage==true&&p.input?.imageFile?.isFile==true,"missing stored image still reaches edit client")
  ui.actions.cancel();idle(runtime)
 }
 WeChatApis.messages.storeApi.original=null
 plan(Plan(result={dir->QuoteAiResult(images=listOf(output(dir,"mine.png")))}))
  val mine=panel(runtime,quote(title="#豆饱 改背景",type=3,talker=room,quoteContent="[图片]",referExtra=extra.replace("other-member","account-a"),cover=cover+"<emoji fromusername='other-member'/>"));ready(runtime,mine)
 val pending=QuoteAiImageSource.prepared.last()
 expect(!pending.isIncoming()&&pending.msgId==0L&&pending.msgSvrId==88L&&pending.talker==room,"own pending group image waits on outgoing path without a fabricated row id")
 mine.actions.cancel();idle(runtime)
 val stored=WeChatMessage(903,88,3,1,0,System.currentTimeMillis(),room,"other-member:\n<msg><img /></msg>","native-token","","",0,"native-source","account-a")
 WeChatApis.messages.storeApi.original=stored
 plan(Plan(result={dir->QuoteAiResult(images=listOf(output(dir,"stored.png")))}))
 val ui=panel(runtime,quote(title="#豆饱 蓝色头发",type=3,talker=room,quoteContent="[图片]",referExtra=extra,cover=cover));ready(runtime,ui)
 expect(QuoteAiImageSource.prepared.last()===stored&&stored.imagePath=="native-token"&&stored.msgSource=="native-source","identity-checked stored object and native fields remain untouched")
 expect(QuoteAiImageSource.quotedContents.last().contains("vfs://received/预览"),"stored source also gets selected quote metadata as fallback")
 ui.actions.cancel();idle(runtime)
}}
fun testCancel(){withRuntime("cancel") {runtime,_ ->
 val p=plan(Plan(gated=true,ignoreInterrupt=true,result={QuoteAiResult("late answer")}));val ui=panel(runtime);entered(p)
 val old=future(runtime,ui);ui.actions.cancel();Handler.drain();val rendered=ui.snapshots.size
 until("cancel interrupts future"){p.interruptions.get()>0}
 expect(old.isCancelled&&p.client!!.cancellations.get()==1,"cancel client and future")
 expect(ui.closed&&sessions(runtime).isEmpty(),"cancel closes panel and removes session")
 p.emit("下载迟到图片");p.release.countDown();idle(runtime)
 expect(ui.snapshots.size==rendered&&sender.sent.isEmpty()&&images.sent.isEmpty(),"late result/progress neither displayed nor sent")
 ui.actions.send("late manual",0);ui.actions.generate("late generate");idle(runtime)
 expect(sender.sent.isEmpty()&&QuoteAiClient.calls.size==1,"cancelled actions cannot restart or send")
}}
fun testRegenerate(){withRuntime("regenerate") {runtime,_ ->
 val old=plan(Plan(gated=true,ignoreInterrupt=true,result={dir->QuoteAiResult("obsolete",listOf(output(dir,"obsolete.png")))}))
 val ui=panel(runtime,quote(title="#豆饱 改图",type=3));entered(old);val previous=future(runtime,ui)
 val quoted=checkNotNull(ui.latest().originalImage)
 expect(quoted==old.input?.imageFile,"editing holds original before regeneration")
 val fresh=plan(Plan(gated=true,result={dir->QuoteAiResult(images=listOf(output(dir,"fresh.png")))}))
 ui.actions.generate("  new planet  ");Handler.drain();entered(fresh)
 val snapshot=ui.latest()
 expect(snapshot.revision==1L&&!snapshot.generationMode&&snapshot.description=="new planet","edit changes revision and prompt")
 expect(snapshot.originalImage==quoted&&snapshot.resultImages.isEmpty()&&snapshot.resultText.isEmpty(),"edit retains quoted source and revokes results")
 expect(previous.isCancelled&&old.client!!.cancellations.get()==1,"generate cancels previous client/future")
 expect(fresh.input?.generateImage==false&&fresh.input?.editImage==true&&fresh.input?.imageFile==quoted&&fresh.input?.quotedText=="[引用图片]","new prompt edits the quoted source")
 expect(QuoteAiImageSource.prepared.size==1,"new description does not reread quoted image")
 val size=ui.snapshots.size;old.emit("下载旧代结果");Handler.drain();expect(ui.snapshots.size==size,"old progress rejected")
 old.release.countDown();until("old client returned"){old.returned.count==0L}
 until("old worker returned while new is blocked"){executor(runtime).activeCount==1}
 Handler.drain();expect(ui.latest().revision==1L&&ui.latest().resultImages.isEmpty(),"old completion cannot cover new generation")
 fresh.emit("模型处理中");Handler.drain();expect(ui.latest().phase==QuoteAiTaskPhase.WORKING,"new progress accepted")
 fresh.release.countDown();ready(runtime,ui)
 expect(ui.latest().resultImages.single().name=="fresh.png"&&sender.sent.isEmpty()&&images.sent.isEmpty(),"new READY remains manual")
 ui.actions.send("",0);idle(runtime);expect(images.sent.single().second.endsWith("fresh.png"),"only new generation can be sent")
}}
fun testReadyRegenerate(){withRuntime("ready-regenerate") {runtime,_ ->
 plan(Plan(result={dir->QuoteAiResult("old text",listOf(output(dir,"old.png")))}));val ui=panel(runtime);ready(runtime,ui)
 expect(ui.latest().imageTask,"image result on chat task routes to image review")
 val before=QuoteAiClient.calls.size;ui.actions.generate("  ");Handler.drain();expect(ui.latest().revision==0L&&QuoteAiClient.calls.size==before,"blank regeneration does not revoke READY")
 val fresh=plan(Plan(gated=true,result={dir->QuoteAiResult(images=listOf(output(dir,"new.png")))}));ui.actions.generate("new prompt");entered(fresh);Handler.drain()
 expect(ui.latest().revision==1L&&ui.latest().resultImages.isEmpty()&&ui.latest().resultText.isEmpty(),"regenerate clears completed old results")
 ui.actions.send("old text",0);expect(images.sent.isEmpty()&&sender.sent.isEmpty(),"old READY revoked before new result")
 fresh.release.countDown();ready(runtime,ui);ui.actions.cancel();Handler.drain()
}}
fun testRepeatedQuotedEdit(){withRuntime("repeat-quoted-edit") {runtime,_ ->
 val first=plan(Plan(result={dir->QuoteAiResult(images=listOf(output(dir,"first.png")))}))
 val ui=panel(runtime,quote(title="#豆饱 换成黑色",type=3));ready(runtime,ui)
 val source=checkNotNull(first.input?.imageFile);val originalBytes=source.readBytes()
 val firstOutput=ui.latest().resultImages.single()
 val second=plan(Plan(gated=true,result={dir->QuoteAiResult(images=listOf(output(dir,"second.png")))}))
 ui.actions.generate("换成蓝色");entered(second)
 expect(second.input?.question=="换成蓝色"&&second.input?.editImage==true&&!second.input!!.generateImage,"second edit applies replacement description")
 expect(second.input?.imageFile==source&&second.input?.imageFile!=firstOutput,"second edit uses immutable source instead of first output")
 until("second source published"){ui.latest().revision==1L&&ui.latest().originalImage==source}
 expect(ui.latest().resultImages.isEmpty()&&QuoteAiImageSource.prepared.size==1,"old result revoked without another download")
 second.release.countDown();ready(runtime,ui)
 val failed=plan(Plan(error=java.io.IOException("edit failed")))
 ui.actions.generate("换成绿色");entered(failed);until("third edit failed"){ui.latest().phase==QuoteAiTaskPhase.FAILED};idle(runtime)
 expect(failed.input?.imageFile==source&&ui.latest().originalImage==source,"failure retains quoted source")
 val retry=plan(Plan(result={dir->QuoteAiResult(images=listOf(output(dir,"retry.png")))}))
 ui.actions.generate("再换成红色");ready(runtime,ui)
 expect(retry.input?.imageFile==source&&retry.input?.editImage==true&&!retry.input!!.generateImage,"retry still edits source")
 expect(ui.latest().revision==3L&&source.readBytes().contentEquals(originalBytes)&&QuoteAiImageSource.prepared.size==1,"consecutive edits preserve original bytes and prepare only once")
 ui.actions.cancel();Handler.drain()
}}
fun testMissingQuotedEdit(){withRuntime("missing-quoted-edit") {runtime,_ ->
 plan(Plan(result={dir->QuoteAiResult(images=listOf(output(dir,"first.png")))}))
 val ui=panel(runtime,quote(title="#豆饱 黑色",type=3));ready(runtime,ui)
 val source=checkNotNull(ui.latest().originalImage);expect(source.delete(),"remove source fixture")
 val calls=QuoteAiClient.calls.size;ui.actions.generate("蓝色")
 until("missing original reported"){ui.latest().phase==QuoteAiTaskPhase.FAILED};idle(runtime)
 expect(QuoteAiClient.calls.size==calls&&ui.latest().originalImage==source,"missing source fails before inference and never switches to text generation")
 expect(ui.latest().error.contains("引用原图已失效"),"missing source reports actionable reason")
 ui.actions.cancel();Handler.drain()
}}
fun testInitialGeneration(){withRuntime("generation-command") {runtime,_ ->
 for(command in listOf("/generate red planet","生新图 蓝色星球")){
  val p=plan(Plan(result={dir->QuoteAiResult(images=listOf(output(dir,"generated.png")))}));val ui=panel(runtime,quote(title="#豆饱 $command",type=3));ready(runtime,ui)
  expect(p.input?.generateImage==true&&p.input?.imageFile==null&&p.input?.quotedText==""&&p.input?.editImage==false,"initial generation bypasses original $command")
  expect(QuoteAiImageSource.prepared.isEmpty()&&ui.latest().originalImage==null,"generation has no source preview")
  ui.actions.cancel();Handler.drain()
 }
 expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"generation never auto sends")
}}
private fun routingTask(runtime:QuoteAiRuntime,title:String,type:Int,question:String,edit:Boolean=false,generate:Boolean=false){
 val preparedBefore=QuoteAiImageSource.prepared.size
 val p=plan(Plan(result={dir->if(edit||generate)QuoteAiResult(images=listOf(output(dir,"routed.png")))else QuoteAiResult("chat answer")}))
 val ui=panel(runtime,quote(title=title,type=type));ready(runtime,ui)
 val input=p.input!!;val hasImage=!generate&&type and 0xffff==3
 expect(input.question==question,"keyword stripped once: $title")
 expect(input.editImage==edit&&input.generateImage==generate,"keyword selects client mode: $title/$type")
 expect((input.imageFile?.isFile==true)==hasImage,"quoted image prepared only for vision/edit: $title/$type")
 expect(input.quotedText==when{generate->"";hasImage->"[引用图片]";else->"quoted text"},"quoted context matches mode: $title/$type")
 expect(QuoteAiImageSource.prepared.size-preparedBefore==if(hasImage)1 else 0,"source preparation count: $title/$type")
 expect(ui.latest().imageTask==(edit||generate)&&ui.latest().generationMode==generate,"review mode matches keyword: $title/$type")
 expect(ui.latest().originalImage==input.imageFile,"review source preview matches request: $title/$type")
 expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"routing never auto sends: $title/$type")
 ui.actions.cancel();Handler.drain()
}
fun testKeywordRouting(){withRuntime("keyword-routing") {runtime,_ ->
 for(type in listOf(1,3))for(question in listOf("改图","把背景换成蓝色","生成一张猫","/generate blue sky","红鼻子"))
  routingTask(runtime,"#豆包 $question",type,question)
 for(question in listOf("蓝色背景","红鼻子","问题","怎么修改图片","/generatex sky"))
  routingTask(runtime,"#豆饱 $question",3,question,edit=true)
 for(question in listOf("蓝色城市","/edit please","改图"))
  routingTask(runtime,"#豆饱 $question",1,question,generate=true)
 for(question in listOf("/generate blue sky","生新图 蓝色星球","生成一张猫"))
  routingTask(runtime,"#豆饱 $question",3,question,generate=true)
}}
fun testCustomKeywords(){withRuntime("keyword-custom") {runtime,_ ->
 QuoteAiSettings.chatValue="@对话";QuoteAiSettings.imageValue="@绘图"
 for(title in listOf("#豆包 改图","#豆饱 蓝色背景","@对话外 问题","@绘图外 城市","前文@对话 问题"))runtime.onMessage(quote(title=title,type=3))
 idle(runtime);expect(QuoteAiTaskPanel.shown.isEmpty()&&QuoteAiClient.calls.isEmpty()&&sender.sent.isEmpty(),"custom keywords replace defaults and retain strict boundary")
 routingTask(runtime," @对话：改图",3,"改图")
 routingTask(runtime,"@绘图，蓝色背景",3,"蓝色背景",edit=true)
 routingTask(runtime,"@绘图 城市",1,"城市",generate=true)
 QuoteAiSettings.chatValue="#豆饱";QuoteAiSettings.imageValue="#豆包"
 routingTask(runtime,"#豆饱 /generate blue sky",3,"/generate blue sky")
 routingTask(runtime,"#豆包 蓝色背景",3,"蓝色背景",edit=true)
 for((chat,image) in listOf("#豆" to "#豆饱","#豆饱" to "#豆")){
  QuoteAiSettings.chatValue=chat;QuoteAiSettings.imageValue=image
  routingTask(runtime,"$chat 改图",3,"改图")
  routingTask(runtime,"$image 蓝色背景",3,"蓝色背景",edit=true)
 }
}}
fun testInvalidKeywords(){withRuntime("keyword-invalid") {runtime,_ ->
 for((chat,image) in listOf("#相同" to "#相同","#豆" to "#豆:图","#豆：图" to "#豆","" to "#豆饱","#豆包" to " ","#bad chat" to "#绘图")){
  QuoteAiSettings.chatValue=chat;QuoteAiSettings.imageValue=image
  for(title in listOf("$chat 问题","$image 蓝色背景"))runtime.onMessage(quote(title=title,type=3))
  idle(runtime)
  expect(QuoteAiTaskPanel.shown.isEmpty()&&QuoteAiClient.calls.isEmpty()&&QuoteAiImageSource.prepared.isEmpty()&&sender.sent.isEmpty(),"invalid settings fail closed before panel/client/notice: $chat/$image")
 }
 QuoteAiSettings.chatValue="#同词";QuoteAiSettings.imageValue="#同词"
 val retry=quote(title="#同词 改图",type=3);runtime.onMessage(retry);idle(runtime)
 expect(QuoteAiTaskPanel.shown.isEmpty(),"colliding stored keywords produce no task")
 QuoteAiSettings.imageValue="#绘图"
 val p=plan();val ui=panel(runtime,retry);ready(runtime,ui)
 expect(p.input?.question=="改图"&&p.input?.editImage==false&&p.input?.generateImage==false,"corrected configuration admits previously ignored identity as chat")
 ui.actions.cancel();Handler.drain()
}}
fun testFailures(){withRuntime("failures") {runtime,_ ->
 data class Failure(val name:String,val error:Exception?,val expected:String,val result:QuoteAiResult=QuoteAiResult("answer"),val image:Boolean=false)
 val cases=listOf(
  Failure("timeout",java.io.InterruptedIOException("socket secret-key"),"请求超时或已中断"),
  Failure("credentials",java.io.IOException("secret-key / image-secret\nshort"),"[密钥] / [密钥] short"),
  Failure("url",java.io.IOException("secret-key https://site/private?key=image-secret"),"接口请求失败"),
  Failure("markup",java.io.IOException("<html>secret-key</html>"),"接口请求失败"),
  Failure("long",java.io.IOException("x".repeat(161)),"接口请求失败"),
  Failure("blank",java.io.IOException(" \n\t"),"任务执行失败"),
  Failure("short client failure",QuoteAiException("模型拒绝请求"),"模型拒绝请求"),
  Failure("empty result",null,"模型没有返回结果",QuoteAiResult()),
  Failure("image has text only",null,"模型没有返回图片",QuoteAiResult("text"),true)
 )
 for(case in cases){
  val count=sender.sent.size;plan(Plan(error=case.error,result={case.result}));val ui=panel(runtime,quote(title=if(case.image)"#豆饱 改图" else "#豆包 query",type=if(case.image)3 else 1))
  until("failure ${case.name}"){ui.latest().phase==QuoteAiTaskPhase.FAILED};idle(runtime)
  val notices=sender.sent.drop(count)
  expect(notices.size==1&&notices.single().first=="source-chat"&&notices.single().second.startsWith("AI失败：")&&notices.single().second.contains(case.expected),"short failure ${case.name}")
  expect(notices.all{it.second.length<=95&&!it.second.contains("secret-key")&&!it.second.contains("image-secret")&&!it.second.contains("https://")},"failure redaction ${case.name}")
  ui.actions.send("ignored",0);Handler.drain();expect(sender.sent.size==count+1,"failed send refused ${case.name}")
  ui.actions.cancel();Handler.drain()
 }
  val before=QuoteAiClient.calls.size;val ui=panel(runtime,quote(title="#豆包"));until("empty question failure"){ui.latest().phase==QuoteAiTaskPhase.FAILED};idle(runtime)
  expect(sender.sent.last().second.contains("填写问题")&&QuoteAiClient.calls.size==before,"empty prompt fails before client execute")
  ui.actions.cancel();Handler.drain()
  QuoteAiImageSource.failure=java.net.SocketTimeoutException("private image URL https://secret/image?key=secret-key")
  val imageTimeout=panel(runtime,quote(title="#豆包 识别图片",type=3))
  until("image preparation timeout"){imageTimeout.latest().phase==QuoteAiTaskPhase.FAILED};idle(runtime)
  expect(imageTimeout.latest().error=="读取引用原图超时，请重试","8080 original preparation reports its real stage")
  expect(sender.sent.last().second=="AI失败：读取引用原图超时，请重试"&&QuoteAiClient.calls.size==before,"media timeout never reaches inference or exposes native details")
  imageTimeout.actions.cancel();Handler.drain();QuoteAiImageSource.failure=null
 }}
fun testSendFailure(){withRuntime("send-failure") {runtime,_ ->
 plan();val ui=panel(runtime);ready(runtime,ui);sender.accepted=false
 ui.actions.send("edited",0);idle(runtime)
 expect(ui.latest().phase==QuoteAiTaskPhase.FAILED&&sender.sent.any{it.second.contains("文字结果发送失败")},"text send rejection is a short failed state")
 val before=sender.sent.size;ui.actions.send("double",0);idle(runtime);expect(sender.sent.size==before,"rejected send cannot be double submitted")
 ui.actions.cancel();Handler.drain();sender.accepted=true
 plan(Plan(result={dir->QuoteAiResult(images=listOf(output(dir,"send.png")))}));val image=panel(runtime,quote(title="#豆饱 改图",type=3));ready(runtime,image);images.accepted=false
 image.actions.send("",0);idle(runtime)
 until("image send rejection reaches review"){image.latest().phase==QuoteAiTaskPhase.FAILED}
 idle(runtime)
 expect(sender.sent.last().second.contains("图片发送失败"),"image send rejection is a short failure: ${image.latest().phase}/${sender.sent.toList()}")
 image.actions.cancel();Handler.drain()
}}
fun testAccountAndLifecycle(){withRuntime("account-lifecycle") {runtime,_ ->
 val before=QuoteAiTaskPanel.shown.size;runtime.onMessage(quote());WeChatApis.accountApi.id="account-b";Handler.drain()
 expect(QuoteAiTaskPanel.shown.size==before&&QuoteAiClient.calls.isEmpty(),"account switch before main dispatch suppresses task")
 WeChatApis.accountApi.id="account-a"
 val p=plan(Plan(gated=true,ignoreInterrupt=true));val ui=panel(runtime);entered(p);val pending=future(runtime,ui)
 WeChatApis.accountApi.id="account-b";ui.actions.send("wrong account",0);Handler.drain()
 expect(pending.isCancelled&&p.client!!.cancellations.get()==1&&ui.closed,"live account change cancels session on action")
 p.release.countDown();idle(runtime);expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"account changed result and failure suppressed")
 WeChatApis.accountApi.id="account-a";val switched=plan(Plan(gated=true));val switchedUi=panel(runtime);entered(switched)
 WeChatApis.accountApi.id="account-b";switched.release.countDown();idle(runtime)
 expect(switchedUi.closed&&sessions(runtime).isEmpty()&&switchedUi.latest().phase==QuoteAiTaskPhase.CANCELLED,"account switch closes panel when old request completes without an action")
 expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"account-switched completion has no answer or failure notice")
 WeChatApis.accountApi.id="account-a";val readyPlan=plan();val readyUi=panel(runtime);ready(runtime,readyUi);WeChatApis.accountApi.id="account-b"
 readyUi.actions.send("wrong account",0);idle(runtime);expect(readyUi.closed&&sender.sent.isEmpty(),"account change after READY rejects send")
 WeChatApis.accountApi.id="account-a";val active=plan(Plan(gated=true,ignoreInterrupt=true));val activeUi=panel(runtime);entered(active);val running=future(runtime,activeUi)
 WeChatApis.lifecycleApi.event(Activity());Handler.drain();expect(!activeUi.closed,"other Activity destroy ignored")
 WeChatApis.lifecycleApi.event(WeChatApis.activityApi.value!!,false);Handler.drain();expect(!activeUi.closed,"non-destroy lifecycle ignored")
 WeChatApis.activityApi.value!!.isDestroyed=true;WeChatApis.lifecycleApi.event(WeChatApis.activityApi.value!!);Handler.drain()
 expect(activeUi.closed&&running.isCancelled&&active.client!!.cancellations.get()==1,"own Activity destroy cancels client and future")
 active.release.countDown();idle(runtime);expect(sender.sent.isEmpty()&&activeUi.latest().resultText.isEmpty(),"destroyed Activity has no late output")
 expect(readyPlan.returned.count==0L,"READY client already completed")
}}
fun testClose(){withRuntime("close") {runtime,_ ->
 val p=plan(Plan(gated=true,ignoreInterrupt=true));val ui=panel(runtime);entered(p);val running=future(runtime,ui)
 runtime.close();Handler.drain()
 expect(ui.closed&&running.isCancelled&&p.client!!.cancellations.get()==1&&sessions(runtime).isEmpty(),"close cancels and releases all sessions")
 expect(WeChatApis.lifecycleApi.listeners.isEmpty(),"close unsubscribes lifecycle")
 p.emit("late close progress");p.release.countDown();until("closed worker exits"){executor(runtime).isTerminated};Handler.drain()
 expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"closed runtime has no late answer or failure")
}}
fun testHostAdmission(){withRuntime("host-admission") {runtime,_ ->
 WeChatApis.activityApi.value=null;runtime.onMessage(quote());idle(runtime)
 expect(QuoteAiTaskPanel.shown.isEmpty()&&sender.sent.last().second.contains("当前页面"),"missing Activity short failure")
 for(mode in 0..3){
  val activity=Activity();when(mode){0->activity.isFinishing=true;1->activity.isDestroyed=true;2->activity.window!!.decorView!!.isAttachedToWindow=false;3->activity.window!!.decorView!!.windowToken=null}
  WeChatApis.activityApi.value=activity;runtime.onMessage(quote());Handler.drain()
 }
 expect(QuoteAiTaskPanel.shown.isEmpty()&&QuoteAiClient.calls.isEmpty(),"finishing/destroyed/detached/tokenless Activity refused")
 WeChatApis.activityApi.value=Activity();WeChatApis.chatApi.talker="other-chat";runtime.onMessage(quote());Handler.drain()
 // execute() may hold a firstTask before activeCount is incremented; await the actual effect.
 until("chat mismatch notification delivered"){sender.sent.any{it.second.contains("聊天已切换")}}
 idle(runtime)
 expect(sender.sent.last().first=="source-chat"&&sender.sent.last().second.contains("聊天已切换"),"chat mismatch never attaches review to other talker")
 WeChatApis.chatApi.talker="source-chat";QuoteAiTaskPanel.reject=true;runtime.onMessage(quote());Handler.drain()
 until("panel rejection notification delivered"){sender.sent.any{it.second.contains("任务面板打开失败")}}
 idle(runtime)
 expect(sender.sent.last().second.contains("任务面板打开失败")&&sessions(runtime).isEmpty(),"panel opening rejection cleans session")
}}
fun testCapacityAndRejection(){withRuntime("capacity-rejection") {runtime,_ ->
 val blocked=mutableListOf<Plan>();val panels=mutableListOf<QuoteAiTaskPanel>()
 repeat(4){blocked+=plan(Plan(gated=true));panels+=panel(runtime)}
 until("two workers occupied"){QuoteAiClient.calls.size==2}
 runtime.onMessage(quote());Handler.drain()
 until("fifth review rejected"){sender.sent.any{it.second.contains("任务面板已满")}}
 expect(QuoteAiTaskPanel.shown.size==4&&sessions(runtime).size==4,"four review panel limit")
 panels.forEach{it.actions.cancel()};blocked.forEach{it.release.countDown()};idle(runtime)
 expect(panels.all{it.closed}&&sessions(runtime).isEmpty(),"queued and running sessions canceled")
 QuoteAiClient.plans.clear();executor(runtime).shutdown()
 plan();val rejected=panel(runtime);until("worker rejection surfaced"){rejected.latest().phase==QuoteAiTaskPhase.FAILED};idle(runtime)
 expect(sender.sent.last().second.contains("任务繁忙")&&future(runtime,rejected).isCancelled,"rejected executor cancels future and reports short failure")
 rejected.actions.cancel();Handler.drain()
}}
fun testQueuedFailureInvalidation(){withRuntime("queued-failure") {runtime,_ ->
 val blocked=CountDownLatch(1);val release=CountDownLatch(1)
 sender.hook={_,text->if(text.contains("当前页面")){blocked.countDown();release.await()};true}
 try{
  WeChatApis.activityApi.value=null;runtime.onMessage(quote());until("failure sender occupied"){blocked.count==0L};WeChatApis.activityApi.value=Activity()
  plan(Plan(error=java.io.IOException("obsolete cancel failure")));val cancelled=panel(runtime)
  until("cancel failure queued"){cancelled.latest().phase==QuoteAiTaskPhase.FAILED&&executor(runtime,"failures").queue.size==1}
  cancelled.actions.cancel();Handler.drain();release.countDown();idle(runtime)
  expect(sender.sent.none{it.second.contains("obsolete cancel failure")},"cancel invalidates queued failure notification")
 }finally{release.countDown();sender.hook=null}
 val blocked2=CountDownLatch(1);val release2=CountDownLatch(1)
 sender.hook={_,text->if(text.contains("当前页面")){blocked2.countDown();release2.await()};true}
 try{
  WeChatApis.activityApi.value=null;runtime.onMessage(quote());until("second failure sender occupied"){blocked2.count==0L};WeChatApis.activityApi.value=Activity()
  plan(Plan(error=java.io.IOException("obsolete generation failure")));val ui=panel(runtime)
  until("generation failure queued"){ui.latest().phase==QuoteAiTaskPhase.FAILED&&executor(runtime,"failures").queue.size==1}
  val fresh=plan(Plan(gated=true,result={dir->QuoteAiResult(images=listOf(output(dir,"retry.png")))}));ui.actions.generate("retry fresh");entered(fresh)
  release2.countDown();until("old failure notification drained"){executor(runtime,"failures").activeCount==0&&executor(runtime,"failures").queue.isEmpty()}
  expect(sender.sent.none{it.second.contains("obsolete generation failure")},"new revision invalidates queued failure notification")
  fresh.release.countDown();ready(runtime,ui);ui.actions.cancel();Handler.drain()
 }finally{release2.countDown();sender.hook=null}
}}
fun testFiles(){
  group="cache";val context=Context(File(root,"cache-policy").also{it.mkdirs()});val directory=QuoteAiFiles.create(context)
  val cache=directory.parentFile;val old=System.currentTimeMillis()-172_800_000
  val original=output(directory,"retained.png").also{it.setLastModified(old)};directory.setLastModified(old)
  val expired=File(cache,"expired").also{it.mkdirs();output(it,"old").setLastModified(old);it.setLastModified(old)}
  val recent=File(cache,"recent").also{it.mkdirs();output(it,"new")}
  val second=QuoteAiFiles.create(context)
  expect(original.isFile&&directory.isDirectory,"active old preview retained during pruning")
  expect(!expired.exists()&&recent.isDirectory,"only expired inactive directories pruned")
   QuoteAiFiles.release(directory, retainForSend=true)
  val historical=File(cache,"historical-release").also{it.mkdirs();output(it,"old-sent.png").setLastModified(old);it.setLastModified(old)}
  val third=QuoteAiFiles.create(context)
  expect(directory.isDirectory&&original.isFile&&second.isDirectory&&third.isDirectory,"just-released old preview retained for async host send")
  expect(!historical.exists(),"historical released cache eligible after its retention window")
  QuoteAiFiles.release(second);QuoteAiFiles.release(third)
  val huge=File(cache,"quota");RandomAccessFile(huge,"rw").use{it.setLength(256L*1024*1024)}
  exception("256MiB cache cap enforced"){QuoteAiFiles.create(context)}
  expect(huge.delete(),"quota fixture released")
}
private fun draft(runtime:QuoteAiRuntime,source:WeChatMessage=original()):QuoteAiTaskPanel.Prompt {
 val before=QuoteAiTaskPanel.prompts.size;val calls=QuoteAiClient.calls.size
 runtime.onLongPress(WeChatApis.activityApi.value!!,source);Handler.drain()
 expect(QuoteAiTaskPanel.prompts.size==before+1&&QuoteAiClient.calls.size==calls,"prompt before model invocation")
 return QuoteAiTaskPanel.prompts.last()
}
private fun testLongPressText()=withRuntime("long-press-text"){runtime,ctx ->
 val activity=WeChatApis.activityApi.value!!
 runtime.onLongPress(activity,original());Handler.drain()
 expect(QuoteAiTaskPanel.prompts.isEmpty(),"default off")
 QuoteAiSettings.longPress=true;QuoteAiSettings.enabled=false;runtime.onLongPress(activity,original());Handler.drain()
 QuoteAiSettings.enabled=true
 for(msg in listOf(original(type=34),original(type=49),original(id=0),original(account=""),original(account="other"),original(talker="elsewhere")))runtime.onLongPress(activity,msg)
 runtime.onLongPress(Activity(),original());Handler.drain()
 expect(QuoteAiTaskPanel.prompts.isEmpty(),"master, type, row, live account, talker and visible owner required")
 val msg=WeChatMessage(777,88,1,1,0,1L,"group@chatroom","wxid_member:\n"+"长消息".repeat(50),"","","",0,"","account-a")
 WeChatApis.chatApi.talker=msg.talker
 val d=draft(runtime,msg);idle(runtime)
 expect(d.label=="长消息".repeat(50).take(80)&&!d.image&&!d.emoji,"short preview strips group sender")
 expect(QuoteAiClient.calls.isEmpty()&&sessions(runtime).isEmpty()&&ctx.cacheDir.listFiles().orEmpty().isEmpty(),"draft allocates no model, session or cache")
 val preset=QuoteAiConfig("active-chat","active-image");QuoteAiSettings.config=preset
 val task=plan();d.submit("  #豆饱 画一张是什么意思？  ",Mode.CHAT);d.submit("double",Mode.CHAT)
 val ui=QuoteAiTaskPanel.shown.single();ready(runtime,ui)
 expect(task.config===preset&&task.input==QuoteAiInput("#豆饱 画一张是什么意思？","长消息".repeat(50)),"active preset at submit, complete historical text and explicit mode")
 expect(sender.sent.isEmpty()&&images.sent.isEmpty()&&QuoteAiClient.calls.size==1,"no command message, no automatic answer and no double submit")
 ui.actions.send("审核后的回答",0);idle(runtime)
 expect(sender.sent.toList()==listOf(msg.talker to "审核后的回答")&&ui.closed,"only edited approved answer posted to original group")
 WeChatApis.chatApi.talker="source-chat";WeChatApis.messages.storeApi.original=original(type=3)
 val outgoing=quote(time=1,title="我写的回复",type=3,quoteContent="nested secret")
 repeat(2){
  val p=plan();val prompt=draft(runtime,outgoing);expect(prompt.label=="我写的回复","selected reply preview")
  prompt.submit("换一种说法",Mode.CHAT);val review=QuoteAiTaskPanel.shown.last();ready(runtime,review)
  expect(p.input==QuoteAiInput("换一种说法","我写的回复")&&WeChatApis.messages.storeApi.requests.isEmpty(),"outgoing reply uses visible title, not nested source; can ask twice")
  review.actions.cancel();Handler.drain()
 }
}
private fun testLongPressMedia()=withRuntime("long-press-media"){runtime,_ ->
 QuoteAiSettings.longPress=true
 val image=original(type=3);val emoji=original(type=47,out=1)
 fun imagePlan()=plan(Plan{dir->QuoteAiResult(images=listOf(output(dir,"one"),output(dir,"two")))})
 val vision=plan();val prompt=draft(runtime,image)
 expect(prompt.image&&!prompt.emoji&&prompt.label=="[图片]"&&QuoteAiImageSource.prepared.isEmpty(),"draft does not request the original")
 prompt.submit("识别图上的字",Mode.CHAT);val review=QuoteAiTaskPanel.shown.single();ready(runtime,review)
 expect(QuoteAiImageSource.prepared.single()===image&&QuoteAiImageSource.quotedContents.single().isEmpty(),"selected image handed to original preparation with no quote cover")
 expect(vision.input==QuoteAiInput("识别图上的字","[引用图片]",review.latest().originalImage)&&!review.latest().imageTask,"image recognition uses chat")
 expect(review.latest().sourceInfo==QuoteAiImageSource.sourceInfo,"source details go to existing review panel")
 review.actions.cancel();Handler.drain()
 val meaning=plan();draft(runtime,emoji).submit("这个表情是什么意思",Mode.CHAT)
 val recognized=QuoteAiTaskPanel.shown.last();ready(runtime,recognized)
 expect(meaning.input==QuoteAiInput("这个表情是什么意思","[引用图片]",recognized.latest().originalImage,emojiSource=true)&&
  recognized.latest().originalImage?.isFile==true&&!recognized.latest().imageTask,"manual sticker recognition uses chat and original bytes")
 recognized.actions.cancel();Handler.drain()
 for(src in listOf(image,emoji)){
  val p=imagePlan();val d=draft(runtime,src)
  expect(d.emoji==src.isEmoji()&&d.image==src.isImage(),"distinct media options")
  d.submit("生成新图这个字样改成蓝色",Mode.EDIT);val edit=QuoteAiTaskPanel.shown.last();ready(runtime,edit)
  val file=edit.latest().originalImage!!
  expect(p.config===QuoteAiSettings.config&&p.input==QuoteAiInput("生成新图这个字样改成蓝色","[引用图片]",file,true,false,src.isEmoji()),"explicit edit uses original and shared config")
  expect(edit.latest().imageTask&&!edit.latest().generationMode&&images.sent.size==if(src.isEmoji())1 else 0,"no media sent on READY")
  val again=imagePlan();edit.actions.generate("再改一次");ready(runtime,edit)
  expect(again.input?.imageFile==file&&again.input?.editImage==true&&again.input?.emojiSource==src.isEmoji(),"revision edits same immutable source")
  val selected=edit.latest().resultImages[1];edit.actions.send("ignored",1);idle(runtime)
  expect(images.sent.last()==(src.talker to selected.absolutePath)&&edit.closed,"only reviewed image selection sent as original")
 }
 for(src in listOf(original(),image,emoji)){
  val p=imagePlan();draft(runtime,src).submit("按描述画日落",Mode.GENERATE);val ui=QuoteAiTaskPanel.shown.last();ready(runtime,ui)
  expect(p.input==QuoteAiInput("按描述画日落","",generateImage=true)&&ui.latest().generationMode,"generation uses description only")
  ui.actions.cancel();Handler.drain()
 }
 expect(QuoteAiImageSource.prepared.toList()==listOf(image,image)&&QuoteAiEmojiSource.prepared.toList()==listOf(emoji,emoji),"recognition and edit read only their sources; fresh generation opens none")
 expect(sender.sent.isEmpty()&&images.sent.size==2&&WeChatApis.messages.storeApi.requests.isEmpty(),"no keyword or second reference lookup")
}
private fun testLongPressLifetime()=withRuntime("long-press-lifetime"){runtime,_ ->
 QuoteAiSettings.longPress=true;val a=WeChatApis.activityApi.value!!
 val old=draft(runtime);val active=draft(runtime);old.submit("stale",Mode.CHAT);active.submit("  \n",Mode.CHAT)
 expect(old.closed,"replaced draft dismissed")
 draft(runtime).submit("edit text",Mode.EDIT);draft(runtime,original(type=47)).submit("  ",Mode.CHAT)
 val changed=draft(runtime);WeChatApis.accountApi.id="other";changed.submit("stale",Mode.CHAT);WeChatApis.accountApi.id="account-a"
 val moved=draft(runtime);WeChatApis.chatApi.talker="elsewhere";moved.submit("stale",Mode.CHAT);WeChatApis.chatApi.talker="source-chat"
 val paused=draft(runtime);WeChatApis.activityApi.value=null;paused.submit("stale",Mode.CHAT);WeChatApis.activityApi.value=a
 val dead=draft(runtime);WeChatApis.lifecycleApi.event(a);Handler.drain();dead.submit("late",Mode.CHAT);expect(dead.closed,"destroyed owner revokes draft")
 val retired=draft(runtime);runtime.cancelLongPress();Handler.drain();expect(retired.closed,"switch closes a pending draft")
 val disabled=draft(runtime);runtime.cancelLongPress();disabled.submit("late",Mode.CHAT);Handler.drain()
 expect(QuoteAiTaskPanel.shown.isEmpty(),"old epoch revoked even before handler closes")
 val count=QuoteAiTaskPanel.prompts.size;runtime.onLongPress(a,original());runtime.cancelLongPress();idle(runtime)
 expect(QuoteAiTaskPanel.prompts.size==count&&QuoteAiClient.calls.isEmpty()&&QuoteAiTaskPanel.shown.isEmpty(),"stale or invalid submissions never run")
 QuoteAiTaskPanel.rejectPrompt=true;runtime.onLongPress(a,original());Handler.drain();QuoteAiTaskPanel.rejectPrompt=false
 QuoteAiTaskPanel.reject=true;draft(runtime).submit("question",Mode.CHAT);QuoteAiTaskPanel.reject=false;idle(runtime)
 expect(Toast.shown.size==2&&sender.sent.isEmpty()&&sessions(runtime).isEmpty(),"both window failures stay local")
 plan(Plan(error=IllegalStateException("model failed")));draft(runtime).submit("private question",Mode.CHAT);idle(runtime)
 val failed=QuoteAiTaskPanel.shown.last();expect(failed.latest().error=="model failed"&&sender.sent.isEmpty(),"manual request failure remains in local review")
 failed.actions.cancel();Handler.drain()
 plan();val auto=panel(runtime);ready(runtime,auto)
 val slow=plan(Plan(gated=true));draft(runtime).submit("question",Mode.CHAT);entered(slow);val busy=QuoteAiTaskPanel.shown.last()
 runtime.cancelLongPress();idle(runtime)
 expect(busy.closed&&slow.client!!.cancellations.get()==1&&!auto.closed&&sessions(runtime).size==1,"switch cancels manual requests but keeps keyword reviews")
 auto.actions.cancel();Handler.drain()
 plan();draft(runtime).submit("question",Mode.CHAT);val ui=QuoteAiTaskPanel.shown.last();ready(runtime,ui)
 WeChatApis.chatApi.talker="elsewhere";ui.actions.send("must not send",0);idle(runtime)
 expect(ui.closed&&sender.sent.isEmpty()&&images.sent.isEmpty(),"changed conversation discards manual review")
 WeChatApis.chatApi.talker="source-chat";plan();draft(runtime).submit("question",Mode.CHAT);val multi=QuoteAiTaskPanel.shown.last();ready(runtime,multi)
 sender.hook={_,_->WeChatApis.accountApi.id="switched";true};multi.actions.send("a".repeat(3100),0);idle(runtime)
 expect(sender.sent.single().second.length==3000&&multi.closed,"live account checked for every send part")
 WeChatApis.accountApi.id="account-a";val last=draft(runtime);runtime.close();Handler.drain();last.submit("late",Mode.CHAT)
 expect(last.closed&&sessions(runtime).isEmpty(),"close revokes pending input")
}
fun main(args:Array<String>){
 root=File(args[0]).also{it.mkdirs()}
 testLongPressText();testLongPressMedia();testLongPressLifetime()
 testTrigger();testState();testReview();testFilterAndOriginal();testImages();testSourceQuality();testReceivedImageRouting();testOutgoingLocalImageRouting();testOutgoingMissingIdImageRouting();testImagePreparationGate();testMissingReferenceMetadata();testEmojiEdits();testEmojiMetadataTypeInference();testEmojiIsolation();testCancel();testRegenerate();testReadyRegenerate()
 testRepeatedQuotedEdit();testMissingQuotedEdit();testInitialGeneration();testKeywordRouting();testCustomKeywords();testInvalidKeywords();testFailures();testSendFailure();testAccountAndLifecycle();testClose();testHostAdmission()
 testCapacityAndRejection();testQueuedFailureInvalidation();testFiles()
 println("PASS quote AI runtime/state/trigger: $assertions assertions")
 counts.forEach{(name,count)->println("  $name: $count")}
 println("Boundary: deterministic JVM host/Handler/Panel/Client doubles; real Runtime/TaskState/Trigger/WeChatMessage; no Android/device/network execution")
}
''',
}


def main(stubs: dict[str, str] | None = None, extra_sources: list[Path] | None = None) -> None:
    sys.stdout.reconfigure(encoding="utf-8")
    sys.stderr.reconfigure(encoding="utf-8")
    java, libraries, stdlib = compiler_tools()
    utf8 = ["-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8"]
    sources = SOURCES + (extra_sources or [])
    checked = list(dict.fromkeys(sources + [BASE / "QuoteAiFeature.kt"]))
    before = source_hashes(checked)
    temp_root = Path(os.environ.get("HCHAT_TEST_TMP", str(ROOT.parent.parent)))
    try:
        with tempfile.TemporaryDirectory(prefix=".quote-runtime-", dir=temp_root) as td:
            temp = Path(td)
            output = temp / "out"
            output.mkdir()
            fixtures = []
            for name, text in (STUBS if stubs is None else stubs).items():
                path = temp / name
                path.write_text(text, encoding="utf-8")
                fixtures.append(path)
            arguments = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn",
                         "-classpath", str(stdlib), "-d", str(output), *map(str, sources + fixtures)]
            argfile = temp / "compile.args"
            argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"' for arg in arguments), encoding="utf-8")
            subprocess.run([java, *utf8, "-Xmx384m", "-cp", str(libraries / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                            "@" + str(argfile)], check=True, timeout=90)
            subprocess.run([java, *utf8, "-cp", os.pathsep.join([str(output), str(stdlib)]),
                            "t.mma.hooks.items.quoteai.MainKt", str(temp / "cache")], check=True, timeout=90)
        feature = (BASE / "QuoteAiFeature.kt").read_text(encoding="utf-8")
        assert "changes.subscribe" in feature and "change.isInsert()" in feature
        assert "message().observe()" not in feature and feature.count("changes.subscribe") == 1
        assert "QuoteAiMenu(context, ::enabled)" in feature and "owner.onLongPress(activity, message)" in feature
        assert "DexInstallScheduler.Stage.WARMUP" in feature and "installNativeDownload(context)" in feature
        assert "subscription != null && imagesReady" in feature
        assert "if (subscription != null) return@install imagesReady" in feature
        print("PASS one insert-only observation source plus independent opt-in menu using the same runtime")
    finally:
        after = source_hashes(checked)
        changed = [name for name in before if before[name] != after[name]]
        if changed:
            raise RuntimeError("Production sources changed during regression; rerun required: " + ", ".join(changed))
        digest = hashlib.sha256("\n".join(f"{name}:{value}" for name, value in sorted(after.items())).encode()).hexdigest()
        print(f"PASS production SHA256 unchanged: {digest} ({len(after)} sources)")


if __name__ == "__main__":
    main()
