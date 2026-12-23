"""Execute real native-UI adapter and Runtime with exact-package host fixtures.

The adapter uses real java.lang.reflect Method/Field calls through a narrow
KavaReflector fixture; this is not a mocked adapter-output or source-text test.
Handler dispatch and decor animation frames are pumped independently. Host ABI
fixtures prove arguments/ownership, not live WeChat eligibility or native results.
No Gradle, device, model request, network, or automatically sent chat message.
"""
from __future__ import annotations

from test_quote_ai_runtime import BASE, STUBS, main as run_runtime


FIXTURES = {
    "FeatureContext.kt": '''package t.mma.hooks.core
class FeatureContext(private val host:android.content.Context,private val loader:ClassLoader) {
 fun hostContext()=host
 fun hostClassLoader()=loader
}
''',
    "KavaReflector.kt": '''package t.mma.utils
import java.lang.reflect.Field
import java.lang.reflect.Method
object KavaReflector {
 val lookups=mutableListOf<String>()
 var failField=""
 fun loadClass(name:String?,loader:ClassLoader?):Class<*>? {
  lookups+="class:$name";return runCatching{Class.forName(name,false,loader)}.getOrNull()
 }
 fun findDeclaredMethod(type:Class<*>?,name:String?,vararg parameters:Class<*>):Method? {
  lookups+="method:${type?.name}#$name";return runCatching{type!!.getDeclaredMethod(name,*parameters).also{it.isAccessible=true}}.getOrNull()
 }
 fun findDeclaredField(type:Class<*>?,name:String?):Field? {
  lookups+="field:${type?.name}#$name";return runCatching{type!!.getDeclaredField(name).also{it.isAccessible=true}}.getOrNull()
 }
 fun readFieldOrThrow(field:Field?,receiver:Any?):Any? {
  val selected=checkNotNull(field);check("${selected.declaringClass.name}#${selected.name}"!=failField){"injected field access error"}
  if(selected.declaringClass.name=="r24.o0"&&selected.name=="b")check(Thread.holdsLock(r24.o0.a)){"editor owner read outside native monitor"}
  return selected.get(receiver)
 }
 fun invokeOrThrow(method:Method?,receiver:Any?,vararg args:Any?):Any?=checkNotNull(method).invoke(receiver,*args)
}
''',
    "HostState.kt": '''package handofffixture
import android.content.Context
import com.tencent.wechat.aff.chatbot.b2
data class TextCall(val context:Context,val talker:String,val display:String,val scene:Int,val serverId:Long,val prompt:String)
data class ImageCall(val context:Context,val config:b2,val success:eb6.a?,val failure:eb6.a?)
object Host {
 var messageAllowed=true;var askAllowed=true;var hostAllowed=true;var imageAllowed=true
 var alive=false;var nullConfig=false;var throwText=false;var throwImage=false;var throwEligibility=false
 var service:Any?=uy.e3();var serviceRequests=0;var managerCalls=0;var askCalls=0;var imageChecks=0
 var beforeText:(()->Unit)?=null;var beforeImage:(()->Unit)?=null
 val messageTalkers=mutableListOf<String>();val serviceTypes=mutableListOf<Class<*>>()
 val aliveCalls=mutableListOf<Pair<String,String>>();val texts=mutableListOf<TextCall>();val images=mutableListOf<ImageCall>();val configs=mutableListOf<b2>()
 fun reset(){
  messageAllowed=true;askAllowed=true;hostAllowed=true;imageAllowed=true;alive=false;nullConfig=false;throwText=false;throwImage=false;throwEligibility=false
  service=uy.e3();serviceRequests=0;managerCalls=0;askCalls=0;imageChecks=0;beforeText=null;beforeImage=null
  messageTalkers.clear();serviceTypes.clear();aliveCalls.clear();texts.clear();images.clear();configs.clear()
  r24.o0.b=null;t.mma.utils.KavaReflector.lookups.clear();t.mma.utils.KavaReflector.failField=""
 }
}
''',
    "Service.kt": '''package uy
import handofffixture.Host
import handofffixture.TextCall
import handofffixture.ImageCall
import android.content.Context
interface l8
class e3:l8 {
 fun Mj():Boolean {Host.askCalls++;return Host.askAllowed}
 fun Lj(talker:String):Boolean {Host.messageTalkers+=talker;if(Host.throwEligibility)error("https://private/eligibility?token=hidden");return Host.messageAllowed}
 fun Pj(scene:String,key:String):Boolean {Host.aliveCalls+=scene to key;return Host.alive}
 fun Xj(context:Context,talker:String,display:String,scene:Int,serverId:Long,prompt:String){
  Host.beforeText?.invoke();if(Host.throwText)error("https://private/text?token=hidden")
  Host.texts+=TextCall(context,talker,display,scene,serverId,prompt)
 }
 fun bk(context:Context,config:com.tencent.wechat.aff.chatbot.b2,success:eb6.a?,failure:eb6.a?){
  Host.beforeImage?.invoke();if(Host.throwImage)error("https://private/image?token=hidden")
  Host.images+=ImageCall(context,config,success,failure)
 }
}
''',
    "Services.kt": '''package fi5
class n0 {companion object {
 @JvmStatic fun c(type:Class<*>):Any? {handofffixture.Host.serviceRequests++;handofffixture.Host.serviceTypes+=type;return handofffixture.Host.service}
}}
''',
    "Manager.kt": '''package h00
object HostManager {val instance=p()}
class p {
 class ManagerCompanion {fun a():p {handofffixture.Host.managerCalls++;return HostManager.instance}}
 fun o():Boolean=handofffixture.Host.hostAllowed
 companion object {@JvmField val D=ManagerCompanion()}
}
''',
    "Callback.kt": '''package eb6
interface a
''',
    "ImageConfig.kt": '''package com.tencent.wechat.aff.chatbot
data class b2(val path:String,val md5:String,val key:String,val question:String,val items:List<String>,val options:Map<String,String>,val reuse:Boolean)
''',
    "ImageHelpers.kt": '''package r24
import handofffixture.Host
import com.tencent.wechat.aff.chatbot.b2
class t0 {companion object {@JvmStatic fun a():Boolean {Host.imageChecks++;return Host.imageAllowed}}}
class f {companion object {
 @JvmStatic fun a(path:String,md5:String,key:String,question:String,items:List<String>,options:Map<String,String>,reuse:Boolean):b2? {
  if(Host.nullConfig)return null
  return b2(path,md5,key,question,items,options,reuse).also{Host.configs+=it}
 }
}}
class o0 {companion object {@JvmField val a=Any();@JvmField var b:Any?=null}}
''',
}


