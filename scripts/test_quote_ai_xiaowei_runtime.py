"""Execute production runtime/native boundary/task state with snapshot adapters.

The real Panel visibility lifecycle also runs in test_quote_ai_prompt.py; this
suite establishes request ownership, revision gates and send admission with
deterministic worker ordering. No Gradle, live host, network or JNI execution.
"""
from __future__ import annotations

from test_quote_ai_native_backend import NATIVE_TESTS
from test_quote_ai_runtime import BASE, STUBS, main as run_runtime


SCENARIOS = r'''
private fun textWorking(ui:QuoteAiTaskPanel,text:String,label:String){
 Handler.drain()
 expect(ui.latest().resultText==text&&ui.latest().phase==QuoteAiTaskPhase.WORKING,label)
 expect(!sessionStateForTest(ui).beginSend("forged",0),"streamed text remains unsendable")
}
private lateinit var activeRuntime:QuoteAiRuntime
private fun sessionStateForTest(ui:QuoteAiTaskPanel):QuoteAiTaskState {
 val value=sessions(activeRuntime).values.single{entry->
  val field=entry.javaClass.getDeclaredField("state").apply{isAccessible=true}
  (field.get(entry) as QuoteAiTaskState).snapshot().id==ui.latest().id
 }
 return value.javaClass.getDeclaredField("state").apply{isAccessible=true}.get(value) as QuoteAiTaskState
}
private fun testFullSnapshots(){withNative("stream-full"){runtime,_,backend->
 activeRuntime=runtime
 val p=backend.plan(NativePlan(gated=true));val ui=panel(runtime,quote(title="#小微总结"));nativeEntered(p)
 expect(p.updateCalls.get()==1&&p.legacyCalls.get()==0,"runtime selects executeWithUpdates override")
 p.emit("小微正在生成");Handler.drain()
 expect(ui.latest().resultText.isEmpty()&&ui.latest().phase==QuoteAiTaskPhase.WORKING,"progress updates status only")
 p.emitText("第一段");textWorking(ui,"第一段","first full snapshot reaches read-only review")
 p.emitText("第一段\n第二段");textWorking(ui,"第一段\n第二段","second full snapshot replaces without duplicating prefix")
 val renders=ui.snapshots.size;p.emitText("第一段\n第二段");Handler.drain()
 expect(ui.snapshots.size==renders,"identical full snapshot is deduplicated")
 p.emitText("");textWorking(ui,"","empty replacement clears an obsolete full snapshot")
 p.emitText("修订后的全文");textWorking(ui,"修订后的全文","shorter revised snapshot replaces previous body")
 p.emit("下载状态，不是正文");Handler.drain()
 expect(ui.latest().resultText=="修订后的全文","progress labels never replace the answer")
 ui.actions.send("forged incomplete",0);Handler.drain()
 expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"forged send before terminal return is rejected")
 p.emitText("已确认的最终全文",true);textWorking(ui,"已确认的最终全文","confirmed-end snapshot still waits for final execute result")
 p.release.countDown();ready(runtime,ui)
 expect(ui.latest().resultText=="native answer"&&p.closes.get()==1,"returned validated result is authoritative terminal body")
 val terminal=ui.snapshots.size;p.emitText("late overwrite",true);ui.presentation(true);Handler.drain()
 expect(ui.snapshots.size==terminal&&p.presentations.last()==false,"closed request rejects late text and presentation")
 ui.actions.send("人工确认结果",0);idle(runtime)
 expect(sender.sent.single()==("source-chat" to "人工确认结果"),"only manually reviewed terminal text is sent")
}}
private fun testStreamPresentation(){withNative("stream-presentation"){runtime,_,backend->
 val p=backend.plan(NativePlan(gated=true));val ui=panel(runtime,quote(title="#小微可见性"));nativeEntered(p)
 expect(p.presentations.toList()==listOf(false),"unshown surface never gets optimistic visible acknowledgement")
 ui.presentation(true);ui.presentation(true);ui.presentation(false);ui.presentation(true)
 expect(p.presentations.toList()==listOf(false,true,false,true),"actual visibility transitions forwarded and deduplicated")
 ui.actions.cancel();Handler.drain()
 expect(p.presentations.last()==false&&p.events.takeLast(2)==listOf("cancel","close"),"hidden acknowledgement precedes cancel then close")
 val retired=p.presentations.toList();ui.presentation(true);Handler.drain()
 expect(p.presentations==retired&&p.closes.get()==1,"retired panel cannot re-present a cancelled request")
 p.release.countDown();idle(runtime);expect(p.closes.get()==1,"finally does not close cancelled request twice")
}}
private fun testReplacementSnapshots(){withNative("stream-revision"){runtime,_,backend->
 activeRuntime=runtime
 val old=backend.plan(NativePlan(gated=true,ignoreInterrupt=true,result=nativeImage("obsolete.png")))
 val ui=panel(runtime,quote(title="#小微修改图片",type=3));nativeEntered(old);ui.presentation(true)
 old.emitText("旧正文");textWorking(ui,"旧正文","old revision starts streaming")
 val fresh=backend.plan(NativePlan(gated=true,result=nativeImage("current.png")))
 ui.actions.generate("新版描述");nativeEntered(fresh)
 expect(old.cancellations.get()==1&&old.closes.get()==1&&fresh.presentations.last()==true,"replacement closes old request and inherits actual current presentation")
 val renders=ui.snapshots.size;old.emitText("迟到旧全文",true);old.emit("迟到旧进度");Handler.drain()
 expect(ui.snapshots.size==renders&&ui.latest().revision==1L&&ui.latest().resultText.isEmpty(),"old revision callbacks cannot overwrite replacement")
 fresh.emitText("新全文");textWorking(ui,"新全文","replacement accepts only its own full snapshot")
 old.release.countDown();until("retired worker returns"){old.returned.count==0L};Handler.drain()
 expect(ui.latest().resultText=="新全文"&&!ui.closed,"old worker finally cannot clear the replacement request")
 fresh.release.countDown();ready(runtime,ui)
 expect(ui.latest().imageTask&&ui.latest().resultImages.single().name=="current.png","validated image return replaces streaming preview")
 ui.actions.cancel();Handler.drain()
}}
private fun testLateStreamGates(){
 for(mode in listOf("account","route","closed","activity"))withNative("stream-gate-$mode"){runtime,_,backend->
  val p=backend.plan(NativePlan(gated=true,ignoreInterrupt=true));val ui=panel(runtime,quote(title="#小微测试"));nativeEntered(p)
  when(mode){
   "account"->{WeChatApis.accountApi.id="different";p.emitText("stale account");WeChatApis.accountApi.id="account-a"}
   "route"->{QuoteAiSettings.xiaowei=false;runtime.onRoutingChanged();QuoteAiSettings.xiaowei=true;runtime.onRoutingChanged();p.emitText("stale route")}
   "closed"->{runtime.close();p.emitText("stale runtime")}
   "activity"->{WeChatApis.activityApi.value!!.isDestroyed=true;p.emitText("stale activity")}
  }
  Handler.drain()
  expect(ui.closed&&p.cancellations.get()==1&&p.closes.get()==1,"$mode invalidation revokes and closes current request")
  val retired=ui.snapshots.size;p.emitText("late finalized body",true);p.release.countDown()
  if(mode=="closed")until("closed stream worker exits"){executor(runtime).isTerminated&&executor(runtime,"failures").isTerminated} else idle(runtime)
  Handler.drain()
  expect(ui.snapshots.size==retired&&sender.sent.isEmpty()&&images.sent.isEmpty(),"$mode late callback cannot publish or send")
 }
}
private fun testDefaultRequestCompatibility(){
 group="stream-default-methods"
 val events=mutableListOf<String>()
 val request=object:QuoteAiNativeBackend.Request {
  override fun execute(input:QuoteAiInput,directory:File,onProgress:(String)->Unit):QuoteAiResult {events+="execute";onProgress("legacy stage");return QuoteAiResult("legacy answer")}
  override fun cancel(){events+="cancel"};override fun close(){events+="close"}
 }
 request.presentation(true)
 val result=request.executeWithUpdates(QuoteAiInput("q","context"),root,{events+=it}){_,_->error("legacy execute does not invent a text update")}
 expect(result.text=="legacy answer"&&events==listOf("execute","legacy stage"),"legacy request implementations retain exact execute behavior through default methods")
 request.cancel();request.close()
}
private fun testTextAdoptionState(){
 group="text-adoption-state"
 val body=" 当前完整正文\n第二段 "
 val base=QuoteAiTaskSnapshot("adopt",revision=7,description="question",nativeTextReview=true,
  phase=QuoteAiTaskPhase.WORKING,resultText=body,sourceInfo="源图：fixture")
 expect(!QuoteAiTaskSnapshot("legacy",description="question").nativeTextReview,"existing callers have no native adoption capability")
 for(phase in QuoteAiTaskPhase.entries){
  val state=QuoteAiTaskState(base.copy(phase=phase));val before=state.snapshot()
  val accepted=state.adoptCurrentText(7,body)
  expect(accepted==(phase==QuoteAiTaskPhase.WORKING),"state adoption gate $phase")
  if(!accepted)expect(state.snapshot()==before,"rejected $phase adoption is side-effect free")
 }
 data class Rejection(val label:String,val snapshot:QuoteAiTaskSnapshot,val text:String,val revision:Long=7)
 for((label,snapshot,text,revision) in listOf(
  Rejection("ordinary model",base.copy(nativeTextReview=false),body),
  Rejection("image task",base.copy(imageTask=true),body),
  Rejection("has image result",base.copy(resultImages=listOf(File(root,"image-result"))),body),
  Rejection("empty",base.copy(resultText=""),""),
  Rejection("whitespace",base.copy(resultText=" \t\n")," \t\n"),
  Rejection("wrong revision",base,body,6),
  Rejection("old visible body",base,"旧正文"),
  Rejection("trimmed visible body",base,body.trim())
 )){
  val state=QuoteAiTaskState(snapshot);val before=state.snapshot()
  expect(!state.adoptCurrentText(revision,text)&&state.snapshot()==before,"reject $label without mutation")
 }
 val state=QuoteAiTaskState(base)
 expect(state.adoptCurrentText(7,body),"explicit current native text accepted")
 val adopted=state.snapshot()
 expect(adopted==base.copy(revision=8,phase=QuoteAiTaskPhase.READY,progressText="已采用当前文字，可编辑后发送"),"adoption freezes exact text and preserves source fields under a new revision")
 expect(!state.adoptCurrentText(7,body)&&!state.adoptCurrentText(8,body),"duplicate adoption is rejected at both revisions")
 expect(!state.textSnapshot(7,"late body",true)&&!state.progress(7,"下载小微生成图片")&&
  !state.complete(7,QuoteAiResult("late final"))&&!state.fail(7,"late timeout")&&state.snapshot()==adopted,"old body/progress/final/failure cannot overwrite adopted READY")
 expect(state.beginSend("人工编辑后的采用文字",0)&&!state.beginSend("duplicate",0),"adopted READY retains one-shot manual send admission")
 expect(!state.adoptCurrentText(8,"人工编辑后的采用文字")&&state.sent(8),"adoption never bypasses SENDING/SENT")
 val automatic=QuoteAiTaskState(base)
 expect(automatic.complete(7,QuoteAiResult("automatic final"))&&!automatic.adoptCurrentText(7,body),"automatic final wins before adoption")
 val cancelled=QuoteAiTaskState(base)
 expect(cancelled.cancel()&&!cancelled.adoptCurrentText(7,body)&&!cancelled.beginSend(body,0),"cancellation is distinct and cannot be adopted or sent")
 val replacement=QuoteAiTaskState(base)
 expect(replacement.regenerate("新图片描述")==8L&&!replacement.adoptCurrentText(7,body)&&
  !replacement.adoptCurrentText(8,body),"replacement revision cannot adopt old text")
 repeat(32){iteration->
  val race=QuoteAiTaskState(base);val start=CountDownLatch(1)
  val adoptedWon=java.util.concurrent.atomic.AtomicBoolean();val finalWon=java.util.concurrent.atomic.AtomicBoolean()
  val adopter=Thread{start.await();adoptedWon.set(race.adoptCurrentText(7,body))}
  val finisher=Thread{start.await();finalWon.set(race.complete(7,QuoteAiResult("automatic final")))}
  adopter.start();finisher.start();start.countDown();adopter.join(5000);finisher.join(5000)
  expect(!adopter.isAlive&&!finisher.isAlive&&adoptedWon.get().xor(finalWon.get()),"one synchronized completion winner in auto-final/adoption race $iteration")
  val result=race.snapshot()
  expect(result.phase==QuoteAiTaskPhase.READY&&result.revision==if(adoptedWon.get())8L else 7L,"winning completion owns revision $iteration")
  expect(result.resultText==if(adoptedWon.get())body else "automatic final","winning completion owns whole text $iteration")
 }
}
private fun testTextAdoptionWithoutFinal(){
 for(type in listOf(1,3))withNative("text-adoption-no-final-$type"){runtime,context,backend->
  activeRuntime=runtime
  if(type==3)WeChatApis.messages.storeApi.original=original(type=3)
  val p=backend.plan(NativePlan(gated=true,ignoreInterrupt=true,result={dir->QuoteAiResult("late automatic body",listOf(output(dir,"late.png")))}))
  val ui=panel(runtime,quote(title="#小微识别并解释",type=type));nativeEntered(p)
  val oldFuture=future(runtime,ui)
  p.emitText("第一段");textWorking(ui,"第一段","first partial body")
  val visible=ui.latest()
  p.emitText(" 最后一次完整快照\n第二段 ") // Deliberately leave Handler/UI on the previous visible body.
  ui.actions.adoptCurrentText(visible.revision,visible.resultText);Handler.drain()
  val latest=ui.latest();val body=latest.resultText
  expect(body==" 最后一次完整快照\n第二段 "&&latest.phase==QuoteAiTaskPhase.WORKING,"stale visible text is rejected and latest full snapshot is re-rendered")
  expect(p.cancellations.get()==0&&!oldFuture.isCancelled,"stale text never cancels pending work")
  ui.actions.adoptCurrentText(latest.revision-1,body);Handler.drain()
  expect(ui.latest().phase==QuoteAiTaskPhase.WORKING&&p.cancellations.get()==0,"wrong revision action does not adopt or cancel current work")
  expect(latest.nativeTextReview&&QuoteAiPanelState(latest).canAdoptCurrentText(),"native streamed text exposes the explicit review capability")
  ui.presentation(true)
  val source=latest.originalImage
  ui.actions.adoptCurrentText(latest.revision,body);Handler.drain()
  val adopted=ui.latest()
  expect(adopted.phase==QuoteAiTaskPhase.READY&&adopted.revision==latest.revision+1&&adopted.resultText==body,"user adoption reaches READY without a final callback or execute return")
  expect(adopted.progressText=="已采用当前文字，可编辑后发送"&&adopted.error.isEmpty()&&!ui.closed,"adoption is a local review result, not cancellation or host final")
  expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"adopting text sends no chat message")
  expect(p.cancellations.get()==1&&p.closes.get()==1&&oldFuture.isCancelled&&p.returned.count==1L,"captured native work cancels/closes once while noninterruptible worker remains alive")
  val session=sessions(runtime).getValue(adopted.id)
  expect(field(session,"nativeRequest")==null&&field(session,"future")==null,"retired request and Future are cleared from the review session")
  expect((field(session,"activeWorkers") as Map<*,*>).values.single()==1,"Future.cancel does not pretend the actual worker has exited")
  expect(checkNotNull(p.directory).exists()&&QuoteAiFiles.cacheInfo(context).activeDirectories==1,"old worker retains its live cache lease after adoption")
  if(type==3)expect(source!=null&&source.isFile&&adopted.originalImage==source,"adoption retains the exact quoted source image")
  val policy=QuoteAiPanelState(adopted)
  expect(!policy.busy&&!policy.canAdoptCurrentText()&&policy.canSend(false),"adopted review stops waiting and enables normal text send")
  val renders=ui.snapshots.size
  p.emitText("迟到全文",true);p.emit("下载小微生成图片");ui.presentation(true);Handler.drain()
  expect(ui.snapshots.size==renders&&ui.latest()==adopted,"retired callbacks do not even schedule another review render")
  ui.actions.adoptCurrentText(latest.revision,body);ui.actions.adoptCurrentText(adopted.revision,body);Handler.drain()
  expect(ui.latest()==adopted&&p.presentations.last()==false&&p.cancellations.get()==1,"duplicate adoption and presentation cannot revive retired work")
  p.release.countDown();idle(runtime)
  expect(ui.latest()==adopted&&p.closes.get()==1&&p.cancellations.get()==1,"late image/final return cannot replace adopted text or close request twice")
  if(type==3)expect(source!!.isFile&&QuoteAiFiles.cacheInfo(context).activeDirectories==1,"source directory remains retained for the live adopted review after old worker exits")
  else expect(QuoteAiFiles.cacheInfo(context).activeDirectories==0,"source-free obsolete directory releases only after actual worker exit")
  ui.actions.send("人工修改后的采用结果",0);ui.actions.send("重复发送",0);idle(runtime)
  expect(sender.sent==listOf("source-chat" to "人工修改后的采用结果")&&images.sent.isEmpty(),"only explicit manual send emits exactly the edited adopted text once")
  expect(ui.closed&&QuoteAiFiles.cacheInfo(context).activeDirectories==0,"send closes adopted review and releases remaining local leases")
 }
}
private fun testTextAdoptionLateErrors(){
 for(error in listOf(java.io.IOException("late failure"),java.net.SocketTimeoutException("late timeout"),InterruptedException("late interruption")))
  withNative("text-adoption-${error.javaClass.simpleName}"){runtime,_,backend->
   activeRuntime=runtime
   val p=backend.plan(NativePlan(gated=true,ignoreInterrupt=true,error=error));val ui=panel(runtime,quote(title="#小微文字"));nativeEntered(p)
   p.emitText("保留正文");textWorking(ui,"保留正文","draft exists before late error")
   ui.actions.adoptCurrentText(ui.latest().revision,ui.latest().resultText);Handler.drain();val adopted=ui.latest()
   p.release.countDown();idle(runtime)
   expect(adopted.phase==QuoteAiTaskPhase.READY&&ui.latest()==adopted&&!ui.closed,"late ${error.javaClass.simpleName} cannot change adopted READY into FAILED/CANCELLED")
   expect(sender.sent.isEmpty()&&images.sent.isEmpty()&&p.cancellations.get()==1&&p.closes.get()==1,"late error remains local and cleanup is one-shot")
  }
}
private fun testTextAdoptionAutoFinalFirst(){withNative("text-adoption-auto-first"){runtime,_,backend->
 activeRuntime=runtime
 val p=backend.plan(NativePlan(gated=true));val ui=panel(runtime,quote(title="#小微自动完成"));nativeEntered(p)
 p.emitText("按钮所见正文");textWorking(ui,"按钮所见正文","body before automatic final")
 val visible=ui.latest();p.release.countDown();ready(runtime,ui);val automatic=ui.latest()
 ui.actions.adoptCurrentText(visible.revision,visible.resultText);Handler.drain()
 expect(ui.latest()==automatic&&automatic.phase==QuoteAiTaskPhase.READY&&automatic.resultText=="native answer"&&automatic.revision==visible.revision,"automatic final arriving first wins over the old adoption click")
 expect(p.cancellations.get()==0&&p.closes.get()==1&&sender.sent.isEmpty(),"late adoption does not cancel a finished request or send automatically")
}}
private fun testTextAdoptionSendBeforeWorkerExit(){withNative("text-adoption-live-worker-send"){runtime,context,backend->
 activeRuntime=runtime;WeChatApis.messages.storeApi.original=original(type=3)
 val p=backend.plan(NativePlan(gated=true,ignoreInterrupt=true));val ui=panel(runtime,quote(title="#小微识图",type=3));nativeEntered(p)
 p.emitText("可采用的识图正文");textWorking(ui,"可采用的识图正文","source-backed body before adoption")
 val old=future(runtime,ui);val source=checkNotNull(ui.latest().originalImage)
 ui.actions.adoptCurrentText(ui.latest().revision,ui.latest().resultText);Handler.drain()
 expect(ui.latest().phase==QuoteAiTaskPhase.READY&&p.returned.count==1L&&old.isCancelled&&sender.sent.isEmpty(),"adopted review is usable while actual old worker is still blocked")
 ui.actions.send("人工确认后发送",0)
 until("manual adopted send completes before old worker returns"){ui.closed}
 expect(p.returned.count==1L&&sender.sent==listOf("source-chat" to "人工确认后发送"),"manual send is independent of old worker exit and occurs exactly once")
 expect(source.isFile&&checkNotNull(p.directory).exists()&&QuoteAiFiles.cacheInfo(context).activeDirectories==1,"closing sent review still retains source until noninterruptible worker exits")
 p.emitText("迟到答案",true);p.release.countDown();idle(runtime)
 expect(ui.latest().phase==QuoteAiTaskPhase.SENT&&p.closes.get()==1&&QuoteAiFiles.cacheInfo(context).activeDirectories==0,"actual worker exit alone releases retired source lease after send")
}}
private fun testTextAdoptionCancelFailure(){withNative("text-adoption-cancel-throws"){runtime,_,backend->
 activeRuntime=runtime
 val p=backend.plan(NativePlan(gated=true,ignoreInterrupt=true,cancelError=java.io.IOException("cancel failed")))
 val ui=panel(runtime,quote(title="#小微采用取消异常"));nativeEntered(p);p.emitText("采用正文");Handler.drain()
 val old=future(runtime,ui);val errors=cancellationErrors()
 ui.actions.adoptCurrentText(ui.latest().revision,ui.latest().resultText);Handler.drain();val adopted=ui.latest()
 expect(adopted.phase==QuoteAiTaskPhase.READY&&old.isCancelled&&p.cancellations.get()==1&&p.closes.get()==1,"adapter cancellation error cannot skip old Future cancellation or one-shot close")
 expect(cancellationErrors()==errors+1&&adopted.error.isEmpty()&&sender.sent.isEmpty(),"cancellation error is logged without replacing adopted review or sending")
 p.release.countDown();idle(runtime);expect(ui.latest()==adopted,"late worker return after cancel failure cannot replace adopted review")
}}
private fun testTextAdoptionCapturedFuture(){withNative("text-adoption-captured-future"){runtime,context,backend->
 activeRuntime=runtime
 val p=backend.plan(NativePlan(gated=true,ignoreInterrupt=true));val ui=panel(runtime,quote(title="#小微旧任务句柄"));nativeEntered(p)
 p.emitText("采用正文");Handler.drain();val old=future(runtime,ui)
 val sendEntered=CountDownLatch(1);val sendRelease=CountDownLatch(1)
 sender.hook={_,_->sendEntered.countDown();check(sendRelease.await(5,TimeUnit.SECONDS));true}
 // Inject an explicit second user action while the retired request's cancel callback is on-stack.
 // The newly submitted send Future must survive the adoption method's later cancellation step.
 p.cancelHook={ui.actions.send("取消旧句柄期间的人工发送",0)}
 try{
  ui.actions.adoptCurrentText(ui.latest().revision,ui.latest().resultText);Handler.drain()
  until("new send worker entered during retired request cancellation"){sendEntered.count==0L}
  val sending=future(runtime,ui)
  expect(old.isCancelled&&sending!==old&&!sending.isCancelled&&ui.latest().phase==QuoteAiTaskPhase.SENDING,"adoption cancels captured old Future rather than newly submitted send Future")
  expect(p.returned.count==1L&&p.cancellations.get()==1&&p.closes.get()==1,"retired worker still alive while replacement send is pending")
  val session=sessions(runtime).getValue(ui.latest().id)
  p.release.countDown()
  until("old worker fully exits while new send remains blocked"){
   synchronized(session){(field(session,"activeWorkers") as Map<*,*>).keys==setOf(ui.latest().revision)}
  }
  expect(p.returned.count==0L&&field(session,"future")===sending&&!sending.isCancelled&&field(session,"nativeRequest")==null,
   "old worker finally cannot clear or cancel the new send Future")
  expect(ui.latest().phase==QuoteAiTaskPhase.SENDING&&QuoteAiFiles.cacheInfo(context).activeDirectories==0,
   "old worker releases only its obsolete directory while new send stays in progress")
 }finally{sendRelease.countDown();sender.hook=null}
 until("replacement send finishes after old worker finally"){ui.closed}
 expect(sender.sent==listOf("source-chat" to "取消旧句柄期间的人工发送")&&p.returned.count==0L,"new send survives the full retired worker exit and sends once")
 idle(runtime)
 expect(QuoteAiFiles.cacheInfo(context).activeDirectories==0&&ui.latest().phase==QuoteAiTaskPhase.SENT,"retired worker cleanup cannot clobber replacement send completion")
}}
private fun testTextAdoptionRejections(){
 for(mode in listOf("empty","whitespace","download","failed","image","cancel-first","adopt-then-cancel"))
  withNative("text-adoption-reject-$mode"){runtime,_,backend->
   activeRuntime=runtime
   val p=backend.plan(NativePlan(gated=true,ignoreInterrupt=true,error=if(mode=="failed")java.io.IOException("failure first")else null,
    result=if(mode=="image")nativeImage()else {_->QuoteAiResult("automatic final")}))
   val ui=panel(runtime,quote(title="#小微采用边界"));nativeEntered(p)
   p.emitText(when(mode){"empty"->"";"whitespace"->" \t\n";else->"当前正文"});Handler.drain()
   when(mode){
    "download"->{p.emit("下载小微生成图片");Handler.drain()}
    "failed"->{p.release.countDown();until("failure before adoption"){ui.latest().phase==QuoteAiTaskPhase.FAILED};idle(runtime)}
    "image"->{p.release.countDown();ready(runtime,ui)}
   }
   val before=ui.latest()
   if(mode=="cancel-first"){ui.actions.cancel();Handler.drain()}
   ui.actions.adoptCurrentText(before.revision,before.resultText);Handler.drain()
   if(mode=="adopt-then-cancel"){
    expect(ui.latest().phase==QuoteAiTaskPhase.READY,"adoption may win before explicit review dismissal")
    ui.actions.cancel();Handler.drain()
   }else if(mode!="cancel-first")expect(ui.latest()==before&&p.cancellations.get()==0,"$mode cannot adopt or stop pending work")
   if(mode in listOf("cancel-first","adopt-then-cancel")){
    ui.actions.send("forged",0);Handler.drain()
    expect(ui.closed&&ui.latest().phase==QuoteAiTaskPhase.CANCELLED&&p.cancellations.get()==1,"$mode remains an unsendable explicit cancellation")
   }
   expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"$mode has zero automatic chat sends")
   p.release.countDown();idle(runtime)
  }
}
private fun testTextAdoptionInvalidation(){
 for(mode in listOf("account","route","disabled","activity","closed"))withNative("text-adoption-invalid-$mode"){runtime,_,backend->
  activeRuntime=runtime
  val p=backend.plan(NativePlan(gated=true,ignoreInterrupt=true));val ui=panel(runtime,quote(title="#小微失效"));nativeEntered(p)
  p.emitText("旧会话正文");textWorking(ui,"旧会话正文","body before invalidation");val visible=ui.latest()
  when(mode){
   "account"->WeChatApis.accountApi.id="different"
   "route"->{QuoteAiSettings.xiaowei=false;runtime.onRoutingChanged()}
   "disabled"->QuoteAiSettings.enabled=false
   "activity"->WeChatApis.activityApi.value!!.isDestroyed=true
   "closed"->runtime.close()
  }
  ui.actions.adoptCurrentText(visible.revision,visible.resultText);Handler.drain()
  expect(ui.closed&&ui.latest().phase==QuoteAiTaskPhase.CANCELLED&&p.cancellations.get()==1,"$mode invalidation rejects adoption and revokes current task")
  if(mode=="account")WeChatApis.accountApi.id="account-a"
  if(mode=="route"){QuoteAiSettings.xiaowei=true;runtime.onRoutingChanged()}
  if(mode=="disabled")QuoteAiSettings.enabled=true
  val retired=ui.snapshots.size;ui.actions.adoptCurrentText(visible.revision,visible.resultText);p.emitText("late final",true);p.release.countDown()
  if(mode=="closed")until("closed adopted worker actually exits"){executor(runtime).isTerminated&&executor(runtime,"failures").isTerminated}else idle(runtime)
  Handler.drain()
  expect(ui.snapshots.size==retired&&sender.sent.isEmpty()&&images.sent.isEmpty()&&p.closes.get()==1,"$mode cannot revive after settings/account switch-back or late return")
 }
}
private fun testTextAdoptionOrdinaryModel(){withRuntime("text-adoption-model"){runtime,_->
 activeRuntime=runtime
 val p=plan(Plan(gated=true));val ui=panel(runtime);entered(p);val before=ui.latest()
 ui.actions.adoptCurrentText(before.revision,"forged model body");Handler.drain()
 expect(!before.nativeTextReview&&ui.latest()==before&&p.client!!.cancellations.get()==0,"ordinary model Actions cannot use native text adoption")
 p.release.countDown();ready(runtime,ui);val result=ui.latest()
 ui.actions.adoptCurrentText(result.revision,result.resultText);Handler.drain()
 expect(ui.latest()==result&&sender.sent.isEmpty(),"ordinary model result retains normal READY/manual send contract")
}}
fun main(args:Array<String>){
 root=File(args[0]).also{it.mkdirs()}
 testDefaultRequestCompatibility();testFullSnapshots();testStreamPresentation();testReplacementSnapshots();testLateStreamGates()
 testTextAdoptionState();testTextAdoptionWithoutFinal();testTextAdoptionLateErrors();testTextAdoptionAutoFinalFirst()
 testTextAdoptionSendBeforeWorkerExit();testTextAdoptionCancelFailure();testTextAdoptionCapturedFuture()
 testTextAdoptionRejections();testTextAdoptionInvalidation();testTextAdoptionOrdinaryModel()
 println("PASS xiaowei runtime streaming/lifecycle/explicit text adoption: $assertions assertions")
 counts.forEach{(name,count)->println("  $name: $count")}
 println("Boundary: real Runtime/TaskState/NativeBackend compiled and executed; deterministic request/Handler/Panel doubles; no host/JNI/network/Gradle execution")
}
'''


