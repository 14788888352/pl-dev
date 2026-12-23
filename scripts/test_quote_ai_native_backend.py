"""Run production Runtime/NativeBackend using request-scoped native test adapters.

The production default is Unavailable. A deterministic adapter proves Hchat's
ownership, routing and review contract, not a real WeChat answer interface.
No Gradle, network, Android/device execution, JNI or model-client wrapping.
"""
from __future__ import annotations

from test_quote_ai_runtime import STUBS, main as run_runtime


NATIVE_TESTS = r'''
private class NativePlan(
 val gated:Boolean=false,val ignoreInterrupt:Boolean=false,val gateCreate:Boolean=false,
 val createError:Exception?=null,val error:Exception?=null,val cancelError:Exception?=null,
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
  p.createThread=Thread.currentThread().name;p.created.countDown();p.createError?.let{throw it}
  val request=object:QuoteAiNativeBackend.Request {
   override fun execute(input:QuoteAiInput,directory:File,onProgress:(String)->Unit):QuoteAiResult {
    p.input=input;p.directory=directory;p.progress=onProgress;p.executeThread=Thread.currentThread().name;p.entered.countDown()
    try{p.await(p.release);p.error?.let{throw it};return p.result(directory)}finally{p.returned.countDown()}
   }
    override fun cancel(){p.cancellations.incrementAndGet();p.cancelError?.let{throw it}}
   override fun close(){p.closes.incrementAndGet()}
  }
  requests+=p;p.await(p.createRelease);return request
 }
 fun releaseAll(){plans.forEach{it.createRelease.countDown();it.release.countDown()}}
}
private fun nativeEntered(p:NativePlan){until("native worker entered"){p.entered.count==0L}}
private fun noExternal(){
 expect(QuoteAiSettings.modelLoads.get()==0&&QuoteAiSettings.keywordReads.get()==0,"native mode never reads model configuration or keywords")
 expect(QuoteAiClient.created.get()==0&&QuoteAiClient.calls.isEmpty(),"native mode constructs and executes zero model clients")
 expect(QuoteAiClient.failureReasons.get()==0,"native errors never enter model-client error helpers")
}
private fun withNative(name:String,action:(QuoteAiRuntime,Context,NativeBackend)->Unit){
 val backend=NativeBackend()
 withRuntime("native-$name",takeover=true,nativeBackend=backend){runtime,context->
  QuoteAiSettings.rejectModelLoad=true;QuoteAiSettings.rejectKeywordRead=true
  try{action(runtime,context,backend);noExternal()}finally{backend.releaseAll()}
 }
 expect(backend.requests.all{it.closes.get()==1},"each returned native request closes exactly once after worker exit")
}
private fun nativeImage(name:String="native.png"):(File)->QuoteAiResult={dir->QuoteAiResult(images=listOf(output(dir,name)))}

private fun testNativeTrigger(){
 group="native-trigger"
  for(title in listOf("  #小微 直接解释这段话  ","#小微直接解释这段话","#小微+直接解释这段话","#小微：直接解释这段话"))
   expect(QuoteAiTrigger.nativeCommand(quote(title=title))==QuoteAiTrigger.Command("直接解释这段话",false),"native strips only its configured command: $title")
  for(title in listOf("普通引用回复","#豆包 总结","#小微","#小微 +  "))
   expect(QuoteAiTrigger.nativeCommand(quote(title=title))==null,"ordinary quotes and blank instructions stay untouched: $title")
  expect(QuoteAiTrigger.nativeCommand(quote(title="#问微+总结")," #问微 ")==QuoteAiTrigger.Command("总结",false),"custom native command is independent of model tokens")
  expect(QuoteAiTrigger.nativeCommand(quote(title="#小微 总结"),"#问微")==null,"retired command no longer matches")
  for(token in listOf("","含 空格","x".repeat(41)))expect(QuoteAiTrigger.nativeCommand(quote(title=token+"问题"),token)==null,"invalid imported command cannot claim a task")
 for(type in listOf(3,47,0x10003,0x1002f)) {
   expect(QuoteAiTrigger.nativeCommand(quote(title="#小微识别图片",type=type))==QuoteAiTrigger.Command("识别图片",true),"native image/emoji flags describe original source")
   expect(QuoteAiTrigger.nativeCommand(quote(title="#小微+/generate cat",type=type))==QuoteAiTrigger.Command("/generate cat",true),"native keeps selected source even when instruction requests a new image")
 }
 expect(QuoteAiTrigger.nativeCommand(quote(title=" \n\t"))==null,"blank native instruction ignored")
 expect(QuoteAiTrigger.nativeCommand(quote(title="question",out=0))==null&&QuoteAiTrigger.nativeCommand(original(out=1))==null,"native only consumes outgoing references")
}
private fun testNativeUnavailable(){
 withRuntime("native-unavailable",takeover=true){runtime,context->
  QuoteAiSettings.rejectModelLoad=true;QuoteAiSettings.rejectKeywordRead=true
  expect(!QuoteAiNativeBackend.Unavailable.available,"production default reports unavailable")
  var reason="";try{QuoteAiNativeBackend.Unavailable.createRequest()}catch(e:IllegalStateException){reason=e.message.orEmpty()}
  expect(reason==QuoteAiNativeBackend.Unavailable.REASON,"default factory cannot create a fake native result")
  for(type in listOf(1,3,47)){
    val ui=panel(runtime,quote(title="#小微直接解释引用内容",type=type,cover="<img imgpath=\"outer-cover\"/>"))
   until("unavailable status rendered"){ui.latest().phase==QuoteAiTaskPhase.FAILED};idle(runtime)
   expect(ui.latest().error==reason,"unavailable status stays explicit in local review")
   ui.actions.send("fabricated answer",0);ui.actions.cancel();Handler.drain()
  }
  val count=QuoteAiTaskPanel.shown.size
   for(message in listOf(quote(title=" "),quote(title="#小微测试",out=0),quote(title="#小微测试",time=1),quote(title="#小微测试",id=0),quote(title="#小微测试",account="foreign")))runtime.onMessage(message)
  idle(runtime)
  expect(QuoteAiTaskPanel.shown.size==count,"native retains freshness, outgoing, account and identity gates")
  expect(QuoteAiImageSource.prepared.isEmpty()&&QuoteAiEmojiSource.prepared.isEmpty()&&WeChatApis.messages.storeApi.requests.isEmpty(),"unavailable admission precedes media and original-message lookup")
  expect(context.cacheDir.listFiles().orEmpty().isEmpty(),"unavailable admission allocates no task directory")
  expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"unavailable errors and forged actions have no chat side effect")
  noExternal()
 }
}
private fun testNativeText(){withNative("text"){runtime,_,backend->
 WeChatApis.messages.storeApi.original=original()
  val p=backend.plan(NativePlan(gated=true));val ui=panel(runtime,quote(title="#小微总结原文"));nativeEntered(p)
 expect(p.input==QuoteAiInput("总结原文","native original text"),"native gets exact instruction and verified quoted text")
 expect(p.createThread=="Hchat-QuoteAi"&&p.executeThread=="Hchat-QuoteAi","factory and execution both run on worker")
 expect(ui.latest().phase==QuoteAiTaskPhase.CONNECTING,"native shares existing connection/review states")
 p.emit("下载小微结果");Handler.drain();expect(ui.latest().phase==QuoteAiTaskPhase.DOWNLOADING,"native progress reaches local review")
 p.release.countDown();ready(runtime,ui)
 expect(ui.latest().resultText=="native answer"&&p.closes.get()==1&&p.cancellations.get()==0,"successful request returns answer then closes once")
 expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"native READY never sends automatically")
 val renders=ui.snapshots.size;p.emit("late progress");Handler.drain();expect(ui.snapshots.size==renders,"READY rejects late progress")
 WeChatApis.chatApi.talker="other-chat";ui.actions.send("  人工改写 😀  ",0);ui.actions.send("duplicate",0);idle(runtime)
 expect(sender.sent.toList()==listOf("source-chat" to "  人工改写 😀  "),"approved text sends once to captured original talker")
 expect(ui.closed&&sessions(runtime).isEmpty()&&images.sent.isEmpty(),"manual send finishes only its native review")
}}
private fun testNativeImages(){withNative("images"){runtime,_,backend->
 for(type in listOf(3,47)){
   val vision=backend.plan();val text=panel(runtime,quote(title="#小微解释原图",type=type));ready(runtime,text)
  val input=checkNotNull(vision.input)
  expect(input.question=="解释原图"&&input.imageFile?.isFile==true&&input.quotedText=="[引用图片]","native recognition receives original image/emoji")
  expect(input.editImage&&!input.generateImage&&input.emojiSource==(type==47),"native flags describe source without requiring image output")
  expect(!text.latest().imageTask&&text.latest().resultText=="native answer"&&text.latest().originalImage==input.imageFile,"image recognition may return a plain-text answer")
  text.actions.cancel();Handler.drain()
 }
 val p=backend.plan(NativePlan(result={dir->QuoteAiResult("caption",listOf(output(dir,"a.png"),output(dir,"b.png")))}))
  val ui=panel(runtime,quote(title="#小微加上红鼻子",type=3,quoteContent="<img imgpath=\"selected\"/>",cover="<img imgpath=\"outer-cover\"/>"));ready(runtime,ui)
 expect(p.input?.question=="加上红鼻子"&&p.input?.editImage==true&&ui.latest().imageTask,"actual native images upgrade the review send type")
 expect(QuoteAiImageSource.quotedContents.last().contains("selected")&&!QuoteAiImageSource.quotedContents.last().contains("outer-cover"),"native source excludes outer command cover")
 ui.actions.send("",-1);ui.actions.send("",2);expect(images.sent.isEmpty()&&sender.sent.isEmpty(),"invalid image selection has no sends")
 val selected=ui.latest().resultImages[1];ui.actions.send("ignored caption",1);ui.actions.send("",1);idle(runtime)
 expect(images.sent.toList()==listOf("source-chat" to selected.absolutePath)&&sender.sent.isEmpty(),"only manually selected native image sends once")
 expect(selected.isFile&&p.input!!.imageFile!!.isFile,"async host send retains original/output paths")
}}
private fun testNativeGeneration(){withNative("generation"){runtime,context,backend->
 for(type in listOf(1,3,47)){
  WeChatApis.messages.storeApi.original=if(type==1)original() else null
  val p=backend.plan(NativePlan(result=nativeImage()));val ui=panel(runtime,quote(title="#小微+生成图片：按引用内容画星空",type=type));ready(runtime,ui)
  val input=checkNotNull(p.input)
  expect(input.question=="生成图片：按引用内容画星空"&&!input.generateImage,"native instruction does not discard quoted context")
  if(type==1)expect(input.quotedText=="native original text"&&input.imageFile==null&&!input.editImage,"native text-to-image retains selected text description")
  else expect(input.imageFile?.isFile==true&&input.editImage&&input.emojiSource==(type==47),"native image/emoji-to-image retains selected full source")
  expect(!ui.latest().generationMode&&ui.latest().imageTask&&ui.latest().originalImage==input.imageFile,"actual returned images choose existing image review")
  expect(QuoteAiFiles.cacheInfo(context).activeDirectories==1,"one current native directory lease")
  ui.actions.cancel();Handler.drain()
 }
 expect(QuoteAiImageSource.prepared.size==1&&QuoteAiEmojiSource.prepared.size==1&&WeChatApis.messages.storeApi.requests.isNotEmpty(),"native image-generation instructions resolve their selected text/photo/emoji context")
 expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"native images remain review-only")
}}
private fun testNativeRegenerate(){withNative("regenerate"){runtime,context,backend->
 val old=backend.plan(NativePlan(gated=true,ignoreInterrupt=true,result=nativeImage("obsolete.png")))
  val ui=panel(runtime,quote(title="#小微修改背景",type=3));nativeEntered(old);val previous=future(runtime,ui)
 val source=checkNotNull(ui.latest().originalImage)
 val fresh=backend.plan(NativePlan(gated=true,result=nativeImage("fresh.png")));ui.actions.generate("新的背景");nativeEntered(fresh)
 expect(previous.isCancelled&&old.cancellations.get()==1&&old.closes.get()==0,"regenerate immediately aborts old request but defers release until its worker exits")
 expect(fresh.input?.question=="新的背景"&&fresh.input?.imageFile==source&&fresh.input?.editImage==true,"replacement request reuses immutable original source")
 expect(ui.latest().revision==1L&&QuoteAiImageSource.prepared.size==1&&QuoteAiFiles.cacheInfo(context).activeDirectories==2,"source and replacement directories retained independently")
 val renders=ui.snapshots.size;old.emit("下载旧结果");Handler.drain();expect(ui.snapshots.size==renders,"old revision progress cannot touch replacement")
 old.release.countDown();until("old native finally closes"){old.closes.get()==1};Handler.drain()
 expect(ui.latest().resultImages.isEmpty()&&ui.latest().revision==1L&&source.isFile,"late old result cannot overwrite or cancel current source")
 fresh.release.countDown();ready(runtime,ui)
 expect(ui.latest().resultImages.single().name=="fresh.png"&&sender.sent.isEmpty()&&images.sent.isEmpty(),"only current native result reaches READY")
 ui.actions.send("",0);idle(runtime);expect(images.sent.single().second.endsWith("fresh.png"),"only current revision selected image sends")
}}
private fun testNativeCancel(){withNative("cancel"){runtime,context,backend->
  val p=backend.plan(NativePlan(gated=true,ignoreInterrupt=true));val ui=panel(runtime,quote(title="#小微解释"));nativeEntered(p);val pending=future(runtime,ui)
 ui.actions.cancel();Handler.drain();val renders=ui.snapshots.size
 until("native worker interrupted"){p.interruptions.get()>0}
 expect(pending.isCancelled&&p.cancellations.get()==1&&p.closes.get()==0,"cancel invalidates request and future before worker finally")
 expect(ui.closed&&sessions(runtime).isEmpty()&&QuoteAiFiles.cacheInfo(context).activeDirectories==1,"cancelled worker retains in-use directory only")
 p.emit("迟到进度");p.release.countDown();idle(runtime)
 expect(p.closes.get()==1&&QuoteAiFiles.cacheInfo(context).activeDirectories==0,"actual worker exit releases request and directory")
 ui.actions.send("late",0);ui.actions.generate("late");idle(runtime)
 expect(ui.snapshots.size==renders&&sender.sent.isEmpty()&&images.sent.isEmpty(),"late callback/result/actions cannot revive cancellation")
}}
private fun testNativeCreateRace(){withNative("create-race"){runtime,context,backend->
  val p=backend.plan(NativePlan(ignoreInterrupt=true,gateCreate=true));val ui=panel(runtime,quote(title="#小微解释"))
 until("native factory blocked"){p.created.count==0L};val pending=future(runtime,ui)
 ui.actions.cancel();Handler.drain();p.createRelease.countDown();idle(runtime)
 expect(ui.closed&&pending.isCancelled&&p.entered.count==1L,"factory race never enters execute after cancellation")
 expect(p.cancellations.get()==1&&p.closes.get()==1&&QuoteAiFiles.cacheInfo(context).activeDirectories==0,"late-created request is cancelled/closed without allocating a source directory")
}}
private fun cancellationErrors()=t.mma.utils.HLog.errors.count{it.contains("小微请求取消失败")}
private fun testNativeCancelThrows(){
 for(closeOwner in listOf(false,true))withNative("cancel-throws-$closeOwner"){runtime,context,backend->
  val p=backend.plan(NativePlan(gated=true,ignoreInterrupt=true,cancelError=IllegalStateException("injected cancellation failure")))
   val ui=panel(runtime,quote(title="#小微解释"));nativeEntered(p);val pending=future(runtime,ui);val errors=cancellationErrors()
  if(closeOwner)runtime.close() else ui.actions.cancel()
  Handler.drain();val renders=ui.snapshots.size
  expect(pending.isCancelled&&ui.closed&&sessions(runtime).isEmpty(),"throwing adapter cancel never interrupts Future or panel/session cleanup")
  expect(p.cancellations.get()==1&&p.closes.get()==0&&cancellationErrors()==errors+1,"throwing cancellation is logged once and close stays deferred to worker finally")
  expect(QuoteAiFiles.cacheInfo(context).activeDirectories==1,"throwing cancel preserves a still-running worker's directory")
  if(closeOwner)expect(WeChatApis.lifecycleApi.listeners.isEmpty(),"throwing cancel never prevents owner lifecycle release")
  p.emit("late throwing-cancel progress");p.release.countDown()
  if(closeOwner)until("throwing-cancel owner executors terminate"){executor(runtime).isTerminated&&executor(runtime,"failures").isTerminated} else idle(runtime)
  Handler.drain()
  expect(p.closes.get()==1&&QuoteAiFiles.cacheInfo(context).activeDirectories==0,"worker finally closes and releases after cancellation exception")
  expect(ui.snapshots.size==renders&&sender.sent.isEmpty()&&images.sent.isEmpty(),"throwing cancel cannot let late progress/result escape")
 }
}
private fun testNativeCreateCancelThrows(){withNative("create-cancel-throws"){runtime,context,backend->
 val p=backend.plan(NativePlan(ignoreInterrupt=true,gateCreate=true,cancelError=IllegalStateException("late-created cancel failure")))
  val ui=panel(runtime,quote(title="#小微解释"));until("throwing-cancel factory blocks"){p.created.count==0L}
 val pending=future(runtime,ui);ui.actions.cancel();Handler.drain();val errors=cancellationErrors()
 p.createRelease.countDown();idle(runtime)
 expect(ui.closed&&pending.isCancelled&&p.entered.count==1L,"late-created throwing-cancel request never enters execute")
 expect(p.cancellations.get()==1&&p.closes.get()==1&&cancellationErrors()==errors+1,"factory rejection swallows cancel failure and still closes returned request")
 expect(QuoteAiFiles.cacheInfo(context).activeDirectories==0&&sender.sent.isEmpty()&&images.sent.isEmpty(),"factory cancellation error allocates no directory and sends nothing")
}}
private fun testNativeRoutingCancelThrows(){withNative("routing-cancel-throws"){runtime,context,backend->
 val running=mutableListOf<NativePlan>();val reviews=mutableListOf<QuoteAiTaskPanel>();val pending=mutableListOf<Future<*>>()
 repeat(2){
  val p=backend.plan(NativePlan(gated=true,ignoreInterrupt=true,cancelError=IllegalStateException("route cancellation failure")))
   val ui=panel(runtime,quote(title="#小微running-$it"));nativeEntered(p);running+=p;reviews+=ui;pending+=future(runtime,ui)
 }
 val queued=mutableListOf<NativePlan>()
 repeat(2){
  queued+=backend.plan(NativePlan(cancelError=IllegalStateException("uncreated request")))
   val ui=panel(runtime,quote(title="#小微queued-$it"));reviews+=ui;pending+=future(runtime,ui)
 }
 expect(executor(runtime).queue.size==2&&sessions(runtime).size==4,"two active and two queued native tasks before route cancellation")
 val errors=cancellationErrors();QuoteAiSettings.xiaowei=false;runtime.onRoutingChanged();Handler.drain()
 expect(pending.all{it.isCancelled}&&reviews.all{it.closed}&&sessions(runtime).isEmpty(),"one throwing adapter cannot interrupt cancellation of every automatic task")
 expect(running.all{it.cancellations.get()==1&&it.closes.get()==0}&&cancellationErrors()==errors+2,"both active adapter cancellation failures are logged without skipping the next task")
 expect(queued.all{it.created.count==1L&&it.entered.count==1L},"route-cancelled queued work never constructs a native request")
 running.forEach{it.emit("late obsolete route");it.release.countDown()};idle(runtime)
 expect(running.all{it.closes.get()==1}&&backend.requests.size==2&&QuoteAiFiles.cacheInfo(context).activeDirectories==0,"all retired automatic workers close requests and release directories")
 expect(reviews.all{it.latest().phase==QuoteAiTaskPhase.CANCELLED}&&sender.sent.isEmpty()&&images.sent.isEmpty(),"throwing route cancellation never revives or publishes a retired result")
}}
private fun testNativeRegenerateCancelThrows(){withNative("regenerate-cancel-throws"){runtime,context,backend->
 val old=backend.plan(NativePlan(gated=true,ignoreInterrupt=true,cancelError=IllegalStateException("old revision cancel failure"),result=nativeImage("obsolete.png")))
  val ui=panel(runtime,quote(title="#小微修改图片",type=3));nativeEntered(old);val previous=future(runtime,ui);val source=checkNotNull(ui.latest().originalImage)
 val fresh=backend.plan(NativePlan(gated=true,result=nativeImage("after-cancel-error.png")));val errors=cancellationErrors()
 ui.actions.generate("新的背景");nativeEntered(fresh)
 expect(previous.isCancelled&&old.cancellations.get()==1&&cancellationErrors()==errors+1,"regenerate continues cancelling old Future after adapter cancel throws")
 expect(ui.latest().revision==1L&&!ui.closed&&fresh.input?.question=="新的背景"&&fresh.input?.imageFile==source,"cancel exception never blocks independent replacement request")
 expect(old.closes.get()==0&&QuoteAiFiles.cacheInfo(context).activeDirectories==2,"replacement retains source while old worker still owns its request")
 old.emit("late obsolete revision");old.release.countDown();until("throwing-cancel old revision finally closes"){old.closes.get()==1};Handler.drain()
 fresh.release.countDown();ready(runtime,ui)
 expect(ui.latest().resultImages.single().name=="after-cancel-error.png"&&fresh.closes.get()==1&&source.isFile,"current revision alone completes after old cancellation error")
 ui.actions.send("",0);idle(runtime)
 expect(images.sent.single().second.endsWith("after-cancel-error.png")&&sender.sent.isEmpty()&&QuoteAiFiles.cacheInfo(context).activeDirectories==0,"replacement after cancel failure retains normal reviewed send and lease cleanup")
}}
private fun testNativeRoutingAba(){withNative("routing-aba"){runtime,_,backend->
  val old=backend.plan(NativePlan(gated=true,ignoreInterrupt=true));val stale=panel(runtime,quote(title="#小微旧问题"));nativeEntered(old)
 QuoteAiSettings.xiaowei=false;runtime.onRoutingChanged();QuoteAiSettings.xiaowei=true;runtime.onRoutingChanged();Handler.drain()
 expect(stale.closed&&old.cancellations.get()==1&&stale.latest().phase==QuoteAiTaskPhase.CANCELLED,"routing epoch revokes automatic task across quick A-B-A")
  val current=backend.plan();val ui=panel(runtime,quote(title="#小微新问题"));until("current route READY while obsolete worker is blocked"){ui.latest().phase==QuoteAiTaskPhase.READY}
 val renders=ui.snapshots.size;old.emit("旧模式进度");old.release.countDown();idle(runtime)
 expect(ui.snapshots.size==renders&&ui.latest().resultText=="native answer"&&current.closes.get()==1,"old routing callbacks/results cannot touch current same-runtime task")
 expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"mode switch itself never sends content")
 ui.actions.cancel();Handler.drain()
}}
private fun testNativeAccountAndClose(){withNative("account-close"){runtime,context,backend->
  val old=backend.plan(NativePlan(gated=true,ignoreInterrupt=true));val ui=panel(runtime,quote(title="#小微解释"));nativeEntered(old)
  WeChatApis.accountApi.id="account-b";old.emit("observe account switch");WeChatApis.accountApi.id="account-a";Handler.drain()
 expect(ui.closed&&old.cancellations.get()==1,"observed account switch cannot be undone by ABA")
 old.release.countDown();idle(runtime)
  val last=backend.plan(NativePlan(gated=true,ignoreInterrupt=true));val lastUi=panel(runtime,quote(title="#小微close"));nativeEntered(last)
 runtime.close();runtime.close();Handler.drain();val renders=lastUi.snapshots.size
 expect(lastUi.closed&&last.cancellations.get()==1&&last.closes.get()==0&&WeChatApis.lifecycleApi.listeners.isEmpty(),"owner close revokes once without closing an active worker's request")
 last.emit("late close");last.release.countDown();until("closed native executors exit"){executor(runtime).isTerminated&&executor(runtime,"failures").isTerminated};Handler.drain()
 expect(last.closes.get()==1&&QuoteAiFiles.cacheInfo(context).activeDirectories==0,"owner worker exit releases deferred resources")
 expect(lastUi.snapshots.size==renders&&sender.sent.isEmpty()&&images.sent.isEmpty(),"closed owner ignores late native output")
}}
private fun testNativeErrors(){withNative("errors"){runtime,_,backend->
 for(p in listOf(NativePlan(error=java.io.IOException("https://private/result?secret=credential")),NativePlan(createError=IllegalStateException("native-id-sensitive")),NativePlan(result={QuoteAiResult()}),NativePlan(error=java.io.InterruptedIOException("private interruption")))){
   backend.plan(p);val ui=panel(runtime,quote(title="#小微解释"));until("native failure rendered"){ui.latest().phase==QuoteAiTaskPhase.FAILED};idle(runtime)
  expect(ui.latest().error in setOf("小微任务失败，请检查原生回答通道","小微任务已中断"),"native errors expose only fixed local status")
  expect(p.closes.get()==if(p.createError==null)1 else 0,"returned request closes once even on native error")
  ui.actions.send("fake answer",0);ui.actions.cancel();Handler.drain()
 }
 expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"native error never publishes chat failure or fabricated answer")
}}
private fun testExactHostAndExternal(){
 for((name,code) in listOf("8.0.80" to 3219L,"8.0.79" to 3220L,"8.0.78" to 3180L,null to 3220L)){
  val backend=NativeBackend()
  withRuntime("native-host-${name ?: "null"}-$code",takeover=true,nativeBackend=backend,hostName=name,hostCode=code){runtime,_->
   val p=plan();val ui=panel(runtime);ready(runtime,ui)
   expect(p.input?.question=="问题"&&QuoteAiSettings.modelLoads.get()==1&&QuoteAiClient.created.get()==1,"other exact build preserves existing keyword/model route")
   expect(backend.probes.get()==0&&backend.requests.isEmpty(),"other host does not probe injected native adapter")
   ui.actions.cancel();Handler.drain()
  }
 }
 val backend=NativeBackend()
 withRuntime("native-off-external",nativeBackend=backend){runtime,_->
  val p=plan();val ui=panel(runtime);ready(runtime,ui)
  expect(p.input?.question=="问题"&&backend.probes.get()==0,"default-off exact host still uses original model route")
  ui.actions.cancel();Handler.drain()
 }
}
private fun testLongPressNativeIsolation(){
 val backend=NativeBackend()
 withRuntime("native-long-press-isolation",takeover=true,nativeBackend=backend){runtime,_->
  QuoteAiSettings.longPress=true;QuoteAiSettings.rejectKeywordRead=true
  val preset=QuoteAiConfig("manual-chat","manual-image");QuoteAiSettings.config=preset
  val d=draft(runtime,original());QuoteAiSettings.xiaowei=false;runtime.onRoutingChanged();QuoteAiSettings.xiaowei=true;runtime.onRoutingChanged();Handler.drain()
  expect(!d.closed,"automatic route changes preserve pending long-press draft")
  val p=plan(Plan(gated=true));d.submit("手动问题",Mode.CHAT);entered(p);val ui=QuoteAiTaskPanel.shown.single()
  QuoteAiSettings.xiaowei=false;runtime.onRoutingChanged();QuoteAiSettings.xiaowei=true;runtime.onRoutingChanged();Handler.drain()
  expect(!ui.closed&&p.client!!.cancellations.get()==0,"automatic route changes preserve active manual model request")
  expect(p.config===preset&&p.input==QuoteAiInput("手动问题","native original text"),"long press uses existing saved model and question while native flag is on")
  expect(backend.probes.get()==0&&backend.requests.isEmpty()&&QuoteAiSettings.keywordReads.get()==0,"manual mode neither calls native backend nor needs model keywords")
  p.release.countDown();ready(runtime,ui);ui.actions.send("审核回答",0);idle(runtime)
  expect(sender.sent.toList()==listOf("source-chat" to "审核回答")&&QuoteAiClient.created.get()==1&&QuoteAiSettings.modelLoads.get()==1,"long-press review keeps normal manual model send")
 }
}
fun main(args:Array<String>){
 root=File(args[0]).also{it.mkdirs()}
 testNativeTrigger();testNativeUnavailable();testNativeText();testNativeImages();testNativeGeneration();testNativeRegenerate()
 testNativeCancel();testNativeCreateRace();testNativeRoutingAba();testNativeAccountAndClose();testNativeErrors()
 testNativeCancelThrows();testNativeCreateCancelThrows();testNativeRoutingCancelThrows();testNativeRegenerateCancelThrows()
 testExactHostAndExternal();testLongPressNativeIsolation()
 println("PASS quote AI native routing/contract: $assertions assertions")
 counts.forEach{(name,count)->println("  $name: $count")}
 println("Boundary: production Runtime/NativeBackend/TaskState/Trigger/WeChatMessage; deterministic native test adapter only; production remains Unavailable; no Android/device/network/Gradle")
}
'''


def main() -> None:
    stubs = dict(STUBS)
    shared = stubs["Main.kt"].split("fun main(args:Array<String>){", 1)[0]
    stubs["Main.kt"] = shared + NATIVE_TESTS
    run_runtime(stubs)


if __name__ == "__main__":
    main()