HANDOFF_TESTS = r'''
private val host get()=handofffixture.Host
private val reflection get()=t.mma.utils.KavaReflector
private const val requestId="12345678-1234-1234-1234-123456789abc"
private fun adapter(context:Context=Context(File(root,"adapter").also{it.mkdirs()}),loader:ClassLoader=QuoteAiRuntime::class.java.classLoader):QuoteAiNativeHandoff =
 checkNotNull(QuoteAiXiaoweiHandoff80.create(t.mma.hooks.core.FeatureContext(context,loader)))
private fun reason(label:String,action:()->Unit):String {
 var status="";try{action()}catch(e:QuoteAiNativeHandoff.Failure){status=e.status}
 expect(status.isNotBlank(),label);return status
}
private fun assertNoModelOrSend(){
 expect(QuoteAiSettings.modelLoads.get()==0&&QuoteAiSettings.keywordReads.get()==0,"handoff loads zero model configs or keywords")
 expect(QuoteAiClient.created.get()==0&&QuoteAiClient.calls.isEmpty()&&QuoteAiClient.failureReasons.get()==0,"handoff constructs/executes zero model clients or error helpers")
 expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"handoff emits zero chat messages or images")
}
private fun testAdapterVersion(){
 group="adapter-version";host.reset()
 val context=Context(File(root,"adapter-version").also{it.mkdirs()})
 for((name,code) in listOf("8.0.80" to 3219L,"8.0.79" to 3220L,"8.0.78" to 3180L,null to 3220L,"8.0.80 " to 3220L)){
  android.content.HostVersion.name=name;android.content.HostVersion.code=code
  expect(QuoteAiXiaoweiHandoff80.create(t.mma.hooks.core.FeatureContext(context,QuoteAiRuntime::class.java.classLoader))==null,"factory rejects non-exact host $name/$code")
 }
 expect(reflection.lookups.isEmpty()&&host.serviceRequests==0,"unsupported factory resolves no native classes or services")
 android.content.HostVersion.name="8.0.80";android.content.HostVersion.code=3220L
 val native=adapter(context);expect(reflection.lookups.isEmpty(),"exact-build creation keeps reflective ABI lazy")
 android.content.HostVersion.code=3221L
 reason("admission revalidates changed host profile"){native.checkAvailable(Activity(),quote(),false)}
 expect(host.serviceRequests==0,"changed host is rejected before resolving service")
 android.content.HostVersion.code=3220L
 for(dead in listOf(Activity().also{it.isFinishing=true},Activity().also{it.isDestroyed=true})){
  reason("ended Activity rejected"){native.checkAvailable(dead,quote(),false)}
 }
 expect(host.serviceRequests==0,"ended Activities never touch native service")
}
private fun testAdapterText(){
 group="adapter-text";host.reset();val native=adapter();val activity=Activity()
 val source=quote(title="总结",quotedSvr=77)
 native.checkAvailable(activity,source,false)
 expect(host.messageTalkers==listOf(source.talker)&&host.askCalls==0&&host.managerCalls==1,"text admission uses Lj(talker) and native host-enable gate")
 expect(host.serviceTypes.single().name=="uy.l8","service locator requests exact native service interface")
 expect(reflection.lookups.none{it.contains("r24.")},"text admission is independent of every image-scene class")
  val launch=native.prepare(QuoteAiInput("总结","quoted text"),requestId,"name:${source.talker}")
 expect(host.texts.isEmpty()&&host.configs.isEmpty(),"prepare only returns launch; it opens no native UI")
 launch.open(activity,source)
 val call=host.texts.single()
  expect(call.context===activity&&call.talker==source.talker&&call.display=="name:"+source.talker,"Xj gets exact Activity, talker and resolved chat display name")
 expect(call.scene==0&&call.serverId==source.msgSvrId,"Xj gets direct-chat scene 0 and command row server ID")
 expect(call.prompt=="小微提问：\n引用内容：\nquoted text\n\n问题：\n总结".replace("\\n","\n"),"text prompt keeps explicit question and quote")
 expect(host.images.isEmpty()&&host.aliveCalls.isEmpty(),"text launch never invokes image editor")
 host.texts.clear();val room=quote(talker="group@chatroom",quoteContent="member:\nquoted")
  native.prepare(QuoteAiInput("question:\nline","member:\nquoted"),requestId,"name:${room.talker}").open(activity,room)
 val groupCall=host.texts.single()
  expect(groupCall.scene==1&&groupCall.talker==room.talker&&groupCall.display=="name:"+room.talker,"group Xj arguments keep native scene 1 and chat display name")
  expect(groupCall.display!="group@chatroom"&&groupCall.display!="group@im.chatroom","group Xj does not fall back to raw group identifier when contacts are available")
 expect(!groupCall.prompt.contains(":\n")&&groupCall.prompt.contains(":\u200B\n"),"group ASCII colon-newline cannot be treated as sender-prefix stripping")
 expect(groupCall.prompt.replace("\u200B","")=="小微提问：\n引用内容：\nmember:\nquoted\n\n问题：\nquestion:\nline","group prompt retains all user-visible quote/question lines")
  host.texts.clear();native.prepare(QuoteAiInput("生新图 星空","",generateImage=true),requestId,"name:${source.talker}").open(activity,source)
 expect(host.texts.single().prompt=="小微提问：\n生新图 星空","source-free generation keeps only explicit request in native text UI")
 expect(reflection.lookups.none{it.contains("r24.")},"all text preparation and launch remain image-ABI independent")
}
private fun testAdapterGates(){
 group="adapter-gates";val activity=Activity();val source=quote()
 for(gate in listOf("message","host","ask","image","editor")){
  host.reset();val native=adapter();when(gate){"message"->host.messageAllowed=false;"host"->host.hostAllowed=false;"ask"->host.askAllowed=false;"image"->host.imageAllowed=false;"editor"->r24.o0.b=Any()}
  val previous=r24.o0.b
  val status=reason("native $gate eligibility fails closed"){native.checkAvailable(activity,source,gate in setOf("ask","image","editor"))}
  expect(status in setOf("当前微信小微入口尚未开放或页面正忙，请返回聊天后重试","当前微信账号的图片问小微入口尚未开放","请先退出微信原有图片编辑器，再转交小微"),"eligibility keeps fixed local native status")
  expect(host.texts.isEmpty()&&host.images.isEmpty()&&host.configs.isEmpty()&&r24.o0.b===previous,"eligibility is read-only and never mutates native editor owner")
 }
 host.reset();val native=adapter();native.checkAvailable(activity,source,true)
  expect(host.askCalls==1&&host.messageTalkers.isEmpty()&&host.imageChecks==1&&host.managerCalls==1,"image admission uses Mj, host and t0 gates instead of text gate")
 expect(r24.o0.b==null,"editor monitor check accepts null owner without writing registry")
 for(fieldName in listOf("r24.o0#a","r24.o0#b","h00.p#D")){
  reflection.failField=fieldName
  reason("field-read failure is distinct from an absent editor owner $fieldName"){native.checkAvailable(activity,source,true)}
 }
 reflection.failField="";host.service=null
 reason("null service rejected"){native.checkAvailable(activity,source,false)}
 host.service=Any();reason("wrong native service implementation rejected"){native.checkAvailable(activity,source,false)}
 host.reset();host.throwEligibility=true
 val sanitized=reason("host eligibility exception wrapped"){adapter().checkAvailable(activity,source,false)}
 expect(!sanitized.contains("https://")&&!sanitized.contains("hidden"),"host admission error exposes no host payload")
 val absentLoader=object:ClassLoader(QuoteAiRuntime::class.java.classLoader){override fun loadClass(name:String,resolve:Boolean):Class<*> {if(name=="uy.e3")throw ClassNotFoundException(name);return super.loadClass(name,resolve)}}
 reason("missing exact ABI rejected"){adapter(loader=absentLoader).checkAvailable(activity,source,false)}
 val brokenLoader=object:ClassLoader(QuoteAiRuntime::class.java.classLoader){override fun loadClass(name:String,resolve:Boolean):Class<*> {if(name=="uy.e3")throw NoClassDefFoundError(name);return super.loadClass(name,resolve)}}
 reason("linkage-failed exact ABI rejected"){adapter(loader=brokenLoader).checkAvailable(activity,source,false)}
 expect(t.mma.utils.HLog.errors.any{it.contains("version=8.0.80/3220")&&it.contains("stage=admission")},"native failures log exact version and failing stage")
}
private fun testAdapterImage(){
 group="adapter-image";host.reset();val native=adapter();val activity=Activity();val source=quote(type=3)
 native.checkAvailable(activity,source,true)
 val file=File(root,"identity.bin").also{it.writeBytes("abc".toByteArray())}
 val input=QuoteAiInput("蓝色背景","[引用图片]",file,true)
  val launch=native.prepare(input,requestId,"name:${source.talker}")
 expect(host.configs.isEmpty()&&host.images.isEmpty(),"image preparation hashes on worker without touching host UI/config helper")
 launch.open(activity,source)
 val config=host.configs.single();val call=host.images.single()
 expect(config.path==file.absolutePath&&config.md5=="900150983cd24fb0d6963f7d28e17f72","native config receives exact image path and standard non-security file identity")
 expect(config.key=="hchat_quote_$requestId"&&config.question==input.question,"module UUID scopes native editor instance and keeps question")
 expect(config.items.isEmpty()&&config.options.isEmpty()&&!config.reuse,"config helper receives empty list/map and false reuse")
 expect(call.context===activity&&call.config===config&&call.success==null&&call.failure==null,"bk gets exact config object, Activity and null native callbacks")
  expect(host.aliveCalls.single()==("image_edit" to "hchat_quote_$requestId")&&host.imageChecks==2&&host.texts.isEmpty(),"image launch rechecks image scene and probes exact key without degrading to text")
 val launches=host.images.size;val configs=host.configs.size;host.alive=true
 reason("existing same-key editor rejected"){launch.open(activity,source)}
 expect(host.configs.size==configs&&host.images.size==launches,"instance collision is rejected before constructing another native config")
 host.alive=false;host.nullConfig=true
 reason("null native config rejected"){launch.open(activity,source)}
 expect(host.images.size==launches&&host.texts.isEmpty(),"null config cannot launch or degrade to a text prompt")
 host.nullConfig=false;host.throwImage=true
 val status=reason("native image launch exception wrapped"){launch.open(activity,source)}
 expect(!status.contains("https://")&&!status.contains("hidden"),"native image dispatch errors expose fixed local status")
 host.throwImage=false;expect(file.delete(),"delete native image fixture")
 reason("launch revalidates deleted image"){launch.open(activity,source)}
 expect(host.images.size==launches,"deleted image never invokes native bk")
 for(bad in listOf(File(root,"missing-image"),File(root,"empty-image").also{it.writeBytes(byteArrayOf())},File(root,"oversized-image").also{RandomAccessFile(it,"rw").use{r->r.setLength(64L*1024*1024+1)}})){
  reason("invalid image rejected before hash ${bad.name}"){native.prepare(input.copy(imageFile=bad),requestId,"name:${source.talker}")}
 }
 reason("blank question rejected"){native.prepare(QuoteAiInput(" ","text"),requestId,"name:${source.talker}")}
 reason("non-module request key rejected"){native.prepare(QuoteAiInput("question","text"),"host-foreign-key","name:${source.talker}")}
 val interrupted=File(root,"interrupted-image").also{it.writeText("bytes")};Thread.currentThread().interrupt();var aborted=false
 try{native.prepare(input.copy(imageFile=interrupted),requestId,"name:${source.talker}")}catch(e:java.io.InterruptedIOException){aborted=true}finally{Thread.interrupted()}
 expect(aborted,"image identity read cooperates with worker interruption")
}
private class HandoffPlan(val gated:Boolean=false,val ignoreInterrupt:Boolean=false,val prepareError:Exception?=null) {
 val entered=CountDownLatch(1);val release=CountDownLatch(if(gated)1 else 0);val returned=CountDownLatch(1)
 val interruptions=java.util.concurrent.atomic.AtomicInteger();val opens=java.util.concurrent.atomic.AtomicInteger()
 @Volatile var input:QuoteAiInput?=null;@Volatile var request="";@Volatile var prepareThread="";@Volatile var openThread=""
}
private class RecordingHandoff:QuoteAiNativeHandoff {
 val plans=java.util.concurrent.CopyOnWriteArrayList<HandoffPlan>();val pending=java.util.concurrent.ConcurrentLinkedQueue<HandoffPlan>()
 val admissions=java.util.concurrent.CopyOnWriteArrayList<Triple<Activity,WeChatMessage,Boolean>>()
 var admissionError:Exception?=null;var launchError:Exception?=null
 fun plan(value:HandoffPlan=HandoffPlan()):HandoffPlan {plans+=value;pending+=value;return value}
 override fun checkAvailable(activity:Activity,source:WeChatMessage,image:Boolean){admissions+=Triple(activity,source,image);admissionError?.let{throw it}}
 override fun prepare(input:QuoteAiInput,requestId:String,chatName:String):QuoteAiNativeHandoff.Launch {
  val p=pending.poll()?:error("missing handoff plan");p.input=input;p.request=requestId;p.prepareThread=Thread.currentThread().name;p.entered.countDown()
  try{
   while(true){try{p.release.await();break}catch(e:InterruptedException){p.interruptions.incrementAndGet();if(!p.ignoreInterrupt)throw e}}
   p.prepareError?.let{throw it}
   return QuoteAiNativeHandoff.Launch { _,_->p.openThread=Thread.currentThread().name;p.opens.incrementAndGet();launchError?.let{throw it} }
  }finally{p.returned.countDown()}
 }
 fun releaseAll(){plans.forEach{it.release.countDown()}}
}
private fun withHandoff(name:String,action:(QuoteAiRuntime,Context,RecordingHandoff)->Unit){
 val handoff=RecordingHandoff()
 withRuntime("handoff-$name",takeover=true,nativeHandoff=handoff){runtime,context->
  QuoteAiTaskPanel.cancelOnClose=true;QuoteAiSettings.rejectModelLoad=true;QuoteAiSettings.rejectKeywordRead=true
  try{action(runtime,context,handoff);assertNoModelOrSend()}finally{handoff.releaseAll()}
 }
}
private fun handedOff(runtime:QuoteAiRuntime,panel:QuoteAiTaskPanel){
 until("review closes before native animation frame"){panel.closed&&android.app.Decor.pendingFrames()>0};idle(runtime)
}
private fun testRuntimeDispatch(){withHandoff("dispatch"){runtime,context,handoff->
 WeChatApis.messages.storeApi.original=original();val p=handoff.plan();val source=quote(title="直接总结")
 val ui=panel(runtime,source);handedOff(runtime,ui)
 expect(p.input==QuoteAiInput("直接总结","native original text"),"Runtime supplies exact verified original and instruction to handoff")
 expect(p.prepareThread=="Hchat-QuoteAi"&&p.opens.get()==0,"prepare runs on worker and never opens during Handler drain")
 expect(p.request==ui.latest().id&&p.request.matches(Regex("[0-9a-fA-F-]{36}")),"native request owns module review UUID")
 expect(QuoteAiTaskPanel.closeCancellations==1&&ui.closeCalls==1&&sessions(runtime).size==1,"real close-to-cancel callback leaves pending transfer alive")
 expect(ui.snapshots.none{it.phase in setOf(QuoteAiTaskPhase.READY,QuoteAiTaskPhase.SENDING,QuoteAiTaskPhase.SENT)}&&ui.latest().resultText.isBlank()&&ui.latest().resultImages.isEmpty(),"pre-launch native dispatch is no fabricated answer or sent state")
 ui.actions.cancel();ui.actions.send("forged answer",0);ui.actions.generate("forged regenerate");Handler.drain()
 expect(p.opens.get()==0&&sessions(runtime).size==1&&handoff.plans.size==1,"retired review actions cannot cancel, regenerate or send during transfer")
 expect(handoff.admissions.size==1&&handoff.admissions.single().second===source&&!handoff.admissions.single().third,"first native eligibility precedes source preparation")
 expect(android.app.Decor.drainFrame()==1,"one animation callback owns native launch");Handler.drain()
 expect(p.opens.get()==1&&p.openThread==Thread.currentThread().name,"launch occurs once on pumped UI frame")
 expect(handoff.admissions.size==2&&handoff.admissions.last().first===ui.activity,"native eligibility is rechecked on exact Activity immediately before launch")
 expect(sessions(runtime).isEmpty()&&QuoteAiFiles.cacheInfo(context).activeDirectories==0,"successful UI dispatch ends only module session and releases directory lease")
 expect(ui.snapshots.none{it.phase in setOf(QuoteAiTaskPhase.READY,QuoteAiTaskPhase.SENDING,QuoteAiTaskPhase.SENT)}&&ui.latest().resultText.isEmpty(),"native UI launch is never counted as answer READY or sent")
 expect(Toast.shown.last()=="已请求转交微信小微，请在原生界面继续","success status claims dispatch only")
 ui.actions.send("late forged answer",0);ui.actions.generate("late");ui.actions.cancel();android.app.Decor.drainFrame();Handler.drain()
 runtime.onMessage(source);idle(runtime)
 expect(p.opens.get()==1&&QuoteAiTaskPanel.shown.size==1&&handoff.plans.size==1,"late panel callbacks and duplicate source never reopen or fabricate output")
}}
private fun testRuntimeMedia(){withHandoff("media"){runtime,context,handoff->
 for(type in listOf(3,47)){
  val p=handoff.plan();val source=quote(title="解释并修改原图",type=type,quoteContent=if(type==47)"<emoji md5='${"a".repeat(32)}'/>" else "<img imgpath='selected'/>" ,cover="<img imgpath='outer-cover'/>")
  val ui=panel(runtime,source);handedOff(runtime,ui)
  expect(p.input?.imageFile?.isFile==true&&p.input?.editImage==true&&p.input?.emojiSource==(type==47),"native media uses selected original and exact emoji source flag type=$type")
  expect(p.input?.question=="解释并修改原图"&&p.input?.quotedText=="[引用图片]"&&!ui.latest().imageTask,"attached source never fabricates native response modality type=$type")
  val sourceFile=checkNotNull(p.input?.imageFile);ui.actions.generate("stale edit");android.app.Decor.drainFrame();Handler.drain()
  expect(p.opens.get()==1&&sourceFile.isFile&&QuoteAiFiles.cacheInfo(context).activeDirectories==0,"native dispatch retains readable async file without keeping active module lease type=$type")
 }
 expect(QuoteAiImageSource.prepared.size==1&&QuoteAiEmojiSource.prepared.size==1,"image and emoji each use one corresponding original resolver")
 expect(QuoteAiImageSource.quotedContents.single().contains("selected")&&!QuoteAiImageSource.quotedContents.single().contains("outer-cover"),"native source excludes unrelated appmsg cover")
 val imageReads=QuoteAiImageSource.prepared.size;val emojiReads=QuoteAiEmojiSource.prepared.size;val lookups=WeChatApis.messages.storeApi.requests.size
 for(type in listOf(1,3,47)){
  val p=handoff.plan();val ui=panel(runtime,quote(title="生新图 星空",type=type));handedOff(runtime,ui)
  expect(p.input==QuoteAiInput("生新图 星空","",generateImage=true),"fresh native generation is source-free type=$type")
  expect(!handoff.admissions.last().third,"source-free generation uses native text eligibility type=$type")
  android.app.Decor.drainFrame();Handler.drain();expect(p.opens.get()==1,"source-free native generation opens once type=$type")
 }
 expect(QuoteAiImageSource.prepared.size==imageReads&&QuoteAiEmojiSource.prepared.size==emojiReads&&WeChatApis.messages.storeApi.requests.size==lookups,"fresh native generation reads no quoted media or message row")
}}
private fun testRuntimeFrameRevocation(){
 for(kind in listOf("route","route-aba","account","observed-account-aba","disable","chat","activity","finishing","destroyed","detached","token","window","decor","lifecycle","close")){
  withHandoff("frame-$kind"){runtime,context,handoff->
   val p=handoff.plan();val ui=panel(runtime,quote(title="问题"));handedOff(runtime,ui)
   val activity=ui.activity;val oldSession=sessions(runtime).values.single();val state=field(oldSession,"state") as QuoteAiTaskState
   when(kind){
    "route"->{QuoteAiSettings.xiaowei=false;runtime.onRoutingChanged()}
    "route-aba"->{QuoteAiSettings.xiaowei=false;runtime.onRoutingChanged();QuoteAiSettings.xiaowei=true;runtime.onRoutingChanged()}
    "account"->WeChatApis.accountApi.id="account-b"
    "observed-account-aba"->{WeChatApis.accountApi.id="account-b";runtime.onMessage(quote(title="observe"));WeChatApis.accountApi.id="account-a"}
    "disable"->QuoteAiSettings.enabled=false
    "chat"->WeChatApis.chatApi.talker="other-chat"
    "activity"->WeChatApis.activityApi.value=Activity()
    "finishing"->activity.isFinishing=true
    "destroyed"->activity.isDestroyed=true
    "detached"->activity.window!!.decorView!!.isAttachedToWindow=false
    "token"->activity.window!!.decorView!!.windowToken=null
    "window"->activity.window=null
    "decor"->activity.window!!.decorView=null
    "lifecycle"->WeChatApis.lifecycleApi.event(activity)
    "close"->runtime.close()
   }
   android.app.Decor.drainFrame();Handler.drain()
   if(kind!="close")idle(runtime)
   expect(p.opens.get()==0&&sessions(runtime).isEmpty(),"$kind revokes closed-panel transfer before native UI open")
   expect(state.snapshot().phase==QuoteAiTaskPhase.CANCELLED&&QuoteAiFiles.cacheInfo(context).activeDirectories==0,"$kind revocation remains cancelled and releases module lease")
   expect(handoff.admissions.size==1&&Toast.shown.none{it.startsWith("已请求转交")},"$kind revoked launch performs no second admission or success claim")
   ui.actions.generate("late");ui.actions.cancel();ui.actions.send("late",0);android.app.Decor.drainFrame();Handler.drain()
   expect(p.opens.get()==0&&handoff.plans.size==1,"$kind retired panel cannot revive native dispatch")
  }
 }
}
private fun testRuntimeCancelPrepare(){withHandoff("prepare-cancel"){runtime,context,handoff->
 val p=handoff.plan(HandoffPlan(gated=true,ignoreInterrupt=true));val ui=panel(runtime,quote(title="准备中取消"))
 until("handoff prepare entered"){p.entered.count==0L};val pending=future(runtime,ui)
 ui.actions.cancel();Handler.drain();until("prepare worker interrupted"){p.interruptions.get()>0}
 expect(pending.isCancelled&&ui.closed&&sessions(runtime).isEmpty(),"user cancel during prepare revokes task and Future")
 p.release.countDown();idle(runtime);android.app.Decor.drainFrame();Handler.drain()
 expect(p.opens.get()==0&&android.app.Decor.pendingFrames()==0&&QuoteAiFiles.cacheInfo(context).activeDirectories==0,"late prepare return cannot enqueue/open native UI or retain lease")
}}
private fun testRuntimeFailures(){
 withHandoff("admission-denied"){runtime,context,handoff->
  handoff.admissionError=QuoteAiNativeHandoff.Failure("原生资格暂未开放")
  runtime.onMessage(quote(title="解释",type=3));idle(runtime)
  expect(QuoteAiTaskPanel.shown.isEmpty()&&handoff.plans.isEmpty()&&context.cacheDir.listFiles().orEmpty().isEmpty(),"native admission failure precedes review, prepare and directory")
  expect(Toast.shown.single()=="原生资格暂未开放"&&WeChatApis.messages.storeApi.requests.isEmpty()&&QuoteAiImageSource.prepared.isEmpty(),"admission failure remains local and reads no original media")
 }
 withHandoff("prepare-failure"){runtime,_,handoff->
  val p=handoff.plan(HandoffPlan(prepareError=QuoteAiNativeHandoff.Failure("原生转交准备失败")));val ui=panel(runtime,quote(title="解释"))
  until("prepare failure rendered"){ui.latest().phase==QuoteAiTaskPhase.FAILED};idle(runtime)
  expect(!ui.closed&&ui.latest().error=="原生转交准备失败"&&p.opens.get()==0&&android.app.Decor.pendingFrames()==0,"prepare failure stays in local failed review without native launch")
  ui.actions.send("forged",0);ui.actions.cancel();Handler.drain()
 }
 for(kind in listOf("readmission","open"))withHandoff("launch-failure-$kind"){runtime,context,handoff->
  val p=handoff.plan();val ui=panel(runtime,quote(title="解释"));handedOff(runtime,ui)
  if(kind=="readmission")handoff.admissionError=QuoteAiNativeHandoff.Failure("当前页面正忙") else handoff.launchError=IllegalStateException("https://private/native?token=hidden")
  android.app.Decor.drainFrame();Handler.drain();idle(runtime)
  expect(handoff.admissions.size==2&&p.opens.get()==if(kind=="open")1 else 0,"$kind failure occurs after exact next-frame admission")
  expect(sessions(runtime).isEmpty()&&QuoteAiFiles.cacheInfo(context).activeDirectories==0&&Toast.shown.none{it.startsWith("已请求转交")},"$kind failure cancels owner and makes no dispatch success claim")
  expect(Toast.shown.last()==if(kind=="readmission")"当前页面正忙" else "小微任务失败，请检查原生回答通道","$kind error keeps bounded local status")
 }
}
private fun testRealAdapterRuntime(){
 for(type in listOf(1,3,47)){
  host.reset();val native=adapter()
  withRuntime("handoff-real-$type",takeover=true,nativeHandoff=native){runtime,context->
   QuoteAiSettings.rejectModelLoad=true;QuoteAiSettings.rejectKeywordRead=true;QuoteAiTaskPanel.cancelOnClose=true
   val source=quote(title="真实adapter转交",type=type,quoteContent=if(type==47)"<emoji md5='${"b".repeat(32)}'/>" else "原引用")
   val ui=panel(runtime,source);handedOff(runtime,ui)
   expect(host.texts.isEmpty()&&host.images.isEmpty(),"real adapter does not invoke host inside review-close Handler type=$type")
   host.beforeText={expect(ui.closed&&QuoteAiTaskPanel.closeCancellations==1,"real Xj runs after real-style close callback")}
   host.beforeImage={expect(ui.closed&&QuoteAiTaskPanel.closeCancellations==1,"real bk runs after real-style close callback")}
   android.app.Decor.drainFrame();Handler.drain();idle(runtime)
   expect((if(type==1)host.texts.size else host.images.size)==1&&sessions(runtime).isEmpty(),"Runtime launches real reflection adapter once type=$type")
   expect(ui.snapshots.none{it.phase in setOf(QuoteAiTaskPhase.READY,QuoteAiTaskPhase.SENT)}&&QuoteAiFiles.cacheInfo(context).activeDirectories==0,"real adapter launch never creates READY answer or leaked module lease type=$type")
   if(type!=1){val config=host.configs.single();expect(File(config.path).isFile&&config.md5.matches(Regex("[0-9a-f]{32}"))&&config.key=="hchat_quote_${ui.latest().id}","real media config preserves async source and UUID file identity type=$type")}
   assertNoModelOrSend()
  }
 }
}
private fun testExternalAndManualIsolation(){
 for((name,code) in listOf("8.0.80" to 3219L,"8.0.79" to 3220L,null to 3220L)){
  val handoff=RecordingHandoff()
  withRuntime("handoff-other-host-${name?:"null"}-$code",takeover=true,nativeHandoff=handoff,hostName=name,hostCode=code){runtime,_->
   val p=plan();val ui=panel(runtime);ready(runtime,ui)
   expect(p.input?.question=="问题"&&handoff.admissions.isEmpty()&&handoff.plans.isEmpty(),"non-exact host retains existing keyword-model path")
   ui.actions.cancel();Handler.drain()
  }
 }
 val handoff=RecordingHandoff()
 withRuntime("handoff-manual-isolation",takeover=true,nativeHandoff=handoff){runtime,_->
  QuoteAiSettings.longPress=true;QuoteAiSettings.rejectKeywordRead=true
  val p=plan();draft(runtime,original()).submit("手动问题",Mode.CHAT);val ui=QuoteAiTaskPanel.shown.single();ready(runtime,ui)
  expect(p.input==QuoteAiInput("手动问题","native original text")&&handoff.admissions.isEmpty(),"opt-in long-press stays on saved model despite native adapter")
  expect(QuoteAiClient.created.get()==1&&QuoteAiSettings.modelLoads.get()==1&&android.app.Decor.pendingFrames()==0,"manual model review remains independent of native animation transfer")
  ui.actions.cancel();Handler.drain()
 }
}
fun main(args:Array<String>){
 root=File(args[0]).also{it.mkdirs()}
 testAdapterVersion();testAdapterText();testAdapterGates();testAdapterImage()
 testRuntimeDispatch();testRuntimeMedia();testRuntimeFrameRevocation();testRuntimeCancelPrepare();testRuntimeFailures()
 testRealAdapterRuntime();testExternalAndManualIsolation()
 println("PASS quote AI Xiaowei native UI handoff: $assertions assertions")
 counts.forEach{(name,count)->println("  $name: $count")}
 println("Boundary: real production XiaoweiHandoff80/Runtime/NativeHandoff/TaskState/Trigger/WeChatMessage; exact-package host ABI fixtures and real Java reflection via narrow wrapper; independently pumped Handler/decor frames; no live eligibility/native answer/Android/device/network/Gradle")
}
'''


def main() -> None:
    stubs = STUBS | FIXTURES
    shared = stubs["Main.kt"].split("fun main(args:Array<String>){", 1)[0]
    stubs["Main.kt"] = shared + HANDOFF_TESTS
    run_runtime(stubs, extra_sources=[BASE / "QuoteAiXiaoweiHandoff80.kt"])


if __name__ == "__main__":
    main()