def main() -> None:
    native = NATIVE_TESTS.split("fun main(args:Array<String>){", 1)[0]
    # The derived suite owns its streaming adapter instrumentation below; strip
    # the base adapter's callback helper/override before injecting those blocks
    # so a shared NATIVE_TESTS fixture never declares either member twice.
    native = native.replace(
        ' fun emitText(value:String,ended:Boolean=false){checkNotNull(text){"native text callback not installed"}.invoke(value,ended)}\n',
        "",
    )
    native = native.replace(
        '''   override fun executeWithUpdates(input:QuoteAiInput,directory:File,onProgress:(String)->Unit,onText:(String,Boolean)->Unit):QuoteAiResult {
    p.text=onText;return execute(input,directory,onProgress)
   }
''',
        "",
    )
    native = native.replace(
        "@Volatile var progress:((String)->Unit)?=null",
        """@Volatile var progress:((String)->Unit)?=null
 @Volatile var textUpdate:((String,Boolean)->Unit)?=null
 val updateCalls=java.util.concurrent.atomic.AtomicInteger();val legacyCalls=java.util.concurrent.atomic.AtomicInteger()
 val presentations=java.util.concurrent.CopyOnWriteArrayList<Boolean>();val events=java.util.concurrent.CopyOnWriteArrayList<String>()
 fun emitText(value:String,ended:Boolean=false){textUpdate?.invoke(value,ended)}""",
    )
    native = native.replace(
        "override fun execute(input:QuoteAiInput,directory:File,onProgress:(String)->Unit):QuoteAiResult {",
        """override fun execute(input:QuoteAiInput,directory:File,onProgress:(String)->Unit):QuoteAiResult {
     p.legacyCalls.incrementAndGet();return run(input,directory,onProgress)
    }
    override fun executeWithUpdates(input:QuoteAiInput,directory:File,onProgress:(String)->Unit,onText:(String,Boolean)->Unit):QuoteAiResult {
     p.updateCalls.incrementAndGet();p.textUpdate=onText;return run(input,directory,onProgress)
    }
    override fun presentation(visible:Boolean){p.events+=\"presentation:$visible\";p.presentations+=visible}
    private fun run(input:QuoteAiInput,directory:File,onProgress:(String)->Unit):QuoteAiResult {""",
    )
    native = native.replace("override fun cancel(){p.cancellations.incrementAndGet();", 'override fun cancel(){p.events+="cancel";p.cancellations.incrementAndGet();')
    native = native.replace("override fun close(){p.closes.incrementAndGet()}", 'override fun close(){p.events+="close";p.closes.incrementAndGet()}')
    stubs = dict(STUBS)
    shared = stubs["Main.kt"].split("fun main(args:Array<String>){", 1)[0]
    stubs["Main.kt"] = shared + native + SCENARIOS
    run_runtime(stubs, extra_sources=[BASE / "QuoteAiPanelLogic.kt"])


if __name__ == "__main__":
    main()
