"""Execute native quote command and local-review ownership without launching host UI.

The historical filename is retained for the existing CI entry. The removed native
half-screen handoff is checked as a negative control, never used as a backend.
No Gradle, native library, network, or Android/device execution.
"""
from __future__ import annotations

from pathlib import Path

from test_quote_ai_runtime import BASE, STUBS, main as run_runtime
from test_quote_ai_native_backend import NATIVE_TESTS


TESTS = r'''
private fun testDefaultStaysLocal(){
 withRuntime("native-local-default",takeover=true){runtime,context->
  QuoteAiSettings.rejectModelLoad=true;QuoteAiSettings.rejectKeywordRead=true
  val ignored=listOf(quote(title="普通引用回复"),quote(title="#豆包 问题"),quote(title="#小微"),quote(title="#小微 + "))
  ignored.forEach(runtime::onMessage);idle(runtime)
  expect(QuoteAiTaskPanel.shown.isEmpty(),"ordinary references and empty commands create no task")
  for(type in listOf(1,3,47)){
   val ui=panel(runtime,quote(title="#小微+解释这条引用",type=type))
   until("local unsupported state"){ui.latest().phase==QuoteAiTaskPhase.FAILED};idle(runtime)
   expect(!ui.closed&&ui.latest().description=="解释这条引用"&&ui.latest().error==QuoteAiNativeBackend.Unavailable.REASON,"default preserves the command and reports actual backend state inside review")
   expect(android.app.Decor.pendingFrames()==0&&Toast.shown.isEmpty(),"native quote schedules no original half-screen or handoff toast")
   ui.actions.send("invented result",0);idle(runtime)
   expect(sender.sent.isEmpty()&&images.sent.isEmpty(),"failed backend creates no sendable result")
   ui.actions.cancel();Handler.drain()
  }
  expect(context.cacheDir.listFiles().orEmpty().isEmpty()&&QuoteAiImageSource.prepared.isEmpty()&&QuoteAiEmojiSource.prepared.isEmpty(),"unsupported request checks backend before media and cache work")
  noExternal()
 }
}
private fun testCustomCommandReview(){
 withNative("custom-command-review"){runtime,_,backend->
  QuoteAiSettings.nativeKeyword="#问微"
  val count=QuoteAiTaskPanel.shown.size
  runtime.onMessage(quote(title="#小微+旧指令"));runtime.onMessage(quote(title="普通引用"));idle(runtime)
  expect(QuoteAiTaskPanel.shown.size==count&&backend.requests.isEmpty(),"only current native command claims an instruction")
  WeChatApis.messages.storeApi.original=original()
  val text=backend.plan();val ui=panel(runtime,quote(title="#问微总结这段文字"));ready(runtime,ui)
  expect(text.input==QuoteAiInput("总结这段文字","native original text")&&!ui.closed,"custom command strips its token and returns to existing text review")
  expect(sender.sent.isEmpty()&&images.sent.isEmpty()&&android.app.Decor.pendingFrames()==0,"READY has no chat or host UI side effect")
  ui.actions.send("人工确认后的文字",0);idle(runtime)
  expect(sender.sent.toList()==listOf("source-chat" to "人工确认后的文字"),"only user Send publishes the edited text")
  val image=backend.plan(NativePlan(result=nativeImage("custom-image.png")))
  val imageUi=panel(runtime,quote(title="#问微+把背景改成海边",type=3));ready(runtime,imageUi)
  expect(image.input?.question=="把背景改成海边"&&image.input?.imageFile?.isFile==true&&imageUi.latest().imageTask,"image command uses original source and existing image review")
  expect(images.sent.isEmpty(),"generated image waits for user review")
  imageUi.actions.send("",0);idle(runtime)
  expect(images.sent.single().second.endsWith("custom-image.png"),"only user Send publishes the reviewed image")
 }
}
fun main(args:Array<String>){
 root=File(args[0]).also{it.mkdirs()}
 testDefaultStaysLocal();testCustomCommandReview()
 println("PASS native command/local-review regression: $assertions assertions")
 println("Boundary: production Runtime/Trigger/TaskState with explicit test backend; real Xiaowei answer bridge remains unavailable; no native UI, network, device or Gradle")
}
'''


def main() -> None:
    stubs = dict(STUBS)
    shared = stubs["Main.kt"].split("fun main(args:Array<String>){", 1)[0]
    backend = NATIVE_TESTS.split("private fun testNativeTrigger(){", 1)[0]
    stubs["Main.kt"] = shared + backend + TESTS
    run_runtime(stubs)
    assert not (BASE / "QuoteAiXiaoweiHandoff80.kt").exists()
    feature = (BASE / "QuoteAiFeature.kt").read_text(encoding="utf-8")
    runtime = (BASE / "QuoteAiRuntime.kt").read_text(encoding="utf-8")
    for removed in ("nativeHandoff", "transferToNative", "QuoteAiXiaoweiHandoff80"):
        assert removed not in feature + runtime, removed
    print("PASS native UI handoff removed from production feature/runtime")


if __name__ == "__main__":
    main()
