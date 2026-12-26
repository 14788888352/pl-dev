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
fun main(args:Array<String>){
 root=File(args[0]).also{it.mkdirs()}
 testDefaultRequestCompatibility();testFullSnapshots();testStreamPresentation();testReplacementSnapshots();testLateStreamGates()
 println("PASS xiaowei runtime streaming/lifecycle: $assertions assertions")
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
