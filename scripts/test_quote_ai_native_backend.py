"""Execute the production native contract and Runtime, using request-scoped test adapters.

Reuses the deterministic JVM host/Panel/media fixtures from the Runtime suite.
The production default remains Unavailable: none of these adapters is installed
in Feature, and this suite makes no claim about a real WeChat native interface.
No Gradle, network, Android/device execution, JNI or model-client wrapping.
"""
from __future__ import annotations

from test_quote_ai_runtime import STUBS, main as run_runtime


NATIVE_TESTS = r'''
private class NativePlan(
 val gated:Boolean=false,val ignoreInterrupt:Boolean=false,val gateCreate:Boolean=false,
 val createError:Exception?=null,val error:Exception?=null,
 val result:(File)->QuoteAiResult={QuoteAiResult("native answer")}
) {
 val created=CountDownLatch(1);val createRelease=CountDownLatch(if(gateCreate)1 else 0)
 val entered=CountDownLatch(1);val release=CountDownLatch(if(gated)1 else 0);val returned=CountDownLatch(1)
 val cancellations=java.util.concurrent.atomic.AtomicInteger();val closes=java.util.concurrent.atomic.AtomicInteger()
 val interruptions=java.util.concurrent.atomic.AtomicInteger()
 @Volatile var progress:((String)->Unit)?=null
 @Volatile var input:QuoteAiInput?=null;@Volatile var directory:File?=null
 @Volatile var createThread="";@Volatile var executeThread=""
 fun emit(text:String){progress?.invoke(text)}
 fun await(latch:CountDownLatch){while(true){try{latch.await();return}catch(e:InterruptedException){interruptions.incrementAndGet();if(!ignoreInterrupt)throw e}}}
}
private class NativeBackend : QuoteAiNativeBackend {
 @Volatile var enabled=true
 val probes=java.util.concurrent.atomic.AtomicInteger()
 val pending=java.util.concurrent.ConcurrentLinkedQueue<NativePlan>()
 val plans=java.util.concurrent.CopyOnWriteArrayList<NativePlan>()
 val requests=java.util.concurrent.CopyOnWriteArrayList<NativePlan>()
 override val available:Boolean get(){probes.incrementAndGet();return enabled}
 fun plan(value:NativePlan=NativePlan()):NativePlan {pending+=value;plans+=value;return value}
 override fun createRequest():QuoteAiNativeBackend.Request {
  val p=pending.poll()?:error("No configured native plan")
  p.createThread=Thread.currentThread().name;p.created.countDown()
  p.createError?.let{throw it}
  val request=object:QuoteAiNativeBackend.Request {
   override fun execute(input:QuoteAiInput,directory:File,onProgress:(String)->Unit):QuoteAiResult {
    p.input=input;p.directory=directory;p.progress=onProgress;p.executeThread=Thread.currentThread().name;p.entered.countDown()
    try{p.await(p.release);p.error?.let{throw it};return p.result(directory)}finally{p.returned.countDown()}
   }
   override fun cancel(){p.cancellations.incrementAndGet()}
   override fun close(){p.closes.incrementAndGet()}
  }
  requests+=p;p.await(p.createRelease);return request
 }
 fun releaseAll(){plans.forEach{it.createRelease.countDown();it.release.countDown()}}
}
private fun nativeEntered(p:NativePlan){until("native worker entered"){p.entered.count==0L}}
private fun noExternal(){
 expect(QuoteAiSettings.modelLoads.get()==0,"native owner never loads model configuration")
 expect(QuoteAiClient.created.get()==0&&QuoteAiClient.calls.isEmpty(),"native owner constructs and executes zero model clients")
 expect(QuoteAiClient.failureReasons.get()==0,"native failures never call model-client helpers")
}
private fun withNative(name:String,action:(QuoteAiRuntime,Context,NativeBackend)->Unit){
 val backend=NativeBackend()
 withRuntime("native-$name",takeover=true,nativeBackend=backend){runtime,context->
  QuoteAiSettings.rejectModelLoad=true
  try{action(runtime,context,backend);noExternal()}finally{backend.releaseAll()}
 }
 expect(backend.requests.all{it.closes.get()==1},"every created native request released exactly once")
}
private fun nativeImage(name:String="native.png"):(File)->QuoteAiResult = {dir->QuoteAiResult(images=listOf(output(dir,name)))}
fun testNativeText(){withNative("text"){runtime,_,backend->
 WeChatApis.messages.storeApi.original=original()
 val p=backend.plan(NativePlan(gated=true));val ui=panel(runtime,quote(title="#豆包 总结原文"));nativeEntered(p)
 expect(p.input==QuoteAiInput("总结原文","native original text"),"instruction and identity-verified quoted text reach native request")
 expect(p.createThread=="Hchat-QuoteAi"&&p.executeThread=="Hchat-QuoteAi","native factory and blocking execution both use worker")
 expect(ui.latest().phase==QuoteAiTaskPhase.CONNECTING,"native admission reaches existing HC connection state")
 expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"native in-flight task has no sends")
 p.emit("下载小微结果");Handler.drain();expect(ui.latest().phase==QuoteAiTaskPhase.DOWNLOADING,"native progress reaches HC review")
 p.release.countDown();ready(runtime,ui)
 expect(ui.latest().resultText=="native answer"&&p.closes.get()==1&&p.cancellations.get()==0,"native answer completes review and closes successful request")
 expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"native READY remains manual")
 val rendered=ui.snapshots.size;p.emit("late READY progress");Handler.drain()
 expect(ui.snapshots.size==rendered,"late native progress cannot rewrite READY")
 WeChatApis.chatApi.talker="other-chat";ui.actions.send("  人工改写 😀  ",0);ui.actions.send("duplicate",0);idle(runtime)
 expect(sender.sent.toList()==listOf("source-chat" to "  人工改写 😀  "),"manual text only once to captured original talker")
 expect(ui.closed&&sessions(runtime).isEmpty()&&images.sent.isEmpty(),"manual send finishes native review without image side effects")
}}
fun testNativeImage(){withNative("image"){runtime,_,backend->
 val vision=backend.plan();val text=panel(runtime,quote(title="#豆包 解释原图",type=3));ready(runtime,text)
 expect(vision.input?.imageFile?.readText()=="original image"&&vision.input?.quotedText=="[引用图片]","native vision gets prepared original image and context")
 expect(vision.input?.editImage==false&&vision.input?.generateImage==false&&vision.input?.emojiSource==false,"native vision preserves image flags")
 expect(!text.latest().imageTask&&text.latest().originalImage==vision.input?.imageFile,"native vision uses text review with original preview")
 text.actions.cancel();Handler.drain()
 val p=backend.plan(NativePlan(result={dir->QuoteAiResult("caption",listOf(output(dir,"a.png"),output(dir,"b.png")))}))
 val ui=panel(runtime,quote(title="#豆饱 红鼻子",type=3,quoteContent="<img imgpath=\"selected-original\"/>",cover="<img imgpath=\"outer-cover\"/>"));ready(runtime,ui)
 val input=checkNotNull(p.input)
 expect(input.question=="红鼻子"&&input.editImage&&!input.generateImage&&!input.emojiSource,"native image edit receives exact instruction and flags")
 expect(input.imageFile==ui.latest().originalImage&&input.imageFile?.isFile==true,"native result review retains selected source")
 expect(QuoteAiImageSource.quotedContents.last().contains("selected-original")&&!QuoteAiImageSource.quotedContents.last().contains("outer-cover"),"native source uses selected metadata, excluding command cover")
 expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"native images stay in review")
 ui.actions.send("",-1);ui.actions.send("",2);expect(images.sent.isEmpty(),"invalid native result selection does not send")
 val chosen=ui.latest().resultImages[1];ui.actions.send("ignored caption",1);ui.actions.send("",1);idle(runtime)
 expect(images.sent.toList()==listOf("source-chat" to chosen.absolutePath)&&sender.sent.isEmpty(),"only selected native image sent once by manual action")
 expect(chosen.isFile&&input.imageFile!!.isFile&&p.directory!!.isDirectory,"manual image paths retained for asynchronous host sending")
}}
fun testNativeEmojiRetry(){withNative("emoji-retry"){runtime,_,backend->
 val md5="a".repeat(32);val content="<msg><emoji md5=\"$md5\" /></msg>"
 val stored=WeChatMessage(904,88,47,1,0,System.currentTimeMillis(),"source-chat",content,md5,"","",0,"","account-a")
 WeChatApis.messages.storeApi.original=stored
 val first=backend.plan(NativePlan(result=nativeImage("emoji-first.png")))
 val ui=panel(runtime,quote(title="#豆饱 戴上红鼻子",type=47,cover="<img imgpath=\"outer-cover\"/>"));ready(runtime,ui)
 val original=checkNotNull(first.input?.imageFile);val bytes=original.readBytes()
 expect(first.input?.editImage==true&&first.input?.emojiSource==true&&first.input?.generateImage==false,"native emoji uses scoped edit and emoji flags")
 expect(QuoteAiEmojiSource.prepared.single()===stored&&QuoteAiImageSource.prepared.isEmpty(),"native emoji resolves only original emoji, never image cover")
 expect(ui.latest().sourceInfo.contains("原表情")&&ui.latest().originalImage==original,"native emoji source diagnostics reach review")
 val failure=backend.plan(NativePlan(error=QuoteAiException("小微任务繁忙")))
 ui.actions.generate("换成蓝帽子");until("native retry fails"){ui.latest().phase==QuoteAiTaskPhase.FAILED};idle(runtime)
 expect(failure.input?.question=="换成蓝帽子"&&failure.input?.imageFile==original&&failure.input?.emojiSource==true,"native replacement prompt reuses original emoji")
 expect(ui.latest().revision==1L&&ui.latest().error=="小微任务繁忙"&&failure.closes.get()==1,"native exception enters failed review and releases request")
 expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"native busy failure sends no notification")
 val retry=backend.plan(NativePlan(result=nativeImage("emoji-retry.png")));ui.actions.generate("重试红帽子");ready(runtime,ui)
 expect(ui.latest().revision==2L&&retry.input?.editImage==true&&retry.input?.imageFile==original&&retry.input?.emojiSource==true,"native retry preserves revision and original edit semantics")
 expect(QuoteAiEmojiSource.prepared.size==1&&original.readBytes().contentEquals(bytes),"native retries never redownload or alter original bytes")
 val chosen=ui.latest().resultImages.single();ui.actions.send("",0);idle(runtime)
 expect(images.sent.toList()==listOf("source-chat" to chosen.absolutePath)&&sender.sent.isEmpty(),"native emoji only sends chosen reviewed image")
}}
fun testNativeGeneration(){withNative("generation"){runtime,context,backend->
 for((title,type) in listOf("#豆饱 生新图 星空" to 3,"#豆饱 蓝色城市" to 1,"#豆饱 /generate cat" to 47)){
  val p=backend.plan(NativePlan(result=nativeImage()));val ui=panel(runtime,quote(title=title,type=type));ready(runtime,ui)
  val input=checkNotNull(p.input)
   expect(input.generateImage&&!input.editImage&&!input.emojiSource&&input.imageFile==null&&input.quotedText.isEmpty(),"native new-image input bypasses quoted media: $title")
   expect(QuoteAiImageSource.prepared.isEmpty()&&QuoteAiEmojiSource.prepared.isEmpty()&&WeChatApis.messages.storeApi.requests.isEmpty(),"native generation bypasses all reference resolution")
   expect(ui.latest().generationMode&&ui.latest().imageTask&&ui.latest().originalImage==null,"native generation retains source-free HC review")
   expect(QuoteAiFiles.cacheInfo(context).activeDirectories==1,"current source-free result owns one active directory")
   val retry=backend.plan(NativePlan(result=nativeImage("fresh.png")));ui.actions.generate("更新天空");ready(runtime,ui)
   expect(retry.input?.generateImage==true&&retry.input?.imageFile==null&&retry.input?.question=="更新天空","native generate-again remains source-free with replacement instruction")
   expect(QuoteAiFiles.cacheInfo(context).activeDirectories==1,"regenerate releases obsolete result directory after worker exit")
   ui.actions.cancel();Handler.drain();expect(QuoteAiFiles.cacheInfo(context).activeDirectories==0,"cancel releases the current result directory")
 }
 expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"native generation and regeneration never auto send")
}}
fun testNativeRegenerate(){withNative("regenerate"){runtime,context,backend->
 val old=backend.plan(NativePlan(gated=true,ignoreInterrupt=true,result=nativeImage("obsolete.png")))
 val ui=panel(runtime,quote(title="#豆饱 改图",type=3));nativeEntered(old);val previous=future(runtime,ui)
 val source=checkNotNull(ui.latest().originalImage)
 val fresh=backend.plan(NativePlan(gated=true,result=nativeImage("fresh.png")));ui.actions.generate("新的背景");nativeEntered(fresh)
  expect(previous.isCancelled&&old.cancellations.get()==1&&old.closes.get()==1,"regenerate independently cancels and closes old native request")
  expect(fresh!==old&&fresh.input?.question=="新的背景"&&fresh.input?.imageFile==source&&fresh.input?.editImage==true,"new revision gets independent request using original source")
  expect(ui.latest().revision==1L&&ui.latest().resultImages.isEmpty()&&QuoteAiImageSource.prepared.size==1,"regenerate revokes old answer without preparing original again")
  expect(QuoteAiFiles.cacheInfo(context).activeDirectories==2&&source.isFile,"regenerate retains the original source directory and current output directory")
 val rendered=ui.snapshots.size;old.emit("下载旧结果");Handler.drain();expect(ui.snapshots.size==rendered,"old native progress isolated by revision")
  old.release.countDown();until("old native execute returned"){old.returned.count==0L};until("only replacement worker active"){executor(runtime).activeCount==1};Handler.drain()
  expect(ui.latest().resultImages.isEmpty()&&ui.latest().revision==1L&&old.closes.get()==1&&source.isFile,"old finally/result cannot overwrite or reclose new request; source survives")
 fresh.emit("下载当前结果");Handler.drain();expect(ui.latest().phase==QuoteAiTaskPhase.DOWNLOADING,"replacement request owns progress")
 fresh.release.countDown();ready(runtime,ui)
 expect(ui.latest().resultImages.single().name=="fresh.png"&&sender.sent.isEmpty()&&images.sent.isEmpty(),"only current native result reaches manual review")
  ui.actions.send("",0);idle(runtime);expect(images.sent.single().second.endsWith("fresh.png"),"manual send uses current native revision")
  expect(QuoteAiFiles.cacheInfo(context).activeDirectories==0,"manual send completion releases source and output directory leases")
 }}
fun testNativeCancel(){withNative("cancel"){runtime,context,backend->
 val p=backend.plan(NativePlan(gated=true,ignoreInterrupt=true));val ui=panel(runtime);nativeEntered(p);val pending=future(runtime,ui)
  ui.actions.cancel();Handler.drain();val rendered=ui.snapshots.size
  until("native cancel interrupts worker"){p.interruptions.get()>0}
  expect(pending.isCancelled&&p.cancellations.get()==1&&p.closes.get()==1,"cancel aborts request, closes resources and cancels future independently")
  expect(QuoteAiFiles.cacheInfo(context).activeDirectories==1,"cancel retains directory while native execute ignores interruption")
  expect(ui.closed&&sessions(runtime).isEmpty(),"native cancel removes review and session")
  p.emit("迟到进度");p.release.countDown();until("cancelled native execute returns"){p.returned.count==0L};idle(runtime)
  expect(QuoteAiFiles.cacheInfo(context).activeDirectories==0,"worker exit releases the cancelled directory lease")
  ui.actions.send("late",0);ui.actions.generate("late");idle(runtime)
 expect(ui.snapshots.size==rendered&&sender.sent.isEmpty()&&images.sent.isEmpty(),"native late progress/result/actions cannot revive cancelled session")
 expect(p.closes.get()==1&&p.cancellations.get()==1&&backend.requests.size==1,"native finally and repeated actions preserve once-only lifecycle")
}}
fun testNativeClose(){withNative("close"){runtime,context,backend->
 val p=backend.plan(NativePlan(gated=true,ignoreInterrupt=true));val ui=panel(runtime);nativeEntered(p);val pending=future(runtime,ui)
  runtime.close();runtime.close();Handler.drain();val rendered=ui.snapshots.size
  expect(pending.isCancelled&&p.cancellations.get()==1&&p.closes.get()==1,"runtime close aborts and releases native request once")
  expect(QuoteAiFiles.cacheInfo(context).activeDirectories==1,"owner close retains a directory used by a still-running worker")
  expect(ui.closed&&sessions(runtime).isEmpty()&&WeChatApis.lifecycleApi.listeners.isEmpty(),"native close releases sessions and lifecycle")
  p.emit("late close");p.release.countDown();until("closed native worker exits"){executor(runtime).isTerminated};Handler.drain()
  expect(QuoteAiFiles.cacheInfo(context).activeDirectories==0,"owner worker exit releases its deferred directory lease")
 expect(ui.snapshots.size==rendered&&sender.sent.isEmpty()&&images.sent.isEmpty(),"closed native owner isolates late work")
}}
fun testNativeCreateRace(){withNative("create-race"){runtime,_,backend->
 val p=backend.plan(NativePlan(ignoreInterrupt=true,gateCreate=true));val ui=panel(runtime)
 until("native request factory blocked"){p.created.count==0L};val pending=future(runtime,ui)
 ui.actions.cancel();Handler.drain();expect(pending.isCancelled&&ui.closed,"cancel can revoke task during factory execution")
 p.createRelease.countDown();idle(runtime)
 expect(p.entered.count==1L&&p.cancellations.get()==1&&p.closes.get()==1,"request created after revocation is aborted/released without execute")
 expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"native factory race has no chat side effects")
}}
fun testNativeCreateAccount(){withNative("create-account"){runtime,_,backend->
 val p=backend.plan(NativePlan(ignoreInterrupt=true,gateCreate=true));val ui=panel(runtime)
 until("native factory entered before account switch"){p.created.count==0L};Handler.drain()
 WeChatApis.accountApi.id="account-b";p.createRelease.countDown();idle(runtime)
 expect(ui.closed&&sessions(runtime).isEmpty(),"account change during factory closes current review without another callback")
 expect(p.entered.count==1L&&p.cancellations.get()==1&&p.closes.get()==1,"account-invalid newly created request is aborted and released before execute")
 expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"account-invalid factory has no chat notification")
}}
fun testNativeQueuedCancel(){withNative("queued-cancel"){runtime,_,backend->
 val one=backend.plan(NativePlan(gated=true,ignoreInterrupt=true));val first=panel(runtime);nativeEntered(one)
 val two=backend.plan(NativePlan(gated=true,ignoreInterrupt=true));val second=panel(runtime);nativeEntered(two)
 backend.plan();val queued=panel(runtime);expect(executor(runtime).queue.size==1,"native source work queues behind occupied workers")
 val pending=future(runtime,queued);queued.actions.cancel();first.actions.cancel();second.actions.cancel();Handler.drain()
 one.release.countDown();two.release.countDown();idle(runtime)
 expect(pending.isCancelled&&backend.requests.size==2,"queued cancel never creates a native request")
 expect(one.cancellations.get()==1&&two.cancellations.get()==1&&one.closes.get()==1&&two.closes.get()==1,"running native requests are independently cancelled and closed")
 expect(sessions(runtime).isEmpty()&&sender.sent.isEmpty()&&images.sent.isEmpty(),"queued and running cancellation isolates all results")
}}
fun testNativeModeAndAba(){withNative("mode-aba"){runtime,_,backend->
 val p=backend.plan(NativePlan(gated=true,ignoreInterrupt=true));val ui=panel(runtime);nativeEntered(p)
 QuoteAiSettings.xiaowei=false;p.emit("switched progress");QuoteAiSettings.xiaowei=true;Handler.drain()
 expect(ui.closed&&ui.latest().phase==QuoteAiTaskPhase.CANCELLED&&p.cancellations.get()==1&&p.closes.get()==1,"observed mode change revokes synchronously before flag ABA/main dispatch")
 val before=QuoteAiTaskPanel.shown.size;runtime.onMessage(quote());Handler.drain()
 expect(QuoteAiTaskPanel.shown.size==before&&backend.requests.size==1,"revoked native owner cannot admit tasks after ABA")
 val count=ui.snapshots.size;p.emit("late ABA progress");p.release.countDown();idle(runtime)
 expect(ui.snapshots.size==count&&sender.sent.isEmpty()&&images.sent.isEmpty(),"ABA never revives old native result/progress")
}}
fun testNativeOwnerReplacement(){withNative("owner-replacement"){runtime,context,backend->
 val old=backend.plan(NativePlan(gated=true,ignoreInterrupt=true));val oldUi=panel(runtime);nativeEntered(old)
 // Production Feature closes/replaces its owner for each preference transition.
 QuoteAiSettings.xiaowei=false;runtime.close();QuoteAiSettings.xiaowei=true
 val replacementBackend=NativeBackend();val replacement=QuoteAiRuntime(context,replacementBackend)
 try{
  val current=replacementBackend.plan(NativePlan(result={QuoteAiResult("replacement answer")}));val ui=panel(replacement);ready(replacement,ui)
  expect(oldUi.closed&&old.closes.get()==1&&old.cancellations.get()==1,"owner replacement closes native resources through rapid ABA")
  val rendered=ui.snapshots.size;old.emit("obsolete owner progress");old.release.countDown();until("old owner worker stops"){executor(runtime).isTerminated};Handler.drain()
  expect(ui.snapshots.size==rendered&&ui.latest().resultText=="replacement answer"&&current.closes.get()==1,"old native callbacks/results cannot touch replacement owner")
  expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"owner replacement never auto sends")
  ui.actions.send("reviewed replacement",0);idle(replacement)
  expect(sender.sent.toList()==listOf("source-chat" to "reviewed replacement"),"only replacement owner manual send can publish")
 }finally{replacementBackend.releaseAll();replacement.close();until("replacement exits"){executor(replacement).isTerminated&&executor(replacement,"failures").isTerminated};Handler.drain()}
}}
fun testNativeAccount(){withNative("account"){runtime,_,backend->
  runtime.onMessage(quote());WeChatApis.accountApi.id="account-b";Handler.drain()
  expect(QuoteAiTaskPanel.shown.isEmpty()&&backend.requests.isEmpty(),"account switch before UI admission creates no native request")
  WeChatApis.accountApi.id="account-a";val p=backend.plan(NativePlan(gated=true,ignoreInterrupt=true));val ui=panel(runtime);nativeEntered(p)
  val panelsBefore=QuoteAiTaskPanel.shown.size
  WeChatApis.accountApi.id="account-b";runtime.onMessage(quote());WeChatApis.accountApi.id="account-a"
  p.release.countDown();until("native request returns after observed account ABA"){p.returned.count==0L};Handler.drain()
  expect(ui.closed&&p.cancellations.get()==1&&p.closes.get()==1&&QuoteAiTaskPanel.shown.size==panelsBefore,
   "observed B-to-A account generation revokes the old task even without progress during the switch")
  idle(runtime);expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"account-switched native result is discarded")
 val readyPlan=backend.plan();val readyUi=panel(runtime);ready(runtime,readyUi);WeChatApis.accountApi.id="account-b"
 readyUi.actions.send("wrong account",0);idle(runtime)
 expect(readyUi.closed&&sender.sent.isEmpty()&&readyPlan.closes.get()==1,"manual native send rechecks live account even after READY")
}}
fun testNativeFailure(){withNative("failure"){runtime,_,backend->
 data class Failure(val error:Exception?=null,val createError:Exception?=null,val result:QuoteAiResult=QuoteAiResult("answer"),val expected:String)
 val cases=listOf(
  Failure(error=QuoteAiException("小微任务繁忙"),expected="小微任务繁忙"),
  Failure(error=java.io.IOException("native https://private/path"),expected="接口请求失败"),
  Failure(error=java.io.InterruptedIOException("interrupted"),expected="请求超时或已中断"),
  Failure(createError=IllegalStateException("native adapter rejected"),expected="native adapter rejected"),
  Failure(result=QuoteAiResult(),expected="模型没有返回结果")
 )
 for(case in cases){
  val p=backend.plan(NativePlan(error=case.error,createError=case.createError,result={case.result}));val ui=panel(runtime)
  until("native error rendered"){ui.latest().phase==QuoteAiTaskPhase.FAILED};idle(runtime)
  expect(ui.latest().error.contains(case.expected),"native failure enters review: ${case.expected}")
  expect(p.closes.get()==if(case.createError==null)1 else 0,"native failure releases any returned request")
  ui.actions.send("fake answer",0);expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"native failure never sends answer or status notice")
  ui.actions.cancel();Handler.drain()
 }
 val before=backend.requests.size;QuoteAiEmojiSource.failure=java.io.IOException("原表情暂不可读")
 val missing=panel(runtime,quote(title="#豆饱 修改表情",type=47));until("native source error rendered"){missing.latest().phase==QuoteAiTaskPhase.FAILED};idle(runtime)
 expect(backend.requests.size==before&&missing.latest().error.contains("原表情"),"media failure occurs before native request, without text-to-image fallback")
 missing.actions.cancel();Handler.drain();QuoteAiEmojiSource.failure=null
 val empty=panel(runtime,quote(title="#豆包"));until("native empty prompt rendered"){empty.latest().phase==QuoteAiTaskPhase.FAILED};idle(runtime)
 expect(backend.requests.size==before&&empty.latest().error.contains("填写问题"),"empty native instruction fails before native factory")
 empty.actions.cancel();Handler.drain()
 val image=backend.plan(NativePlan(result=nativeImage()));val ui=panel(runtime,quote(title="#豆饱 蓝色",type=3));ready(runtime,ui)
 checkNotNull(image.input?.imageFile).delete();val requests=backend.requests.size;ui.actions.generate("红色")
 until("native missing original error"){ui.latest().phase==QuoteAiTaskPhase.FAILED};idle(runtime)
 expect(backend.requests.size==requests&&ui.latest().error.contains("引用原图已失效"),"native retry never replaces missing original with source-free generation")
 expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"all native failures remain review-only")
 ui.actions.cancel();Handler.drain()
}}
fun testNativeAdmissionAndBusy(){withNative("admission-busy"){runtime,_,backend->
 WeChatApis.activityApi.value=null;runtime.onMessage(quote());idle(runtime)
 expect(QuoteAiTaskPanel.shown.isEmpty()&&backend.requests.isEmpty()&&sender.sent.isEmpty(),"native missing Activity has no chat notice")
 WeChatApis.activityApi.value=Activity();WeChatApis.chatApi.talker="other-chat";runtime.onMessage(quote());idle(runtime)
 expect(QuoteAiTaskPanel.shown.isEmpty()&&sender.sent.isEmpty(),"native chat mismatch has no chat notice")
 WeChatApis.chatApi.talker="source-chat";QuoteAiTaskPanel.reject=true;runtime.onMessage(quote());idle(runtime)
 expect(sessions(runtime).isEmpty()&&sender.sent.isEmpty()&&backend.requests.isEmpty(),"native rejected panel cleans up silently")
 QuoteAiTaskPanel.reject=false
 val panels=mutableListOf<QuoteAiTaskPanel>();repeat(4){backend.plan();val ui=panel(runtime);ready(runtime,ui);panels+=ui}
 runtime.onMessage(quote());idle(runtime)
 expect(QuoteAiTaskPanel.shown.size==4&&sessions(runtime).size==4&&sender.sent.isEmpty(),"native panel capacity rejection has no notification")
 panels.forEach{it.actions.cancel()};Handler.drain();executor(runtime).shutdown()
 val rejected=panel(runtime);until("native worker rejection rendered"){rejected.latest().phase==QuoteAiTaskPhase.FAILED};idle(runtime)
 expect(rejected.latest().error.contains("任务繁忙")&&future(runtime,rejected).isCancelled,"native busy executor cancels future and renders failure")
 expect(sender.sent.isEmpty()&&images.sent.isEmpty()&&backend.requests.size==4,"native rejected work has zero requests, model fallback or notifications")
 rejected.actions.cancel();Handler.drain()
}}
fun testNativeSendFailure(){withNative("send-failure"){runtime,_,backend->
 backend.plan();val text=panel(runtime);ready(runtime,text);sender.accepted=false
 text.actions.send("人工发送内容",0);idle(runtime)
 expect(text.latest().phase==QuoteAiTaskPhase.FAILED&&text.latest().error.contains("文字结果发送失败"),"native manual text send rejection remains visible in review")
 expect(sender.sent.toList()==listOf("source-chat" to "人工发送内容"),"native text rejection adds no automatic failure notification")
 text.actions.cancel();Handler.drain();sender.sent.clear();sender.accepted=true
 backend.plan(NativePlan(result=nativeImage()));val image=panel(runtime,quote(title="#豆饱 蓝色",type=3));ready(runtime,image);images.accepted=false
 image.actions.send("",0);idle(runtime)
 expect(image.latest().phase==QuoteAiTaskPhase.FAILED&&image.latest().error.contains("图片发送失败"),"native manual image send rejection remains visible in review")
 expect(images.sent.size==1&&sender.sent.isEmpty(),"native image rejection has no automatic text notification or resend")
 image.actions.cancel();Handler.drain()
}}
fun testExternalDoesNotUseNative(){
 val backend=NativeBackend()
 withRuntime("external-native-isolation",nativeBackend=backend){runtime,_->
  val model=plan();val ui=panel(runtime);ready(runtime,ui)
  expect(model.input?.question=="问题"&&QuoteAiSettings.modelLoads.get()==1&&QuoteAiClient.created.get()==1,"external mode retains exact original client path")
  expect(backend.probes.get()==0&&backend.requests.isEmpty(),"external mode never probes or creates injected native backend")
  ui.actions.cancel();Handler.drain()
 }
}
fun main(args:Array<String>){
 root=File(args[0]).also{it.mkdirs()}
 testNativeSuspension();testNativeText();testNativeImage();testNativeEmojiRetry();testNativeGeneration();testNativeRegenerate()
 testNativeCancel();testNativeClose();testNativeCreateRace();testNativeCreateAccount();testNativeQueuedCancel();testNativeModeAndAba();testNativeOwnerReplacement();testNativeAccount()
 testNativeFailure();testNativeAdmissionAndBusy();testNativeSendFailure();testExternalDoesNotUseNative()
 println("PASS quote AI native contract/runtime: $assertions assertions")
 counts.forEach{(name,count)->println("  $name: $count")}
 println("Boundary: actual production Runtime/NativeBackend/TaskState/Trigger/WeChatMessage; deterministic test-only native adapters; production adapter remains Unavailable; no Android/device/network/Gradle")
}
'''


def main() -> None:
    stubs = dict(STUBS)
    shared = stubs["Main.kt"].split("fun main(args:Array<String>){", 1)[0]
    stubs["Main.kt"] = shared + NATIVE_TESTS
    run_runtime(stubs)


if __name__ == "__main__":
    main()
