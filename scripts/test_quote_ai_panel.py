"""Exercise quote-AI panel production logic/decoder and typecheck native UI with a real SDK.

No Gradle, dependency downloads or Android execution. The deterministic decoder test
uses BitmapFactory/Handler doubles; geometry, edit/send/generation/lifecycle policy
and extracted progress-binding blocks run from the exact production Kotlin. The
progress matrix records visibility/text commands, not native drawable frames.
Dialog/Canvas/ProgressBar/ValueAnimator signatures compile against the existing
Android platform JAR. No screenshot or device result is claimed.
"""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import runpy
import subprocess
import tempfile
import zipfile

_HELPERS = runpy.run_path(str(Path(__file__).with_name("test_quote_ai_sdk.py")))
REPO, ROOT = _HELPERS["REPO"], _HELPERS["ROOT"]
compiler_tools, sdk_path = _HELPERS["compiler_tools"], _HELPERS["sdk_path"]
BASE = ROOT / "hooks/items/quoteai"

RESULT = """package t.mma.hooks.items.quoteai
import java.io.File
data class QuoteAiResult(val text:String="",val images:List<File> = emptyList())
"""
LOG = """package t.mma.utils
object HLog {fun e(message:String,error:Throwable?=null){}}
"""

LOGIC_MAIN = r'''package t.mma.hooks.items.quoteai
import java.io.File
import kotlin.math.abs
fun main(args:Array<String>) {
 fun near(a:Float,b:Float){check(abs(a-b)<.001f){"$a != $b"}}
 val frame=QuoteAiCompareGeometry.Bounds(10f,20f,310f,220f)
 for(position in listOf(0f,.1f,.25f,.5f,.75f,.9f,1f)){
  val wipe=QuoteAiCompareGeometry.wipe(frame,position)
  near(wipe.dividerX,10f+300f*position)
  near(wipe.result.left,frame.left);near(wipe.result.right,wipe.dividerX)
  near(wipe.original.left,wipe.dividerX);near(wipe.original.right,frame.right)
  near(wipe.result.width+wipe.original.width,300f)
  near(QuoteAiCompareGeometry.positionAt(frame,wipe.dividerX),position)
 }
 near(QuoteAiCompareGeometry.wipe(frame,0f).result.width,0f)
 near(QuoteAiCompareGeometry.wipe(frame,0f).original.width,300f)
 near(QuoteAiCompareGeometry.wipe(frame,1f).result.width,300f)
 near(QuoteAiCompareGeometry.wipe(frame,1f).original.width,0f)
 near(QuoteAiCompareGeometry.wipe(frame,-5f).dividerX,10f)
 near(QuoteAiCompareGeometry.wipe(frame,5f).dividerX,310f)
 near(QuoteAiCompareGeometry.wipe(frame,Float.NaN).dividerX,160f)
 near(QuoteAiCompareGeometry.positionAt(frame,-100f),0f)
 near(QuoteAiCompareGeometry.positionAt(frame,1000f),1f)
 val landscape=QuoteAiCompareGeometry.fitCenter(400,200,frame)
 near(landscape.left,10f);near(landscape.right,310f);near(landscape.top,45f);near(landscape.bottom,195f)
 val portrait=QuoteAiCompareGeometry.fitCenter(100,400,frame)
 near(portrait.left,135f);near(portrait.right,185f);near(portrait.top,20f);near(portrait.bottom,220f)
 near(QuoteAiCompareGeometry.fitCenter(0,100,frame).width,0f)
 for(size in listOf(12 to 12,1200 to 1200,6000 to 4000,100000 to 90000,Int.MAX_VALUE to Int.MAX_VALUE)){
  val sample=QuoteAiCompareGeometry.sampleSize(size.first,size.second)
  check(sample>0 && sample and (sample-1)==0)
  check(size.first.toLong()/sample<=1440 && size.second.toLong()/sample<=1440)
  check((size.first.toLong()/sample).coerceAtLeast(1)*(size.second.toLong()/sample).coerceAtLeast(1)<=1_500_000L)
 }
 val motion=QuoteAiCompareMotion()
 motion.update(true,false);check(!motion.shouldAnimate)
 motion.attach();check(motion.shouldAnimate)
 motion.move(.9f);motion.update(false,true);near(motion.position,.5f);check(!motion.shouldAnimate)
 motion.move(.7f);motion.update(false,false);near(motion.position,.7f)
 motion.update(true,false);check(motion.shouldAnimate)
 motion.detach();check(!motion.shouldAnimate)
 motion.attach();check(motion.shouldAnimate)
 motion.release();motion.attach();motion.update(true,false);check(!motion.shouldAnimate && !motion.busy)

 val base=QuoteAiTaskSnapshot("task",description="引用问题")
 val text=QuoteAiPanelState(base)
 check(text.busy && !text.canSend(false))
 for(phase in QuoteAiTaskPhase.entries.filter{it!=QuoteAiTaskPhase.READY}){
  val panel=QuoteAiPanelState(base.copy(phase=phase,resultText="result"))
  check(!panel.canSend(true)){"send gate $phase"}
 }
 check(text.accept(base.copy(phase=QuoteAiTaskPhase.READY,resultText="AI 原文")))
 check(text.draft=="AI 原文" && text.canSend(false))
 text.edit("用户修改")
 check(text.accept(base.copy(phase=QuoteAiTaskPhase.READY,resultText="AI 后续回调",progressText="完成")))
 check(text.draft=="用户修改")
 text.edit(" ");check(!text.canSend(false));text.edit("发送内容")
 check(text.beginSend(false) && !text.beginSend(false))
 check(text.dismissShouldCancel() && !text.dismissShouldCancel())
 check(!text.accept(base.copy(revision=2)))
 val sent=QuoteAiPanelState(base.copy(phase=QuoteAiTaskPhase.SENT));check(!sent.dismissShouldCancel())
 val cancelled=QuoteAiPanelState(base.copy(phase=QuoteAiTaskPhase.CANCELLED));check(!cancelled.dismissShouldCancel())
 val newRevision=QuoteAiPanelState(base.copy(revision=2,phase=QuoteAiTaskPhase.READY,resultText="rev2"))
 newRevision.edit("saved")
 check(!newRevision.accept(base.copy(revision=1,resultText="stale")) && newRevision.draft=="saved")
 check(!newRevision.accept(base.copy(id="another",revision=10)))
 check(newRevision.accept(base.copy(revision=3,resultText="rev3")) && newRevision.draft=="rev3" && !newRevision.edited)

 val directory=File(args[0]).apply{mkdirs()}
 val old=File(directory,"original").apply{writeText("original")}
 val first=File(directory,"first").apply{writeText("new1")}
 val second=File(directory,"second").apply{writeText("new2")}
 val image=QuoteAiPanelState(base.copy(imageTask=true,phase=QuoteAiTaskPhase.READY,
  originalImage=old,resultImages=listOf(first,second)))
 check(!image.promptExpanded && image.canDescribeNewImage)
 check(image.originalImage==old && image.selectedImage==first && image.canSend(first.isFile) && image.canSave(true))
 check(!image.canSend(false) && !image.canSave(false) && !image.canGenerate("入口未展开"))
 for(phase in QuoteAiTaskPhase.entries.filter{it!=QuoteAiTaskPhase.READY}){
  val unavailable=QuoteAiPanelState(image.snapshot.copy(phase=phase))
  check(!unavailable.canDescribeNewImage && !unavailable.expandPrompt() && !unavailable.canSave(true)){"image gate $phase"}
 }
 val pure=QuoteAiPanelState(image.snapshot.copy(originalImage=null,generationMode=true))
 check(pure.canSave(true) && !pure.canDescribeNewImage && !pure.expandPrompt() && !pure.beginGeneration("纯生图"))
 val originalOnly=QuoteAiPanelState(image.snapshot.copy(resultImages=emptyList()))
 check(!originalOnly.canDescribeNewImage && !originalOnly.expandPrompt() && !originalOnly.canSave(true))
 check(!text.canDescribeNewImage && !text.expandPrompt() && !text.canSave(true))
 check(image.select(1) && image.selectedImage==second && image.selectedIndex==1 && image.canSave(true))
 check(!image.select(-1) && !image.select(2) && !image.select(1))
 check(image.expandPrompt() && image.promptExpanded && image.previewCleared && !image.canDescribeNewImage && !image.expandPrompt())
 check(!image.generationRequested && image.originalImage==old && image.selectedImage==null && !image.canSend(true) && !image.canSave(true))
 check(!image.beginGeneration(" "))
 check(image.beginGeneration("画一只猫") && !image.beginGeneration("重复"))
 check(image.busy && image.resultImages.isEmpty())
 // Old same-revision progress/completion must not restore a cleared result or hide the prompt.
 check(image.accept(base.copy(imageTask=true,phase=QuoteAiTaskPhase.READY,originalImage=old,resultImages=listOf(first))))
 check(image.promptExpanded && image.previewCleared && image.originalImage==old && image.resultImages.isEmpty() && !image.canSend(true) && !image.canSave(true))
 check(image.accept(base.copy(revision=1,imageTask=true,originalImage=old)))
 check(!image.previewCleared && !image.generationRequested && image.originalImage==old && image.resultImages.isEmpty())
 check(image.promptExpanded && !image.canGenerate("执行中重复") && !image.beginGeneration("执行中重复"))
 check(image.accept(image.snapshot.copy(phase=QuoteAiTaskPhase.READY,resultImages=listOf(second))))
 check(!image.promptExpanded && image.canDescribeNewImage && image.originalImage==old && image.selectedImage==second && image.canSend(second.isFile) && image.canSave(true))
 check(image.beginSend(true) && !image.beginSend(true) && !image.expandPrompt() && !image.canSave(true))
 check(image.accept(image.snapshot.copy(phase=QuoteAiTaskPhase.SENDING)))
 check(image.dismissShouldCancel() && !image.dismissShouldCancel())
 val retry=QuoteAiPanelState(base.copy(phase=QuoteAiTaskPhase.READY,resultText="edited"))
 retry.edit("保留");check(retry.beginSend(false))
 check(retry.accept(retry.snapshot.copy(phase=QuoteAiTaskPhase.FAILED)))
 check(retry.draft=="保留" && !retry.sendRequested)
 // Failed startup/network retries keep the input and original; successful new revision restores the entry.
 val generationRetry=QuoteAiPanelState(base.copy(imageTask=true,phase=QuoteAiTaskPhase.READY,originalImage=old,resultImages=listOf(first)))
 check(!generationRetry.promptExpanded && generationRetry.expandPrompt())
 check(generationRetry.beginGeneration("初次描述"))
 generationRetry.generationRejected()
 check(generationRetry.promptExpanded && !generationRetry.generationRequested && generationRetry.beginGeneration("启动失败重试"))
 check(generationRetry.accept(base.copy(revision=2,imageTask=true,originalImage=old)))
 check(generationRetry.promptExpanded && !generationRetry.generationRequested && !generationRetry.canDescribeNewImage)
 check(generationRetry.accept(generationRetry.snapshot.copy(phase=QuoteAiTaskPhase.FAILED,error="网络失败")))
 check(generationRetry.promptExpanded && generationRetry.originalImage==old && generationRetry.beginGeneration("网络失败重试"))
 check(generationRetry.accept(base.copy(revision=3,imageTask=true,originalImage=old,phase=QuoteAiTaskPhase.READY,resultImages=listOf(second))))
 check(!generationRetry.promptExpanded && generationRetry.canDescribeNewImage && generationRetry.selectedImage==second && generationRetry.canSend(true) && generationRetry.canSave(true))
 check(!generationRetry.accept(base.copy(revision=2,imageTask=true,phase=QuoteAiTaskPhase.FAILED)) && generationRetry.canDescribeNewImage)
 check(generationRetry.expandPrompt() && generationRetry.originalImage==old && generationRetry.selectedImage==null)
 check(generationRetry.beginGeneration("第二次成功重绘"))
 check(generationRetry.accept(base.copy(revision=4,imageTask=true,originalImage=old)))
 check(generationRetry.promptExpanded && !generationRetry.canGenerate("重复启动"))
 check(generationRetry.accept(generationRetry.snapshot.copy(phase=QuoteAiTaskPhase.READY,resultImages=listOf(first))))
 check(!generationRetry.promptExpanded && generationRetry.canDescribeNewImage && generationRetry.originalImage==old && generationRetry.selectedImage==first)
 check(generationRetry.expandPrompt() && generationRetry.dismissShouldCancel() && !generationRetry.beginGeneration("已关闭"))
  // Native starts as text. Only downloaded result files may promote this exact review to image mode.
  val nativeTask=QuoteAiTaskState(base.copy(id="native-modality",description="把背景改成蓝色"))
  val native=QuoteAiPanelState(nativeTask.snapshot())
  check(!native.snapshot.imageTask && nativeTask.progress(0,"连接微信小微",old))
  check(native.accept(nativeTask.snapshot()) && native.originalImage==old && !native.canSave(true))
  val markdown="已处理\n![新图](https://fixture.invalid/result.png)"
  check(nativeTask.textSnapshot(0,markdown,true) && native.accept(nativeTask.snapshot()))
  check(!native.snapshot.imageTask && native.draft==markdown && native.busy && !native.canSend(true) && !native.canSave(true))
  check(nativeTask.complete(0,QuoteAiResult("已处理",listOf(first,second))) && native.accept(nativeTask.snapshot()))
  check(native.snapshot.id=="native-modality" && native.snapshot.revision==0L && native.snapshot.imageTask && !native.snapshot.generationMode)
  check(native.originalImage==old && native.selectedImage==first && !native.sendRequested && native.canDescribeNewImage)
  check(native.canSend(true) && native.canSave(true) && !native.canSend(false) && !native.canSave(false))
  val nativeReady=nativeTask.snapshot()
  check(!nativeTask.textSnapshot(0,"迟到文字",true) && nativeTask.snapshot()==nativeReady)
  check(native.select(1) && native.selectedImage==second && native.canSave(true))
  check(native.expandPrompt() && native.originalImage==old && native.selectedImage==null && !native.canSend(true) && !native.canSave(true))
  check(native.accept(nativeReady) && native.promptExpanded && native.resultImages.isEmpty())
  check(native.beginGeneration("再次描述") && nativeTask.regenerate("再次描述")==1L && native.accept(nativeTask.snapshot()))
  check(native.originalImage==old && native.promptExpanded && native.busy && !native.snapshot.generationMode)
  check(!native.accept(nativeReady) && !nativeTask.complete(0,QuoteAiResult(images=listOf(second))))
  check(nativeTask.complete(1,QuoteAiResult(images=listOf(second))) && native.accept(nativeTask.snapshot()))
  check(!native.promptExpanded && native.originalImage==old && native.selectedImage==second && native.canSend(true) && native.canSave(true))
  check(nativeTask.cancel() && native.accept(nativeTask.snapshot()))
  check(!native.canSend(true) && !native.canSave(true) && !native.canDescribeNewImage)
  check(!nativeTask.textSnapshot(1,markdown,true) && !nativeTask.complete(1,QuoteAiResult(images=listOf(first))))
  check(!native.accept(nativeReady) && !native.dismissShouldCancel())
  check(!native.accept(nativeReady.copy(revision=3)) && native.selectedImage==second && !native.beginSend(true))
  // A quoted image alone is not an edit result: plain recognition stays editable text.
  val recognitionTask=QuoteAiTaskState(base.copy(id="native-recognition",originalImage=old))
  val recognition=QuoteAiPanelState(recognitionTask.snapshot())
  check(recognitionTask.textSnapshot(0,"这是一只猫",true) && recognition.accept(recognitionTask.snapshot()) && !recognition.canSend(false))
  check(recognitionTask.complete(0,QuoteAiResult("这是一只猫")) && recognition.accept(recognitionTask.snapshot()))
  check(!recognition.snapshot.imageTask && recognition.originalImage==old && recognition.selectedImage==null)
  check(recognition.canSend(false) && !recognition.canSave(true) && !recognition.canDescribeNewImage && !recognition.expandPrompt())
  recognition.edit("人工确认后的识图文字");check(recognition.draft=="人工确认后的识图文字" && recognition.beginSend(false))
  println("PASS panel production logic: wipe/fit/sample/motion; READY/send-once; save gates and selection; quoted-result-only prompt; original retained after clear/retries; stale completion isolation; native text-to-image promotion and text-only recognition; busy generation gate; prompt folds after fresh completion; dismiss-once")
}
'''

PANEL_HINT_MAIN = r'''package t.mma.hooks.items.quoteai
import java.io.File
fun main(args:Array<String>){
 var checks=0
 fun expect(value:Boolean,label:String){check(value){label};checks++}
 val directory=File(args[0]).apply{mkdirs()}
 val source=File(directory,"source").apply{writeText("source fixture")}
 val result=File(directory,"result").apply{writeText("result fixture")}
 for(quality in listOf("源图：高清原图 · 2048×1536 · 1234KB","源图：完整接收图 · 1280×960 · 456KB")){
  val task=QuoteAiTaskState(QuoteAiTaskSnapshot("quality",description="描述",imageTask=true))
  expect(task.progress(0,quality),"source metadata accepted")
  expect(!QuoteAiTaskPanel.sourceImageHint(task.snapshot(),false,false,true).contains(quality),"source-less placeholder never advertises quality")
  for(progress in listOf("连接模型","模型处理中")){
   expect(task.progress(0,progress,source),"$progress accepted")
   val hint=QuoteAiTaskPanel.sourceImageHint(task.snapshot(),false,false,true)
   expect(hint.endsWith("\n$quality")&&hint.startsWith("引用图片预览"),"source quality persists below working preview: $hint")
  }
  expect(task.complete(0,QuoteAiResult(images=listOf(result))),"source quality READY")
  val ready=QuoteAiTaskPanel.sourceImageHint(task.snapshot(),true,false,false)
  expect(ready=="左拖看引用图 · 右拖看新图\n$quality","READY comparison retains precise source quality")
  val prompt=QuoteAiTaskPanel.sourceImageHint(task.snapshot(),false,true,false)
  expect(prompt=="引用图片 · 填写描述后点击生图\n$quality","expanded prompt keeps source diagnostics")
  expect(task.regenerate("重绘")==1L,"new revision admitted")
  expect(!task.progress(0,"源图：obsolete"),"old revision quality rejected")
  expect(task.progress(1,"模型处理中"),"retry working admitted")
  expect(QuoteAiTaskPanel.sourceImageHint(task.snapshot(),false,true,true).endsWith("\n$quality"),"retry working keeps quality")
  expect(task.fail(1,"网络失败"),"retry failure admitted")
  expect(QuoteAiTaskPanel.sourceImageHint(task.snapshot(),false,true,false).endsWith("\n$quality"),"retry failure keeps quality")
  expect(task.regenerate("再次重试")==2L&&task.complete(2,QuoteAiResult(images=listOf(result))),"retry READY")
  expect(QuoteAiTaskPanel.sourceImageHint(task.snapshot(),true,false,false).endsWith("\n$quality"),"retry READY keeps quality")
 }
 val neutral=QuoteAiTaskSnapshot("neutral",description="legacy",imageTask=true,originalImage=source)
 expect(QuoteAiTaskPanel.sourceImageHint(neutral,false,false,true)=="引用图片预览 · 等待新图","unknown legacy source uses neutral wording")
 expect(QuoteAiTaskPanel.sourceImageHint(neutral.copy(originalImage=null,sourceInfo="源图：stale"),true,false,false)=="新图预览","text generation without source hides stale diagnostics")
 println("PASS panel source-quality binding: $checks assertions; HD/normal diagnostics in connecting/working/READY/expanded prompt/retry; stale revision isolation; neutral source fallback; real-SDK-compiled production formatter")
}
'''

PROGRESS_MAIN = r'''package t.mma.hooks.items.quoteai
import java.io.File
private object View {const val VISIBLE=0;const val INVISIBLE=4;const val GONE=8}
private class TextDouble {var text=""}
private class IndicatorDouble {var visibility=View.GONE}
private class ProgressHarness(initial:QuoteAiTaskSnapshot) {
 val state=QuoteAiPanelState(initial)
 private val review=state // These scenarios bind the result surface, not the no-task draft.
 private val progress=TextDouble()
 private val busyIndicator=IndicatorDouble()
 private var ownerStarted=true
 private var disposed=false
 val text get()=progress.text
 val visibility get()=busyIndicator.visibility
 fun bind(){bindProgress()}
 fun owner(started:Boolean){setOwnerStarted(started)}
 fun dispose(){disposed=true;updateBusyIndicator()}
 /*PRODUCTION_PROGRESS_METHODS*/
 companion object {
 /*PRODUCTION_PHASE_TEXT*/
 }
}
fun main(args:Array<String>){
 var checks=0
 fun expect(value:Boolean,label:String){check(value){label};checks++}
 val directory=File(args[0]).apply{mkdirs()}
 val original=File(directory,"original").apply{writeText("quoted source")}
 val result=File(directory,"result").apply{writeText("new image")}
 val base=QuoteAiTaskSnapshot("progress",description="问题")
 val modes=listOf("text" to base,"image recognition" to base.copy(originalImage=original),
  "image edit" to base.copy(imageTask=true,originalImage=original),
  "image generation" to base.copy(imageTask=true,generationMode=true))
 val busyPhases=setOf(QuoteAiTaskPhase.PREPARING,QuoteAiTaskPhase.CONNECTING,
  QuoteAiTaskPhase.WORKING,QuoteAiTaskPhase.DOWNLOADING,QuoteAiTaskPhase.SENDING)
 val fallbacks=mapOf(QuoteAiTaskPhase.PREPARING to "准备中",QuoteAiTaskPhase.CONNECTING to "正在连接 AI",
  QuoteAiTaskPhase.WORKING to "处理中",QuoteAiTaskPhase.DOWNLOADING to "正在下载结果",
  QuoteAiTaskPhase.READY to "已完成，可编辑或发送",QuoteAiTaskPhase.SENDING to "正在发送",
  QuoteAiTaskPhase.FAILED to "任务失败",QuoteAiTaskPhase.CANCELLED to "已取消",QuoteAiTaskPhase.SENT to "已发送")
 for((mode,snapshot) in modes)for(phase in QuoteAiTaskPhase.entries){
  val busy=phase in busyPhases
  val label="$mode/$phase"
  val actualText="实际阶段 · $label"
  val ui=ProgressHarness(snapshot.copy(phase=phase,progressText=actualText))
  ui.bind()
  expect(ui.text==actualText,"snapshot progress preserved: $label")
  expect(ui.visibility==if(busy)View.VISIBLE else View.GONE,"foreground visibility: $label")
  ui.owner(false)
  expect(ui.visibility==if(busy)View.INVISIBLE else View.GONE,"stopped owner pauses slot: $label")
  expect(ui.text==actualText,"background retains actual stage: $label")
  ui.bind()
  expect(ui.visibility==if(busy)View.INVISIBLE else View.GONE,"background progress cannot restart indicator: $label")
  ui.owner(true)
  expect(ui.visibility==if(busy)View.VISIBLE else View.GONE,"started owner restores current phase: $label")
  ui.dispose();expect(ui.visibility==View.GONE,"dispose hides even busy indicator: $label")
  ui.owner(true);ui.bind();expect(ui.visibility==View.GONE,"late bind/start cannot revive disposed indicator: $label")
  val fallback=ProgressHarness(snapshot.copy(phase=phase,progressText=""));fallback.bind()
  expect(fallback.text==fallbacks[phase],"blank progress uses real phase: $label")
 }
 val send=ProgressHarness(base.copy(phase=QuoteAiTaskPhase.READY,resultText="edited",progressText="确认后发送"))
 send.bind();expect(send.visibility==View.GONE,"READY has no waiting animation")
 expect(send.state.beginSend(false),"optimistic send admitted");send.bind()
 expect(send.visibility==View.VISIBLE&&send.text=="确认后发送","send click animates before runtime SENDING without invented progress")
 send.owner(false);expect(send.visibility==View.INVISIBLE,"optimistic send pauses in background")
 send.owner(true);expect(send.visibility==View.VISIBLE,"optimistic send resumes")
 send.state.sendRejected();send.bind();expect(send.visibility==View.GONE,"rejected send stops animation")
 val ui=ProgressHarness(base.copy(imageTask=true,phase=QuoteAiTaskPhase.READY,originalImage=original,
  resultImages=listOf(result),progressText="任务完成，可确认后发送"))
 expect(ui.state.expandPrompt(),"expand re-draw description");ui.bind()
 expect(ui.text=="填写描述后点击生图"&&ui.visibility==View.GONE,"expanded prompt is idle")
 expect(ui.state.beginGeneration("重绘"),"generation admitted");ui.bind()
 expect(ui.text=="准备生成新图"&&ui.visibility==View.VISIBLE,"generation click immediately animates")
 ui.state.generationRejected();ui.bind();expect(ui.visibility==View.GONE,"generation startup failure stops waiting")
 expect(ui.state.beginGeneration("重试"),"generation retry admitted")
 expect(ui.state.accept(ui.state.snapshot.copy(revision=1,phase=QuoteAiTaskPhase.CONNECTING,
  resultImages=emptyList(),progressText="连接模型")),"new generation revision accepted");ui.bind()
 expect(ui.text=="连接模型"&&ui.visibility==View.VISIBLE,"new revision uses runtime progress")
 expect(!ui.state.accept(base.copy(revision=0,phase=QuoteAiTaskPhase.FAILED)),"old revision ignored");ui.bind()
 expect(ui.text=="连接模型"&&ui.visibility==View.VISIBLE,"old failure cannot stop current indicator")
 ui.owner(false)
 expect(ui.state.accept(ui.state.snapshot.copy(phase=QuoteAiTaskPhase.READY,resultImages=listOf(result),
  progressText="任务完成，可确认后发送")),"completion accepted while backgrounded");ui.bind()
 expect(ui.visibility==View.GONE,"background completion clears waiting slot")
 ui.owner(true);expect(ui.visibility==View.GONE,"return to completed task stays idle")
 println("PASS extracted production progress binding: $checks assertions; 4 task modes x all 9 phases; snapshot text/fallback; busy visibility; owner stop/start; dispose guard; optimistic send; redraw/retry; stale revision and background completion")
 println("Boundary: text/visibility commands executed verbatim with minimal doubles; native ProgressBar attach/detach/window animation frames require Android runtime, not simulated here")
}
'''


def progress_harness() -> str:
    panel = (BASE / "QuoteAiTaskPanel.kt").read_text(encoding="utf-8")
    methods = panel[panel.index("    private fun bindProgress()"):panel.index("    private fun updateSendButton()")]
    phase = panel[panel.index("        private fun phaseText("):panel.rindex("\n    }\n}")]
    assert "updateBusyIndicator()" in methods and "ownerStarted" in methods and "disposed" in methods
    return PROGRESS_MAIN.replace(" /*PRODUCTION_PROGRESS_METHODS*/", methods).replace(" /*PRODUCTION_PHASE_TEXT*/", phase)


TEXT_REVIEW_MAIN = r'''package t.mma.hooks.items.quoteai
import java.io.File
private object View {const val VISIBLE=0;const val GONE=8}
private class ButtonDouble {
 var visibility=View.GONE
 private var listener:(()->Unit)?=null
 fun setOnClickListener(value:(()->Unit)?){listener=value}
 fun click(){listener?.invoke()}
 val hasListener get()=listener!=null
}
private class ErrorDouble {var text="";var visibility=View.GONE}
private class ActionsDouble {
 val adoptions=mutableListOf<Pair<Long,String>>()
 var error:Exception?=null
 fun adoptCurrentText(revision:Long,text:String){error?.let{throw it};adoptions+=revision to text}
}
private class TextReviewHarness(initial:QuoteAiTaskSnapshot) {
 val state=QuoteAiPanelState(initial)
 val actions=ActionsDouble()
 private val review=state
 private val adoptTextButton=ButtonDouble()
 private val errorText=ErrorDouble()
 private var disposed=false
 val reports=mutableListOf<String>()
 private fun report(label:String,error:Exception){reports+=label}
 init {
 /*PRODUCTION_ADOPT_LISTENER*/
 }
 fun bind(){
 /*PRODUCTION_ADOPT_VISIBILITY*/
 }
 fun dispose(){disposed=true;state.dismissShouldCancel()
 /*PRODUCTION_ADOPT_DISPOSE*/
 }
 fun click(){adoptTextButton.click()}
 val visible get()=adoptTextButton.visibility==View.VISIBLE
 val listenerInstalled get()=adoptTextButton.hasListener
 val error get()=errorText.text
}
fun main(args:Array<String>){
 var checks=0
 fun expect(value:Boolean,label:String){check(value){label};checks++}
 val original=File(args[0],"source");val image=File(args[0],"result")
 val base=QuoteAiTaskSnapshot("review",revision=4,description="question",resultText=" 当前正文\n第二段 ",
  phase=QuoteAiTaskPhase.WORKING,nativeTextReview=true,originalImage=original)
 expect(!base.copy(nativeTextReview=false).nativeTextReview,"ordinary callers retain disabled capability")
 for(capability in listOf(false,true))for(phase in QuoteAiTaskPhase.entries)for(text in listOf(""," \t\n",base.resultText))
  for(imageTask in listOf(false,true))for(hasImage in listOf(false,true)){
   val snapshot=base.copy(nativeTextReview=capability,phase=phase,resultText=text,imageTask=imageTask,
    resultImages=if(hasImage)listOf(image)else emptyList())
   val ui=TextReviewHarness(snapshot)
   val expected=capability&&phase==QuoteAiTaskPhase.WORKING&&text.isNotBlank()&&!imageTask&&!hasImage
   val label="$capability/$phase/${text.length}/$imageTask/$hasImage"
   expect(ui.state.canAdoptCurrentText()==expected,"policy matrix $label")
   ui.bind();expect(ui.visible==expected,"production visibility binding $label")
   ui.state.edit("locally forged draft")
   ui.click()
   expect(ui.actions.adoptions==if(expected)listOf(snapshot.revision to snapshot.resultText)else emptyList(),
    "production click uses exact visible snapshot rather than edited draft: $label")
   if(expected)expect(ui.state.busy&&!ui.state.canSend(false),"adoption click alone never invents READY/send admission")
   ui.dispose();expect(!ui.listenerInstalled&&!ui.state.canAdoptCurrentText(),"dispose unbinds adoption listener and closes policy")
   val before=ui.actions.adoptions.toList();ui.click();expect(ui.actions.adoptions==before,"disposed click is inert")
  }
 val adopted=QuoteAiTaskState(base)
 val panel=TextReviewHarness(base);panel.bind();expect(panel.visible,"native WORKING body offers adoption")
 expect(adopted.adoptCurrentText(4,base.resultText)&&panel.state.accept(adopted.snapshot()),"new adoption revision reaches the panel")
 panel.bind();panel.click()
 expect(!panel.visible&&!panel.state.busy&&panel.state.canSend(false)&&panel.state.draft==base.resultText&&panel.actions.adoptions.isEmpty(),
  "adopted READY stops busy state and enables only normal editing/send")
 expect(!panel.state.accept(base)&&panel.state.snapshot==adopted.snapshot(),"late old revision cannot restore adoption button")
 panel.state.edit("人工编辑");expect(panel.state.beginSend(false)&&!panel.state.canAdoptCurrentText(),"manual send remains separate and one-shot")
 val requested=TextReviewHarness(base.copy(phase=QuoteAiTaskPhase.READY))
 expect(requested.state.beginSend(false)&&requested.state.accept(base),"send-requested race setup")
 requested.bind();requested.click();expect(!requested.visible&&requested.actions.adoptions.isEmpty(),"pending send hides and blocks adoption even with a WORKING snapshot")
 val generation=TextReviewHarness(base.copy(phase=QuoteAiTaskPhase.READY,imageTask=true,resultImages=listOf(image)))
 expect(generation.state.expandPrompt()&&generation.state.beginGeneration("重绘")&&generation.state.accept(base),"generation-requested race setup")
 generation.bind();generation.click();expect(!generation.visible&&generation.actions.adoptions.isEmpty(),"pending generation blocks adoption even before revision render")
 val error=TextReviewHarness(base);error.actions.error=IllegalStateException("adoption action failed");error.click()
 expect(error.error=="采用未完成，请重试"&&error.reports==listOf("采用当前文字")&&error.state.canAdoptCurrentText(),"action failure is shown locally and remains retryable")
 error.actions.error=null;error.click();expect(error.actions.adoptions==listOf(4L to base.resultText),"failed action may be retried explicitly")
 println("PASS extracted production native text-review binding: $checks assertions; capability/phase/blank/image matrix; exact visible snapshot; no optimistic READY; adopted idle/edit/send; pending-send/generation; dispose listener; action failure/retry")
 println("Boundary: click/visibility/disposal statements execute verbatim using deterministic controls; real Android UI is separately SDK-compiled, with no device/JNI/network/Gradle run")
}
'''


def text_review_harness() -> str:
    panel = (BASE / "QuoteAiTaskPanel.kt").read_text(encoding="utf-8")
    listener = panel[panel.index("        adoptTextButton.setOnClickListener {"):panel.index("        content.addView(saveButton")]
    visibility = next(line for line in panel.splitlines() if "adoptTextButton.visibility =" in line)
    disposal = next(line for line in panel.splitlines() if "adoptTextButton.setOnClickListener(null)" in line)
    assert "actions.adoptCurrentText(visible.revision, visible.resultText)" in listener
    assert "!disposed && state.canAdoptCurrentText()" in listener
    return (TEXT_REVIEW_MAIN.replace(" /*PRODUCTION_ADOPT_LISTENER*/", listener)
            .replace(" /*PRODUCTION_ADOPT_VISIBILITY*/", visibility)
            .replace(" /*PRODUCTION_ADOPT_DISPOSE*/", disposal))


DECODER_STUBS = {
    "Bitmap.kt": r'''package android.graphics
class Bitmap(val tag:String) {
 enum class Config {ARGB_8888}
 @Volatile var isRecycled=false
 fun recycle(){isRecycled=true}
}
''',
    "BitmapFactory.kt": r'''package android.graphics
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
object BitmapFactory {
 class Options {var inJustDecodeBounds=false;var outWidth=0;var outHeight=0;var inSampleSize=1;var inPreferredConfig:Bitmap.Config?=null}
 val images=CopyOnWriteArrayList<Bitmap>()
 val samples=CopyOnWriteArrayList<Int>()
 @Volatile var pause=false
 @Volatile var entered=CountDownLatch(1)
 @Volatile var release=CountDownLatch(1)
 fun decodeFile(path:String,options:Options):Bitmap? {
  if(options.inJustDecodeBounds){options.outWidth=6000;options.outHeight=4000;return null}
  check(options.inPreferredConfig==Bitmap.Config.ARGB_8888)
  samples.add(options.inSampleSize)
  if(pause){entered.countDown();while(release.count>0){try{release.await()}catch(_:InterruptedException){}}}
  return Bitmap(path).also{images.add(it)}
 }
}
''',
    "Looper.kt": """package android.os
class Looper {companion object {fun getMainLooper()=Looper()}}
""",
    "Handler.kt": r'''package android.os
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
class Handler(looper:Looper) {
 fun post(runnable:Runnable):Boolean {queue.put(runnable);return true}
 fun removeCallbacksAndMessages(token:Any?){queue.clear()}
 companion object {
  val queue=LinkedBlockingQueue<Runnable>()
  fun take(){checkNotNull(queue.poll(5,TimeUnit.SECONDS)){"missing posted callback"}.run()}
 }
}
''',
}

DECODER_MAIN = r'''package t.mma.hooks.items.quoteai
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
fun main(args:Array<String>){
 val file=File(args[0],"decode.jpg").apply{parentFile.mkdirs();writeText("fixture")}
 val delivered=mutableListOf<Pair<Boolean,Bitmap?>>()
 val loader=QuoteAiPanelBitmaps{original,bitmap->delivered.add(original to bitmap)}
 loader.load(0,file,null);Handler.take()
 check(delivered.last().first && delivered.last().second!=null)
 check(BitmapFactory.samples.single()==8)
 val original=delivered.last().second!!
 // The fake comparison view assumes ownership after delivery.
 original.recycle()
 val count=delivered.size
 loader.load(0,file,null);check(delivered.size==count)
 loader.load(1,file,null)
 // Decoding completes and posts, then a later revision replaces the slot before delivery.
 val stale=checkNotNull(Handler.queue.poll(5,TimeUnit.SECONDS))
 loader.load(2,file,null)
 stale.run();check(BitmapFactory.images[1].isRecycled)
 Handler.take();check(delivered.last().second!=null && !delivered.last().second!!.isRecycled)
 delivered.last().second!!.recycle()
 loader.load(2,null,null);check(delivered.last().second==null)
 loader.load(3,null,file)
 val pending=checkNotNull(Handler.queue.poll(5,TimeUnit.SECONDS))
 val bitmap=BitmapFactory.images.last();check(!bitmap.isRecycled)
 loader.close();check(bitmap.isRecycled)
 pending.run();check(bitmap.isRecycled)
 val afterClose=delivered.size
 loader.load(4,file,file);check(delivered.size==afterClose)
 loader.close()
 // A real panel expansion keeps the already delivered original even when its decode key is unchanged.
 var shownOriginal:Bitmap?=null
 var shownResult:Bitmap?=null
 val retained=QuoteAiPanelBitmaps{isOriginal,image->
  if(isOriginal){if(shownOriginal!==image)shownOriginal?.recycle();shownOriginal=image}
  else {if(shownResult!==image)shownResult?.recycle();shownResult=image}
 }
 val resultFile=File(args[0],"generated.png").apply{writeText("full generated image")}
 val native=QuoteAiTaskState(QuoteAiTaskSnapshot("retained",description="quoted"))
 val panel=QuoteAiPanelState(native.snapshot())
 check(native.progress(0,"连接微信小微",file) && panel.accept(native.snapshot()) && !panel.snapshot.imageTask)
 check(native.textSnapshot(0,"![新图](https://fixture.invalid/result.png)",true) && panel.accept(native.snapshot()))
 check(native.complete(0,QuoteAiResult(images=listOf(resultFile))) && panel.accept(native.snapshot()) && panel.snapshot.imageTask)
 retained.load(panel.snapshot.revision,panel.originalImage,panel.selectedImage);Handler.take();Handler.take()
 val retainedOriginal=checkNotNull(shownOriginal);val clearedResult=checkNotNull(shownResult)
 check(retainedOriginal.tag==file.absolutePath && clearedResult.tag==resultFile.absolutePath)
 val decodesBefore=BitmapFactory.samples.size
 check(panel.expandPrompt())
 retained.load(panel.snapshot.revision,panel.originalImage,panel.selectedImage)
 check(shownOriginal===retainedOriginal && !retainedOriginal.isRecycled && shownResult==null && clearedResult.isRecycled)
 check(BitmapFactory.samples.size==decodesBefore){"expansion must retain original slot without needless re-decode"}
 retained.close();shownOriginal?.recycle()
 // A non-interruptible codec finishing after dismiss still releases its bitmap.
 BitmapFactory.pause=true
 val beforeLate=BitmapFactory.images.size
 val late=QuoteAiPanelBitmaps{_,bitmap->check(bitmap==null){"late write after close"}}
 late.load(1,file,null)
 check(BitmapFactory.entered.await(5,TimeUnit.SECONDS))
 late.close();BitmapFactory.release.countDown()
 val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5)
 while(BitmapFactory.images.size<=beforeLate || !BitmapFactory.images.last().isRecycled){
  check(System.nanoTime()<deadline);Thread.yield()
 }
 println("PASS panel production bitmap loader: background bounded decode; sample=8 for 6000x4000; duplicate suppression; prompt expansion retains unchanged original and clears result; stale-revision recycle; clear; pending/late decode close; no post-close delivery")
}
'''


def compile_kotlin(java: str, lib: Path, std: Path, directory: Path, production: list[Path],
                   fixtures: dict[str, str], android: Path | None = None) -> Path:
    directory.mkdir()
    output = directory / "out"
    output.mkdir()
    sources = list(production)
    for name, code in fixtures.items():
        source = directory / name
        source.write_text(code, encoding="utf-8")
        sources.append(source)
    classpath = [std] + ([android] if android else [])
    arguments = ["-jvm-target", "17", "-nowarn", "-no-stdlib", "-no-reflect", "-classpath",
                 os.pathsep.join(map(str, classpath)), "-d", str(output), *map(str, sources)]
    argfile = directory / "args.txt"
    argfile.write_text("\n".join('"' + a.replace("\\", "/").replace('"', '\\"') + '"' for a in arguments), encoding="utf-8")
    subprocess.run([java, "-Xmx384m", "-cp", str(lib / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                    "@" + str(argfile)], check=True, timeout=90)
    return output


def source_contracts() -> None:
    view = (BASE / "QuoteAiCompareView.kt").read_text(encoding="utf-8")
    panel = (BASE / "QuoteAiTaskPanel.kt").read_text(encoding="utf-8")
    decoder = (BASE / "QuoteAiPanelBitmaps.kt").read_text(encoding="utf-8")
    assert "ValueAnimator.ofFloat(.1f, .9f)" in view and "repeatMode = ValueAnimator.REVERSE" in view
    assert "canvas.clipRect(wipe.result.left" in view and "QuoteAiCompareGeometry.fitCenter" in view
    assert "requestDisallowInterceptTouchEvent(true)" in view and "contentDescription" in view
    assert "removeAllUpdateListeners(); cancel(); removeAllListeners()" in view
    assert "setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE" in panel
    assert "View.MeasureSpec.AT_MOST" in panel and "ViewGroup.LayoutParams.WRAP_CONTENT" in panel
    assert "preferredWidth" not in panel
    assert "window?.windowManager?.currentWindowMetrics" in panel and "WindowInsets.Type.ime()" in panel
    assert "decor?.getWindowVisibleDisplayFrame(frame)" in panel
    assert "setOnApplyWindowInsetsListener" in panel and "textAlignment = View.TEXT_ALIGNMENT_CENTER" in panel
    assert "setBackgroundBlurRadius" not in panel
    assert "onActivityDestroyed" in panel and "unregisterActivityLifecycleCallbacks" in panel
    assert "android.R.attr.progressBarStyleSmall" in panel and "progressBarStyleHorizontal" not in panel
    assert "isIndeterminate = true" in panel and "indeterminateTintList = ColorStateList.valueOf" in panel
    assert "setPadding(dp(3), dp(3), dp(3), dp(3))" in panel
    assert "importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO" in panel
    assert "progress.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE" in panel
    assert "progress.setHorizontallyScrolling(false)" in panel
    assert "progressRow.orientation = LinearLayout.HORIZONTAL" in panel
    assert "progressRow.gravity = Gravity.CENTER_VERTICAL" in panel
    assert "progressRow.addView(busyIndicator, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(8) })" in panel
    assert "progressRow.addView(progress, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))" in panel
    assert panel.index("content.addView(progressRow, row(top = 12))") < panel.index("content.addView(imageSection")
    binding = panel[panel.index("    private fun bindCurrent()"):panel.index("    private fun bindProgress()")]
    assert binding.index("bindProgress()") < binding.index("\n        if (task.imageTask) {")
    assert "override fun onActivityStarted(started: Activity) { if (started === activity) setOwnerStarted(true) }" in panel
    assert "override fun onActivityStopped(stopped: Activity) { if (stopped === activity) setOwnerStarted(false) }" in panel
    disposal = panel[panel.index("    private fun dispose()"):panel.index("    private fun hideKeyboard()")]
    assert disposal.index("disposed = true") < disposal.index("updateBusyIndicator()") < disposal.index("unregisterActivityLifecycleCallbacks")
    # Native ProgressBar owns attach/window/drawable animation; the panel only gates visibility.
    assert "ValueAnimator" not in panel and "postDelayed" not in panel and "clearAnimation" not in panel
    assert "generateToggle.visibility = if (state.canDescribeNewImage) View.VISIBLE else View.GONE" in panel
    assert "compare.clearPreviews()" not in panel
    assert panel.index("content.addView(saveButton") < panel.index("content.addView(bottom")
    assert 'saveButton by resultOnly { pill("保存到相册", 0x754d8fdb) }' in panel
    assert "album.save(selected)" in panel and "album.close()" in panel
    assert "state.canSave(selectedImageFileExists())" in panel
    assert "state.canGenerate(promptInput.text.toString())" in panel
    assert "promptBox.visibility = if (task.imageTask && state.promptExpanded) View.VISIBLE else View.GONE" in panel
    assert "bitmaps.close()" in panel and "compare.release()" in panel
    assert "imageHint.text = sourceImageHint(task, state.selectedImage != null, state.promptExpanded, state.busy)" in panel
    assert "task.originalImage != null && task.sourceInfo.isNotBlank()" in panel
    assert '"原图预览 · 等待新图"' not in panel
    assert 'pill("停止等待，采用当前文字"' in panel
    assert 'contentDescription = "停止等待后续文字或图片，采用当前文字供编辑发送"' in panel
    assert "private val adoptTextButton by resultOnly" in panel
    assert "fun adoptCurrentText(revision: Long, text: String) {}" in panel
    assert disposal.index("disposed = true") < disposal.index("adoptTextButton.setOnClickListener(null)")
    assert "inJustDecodeBounds = true" in decoder and "slot.ticket != ticket" in decoder
    assert "worker.shutdownNow()" in decoder and "main.removeCallbacksAndMessages(null)" in decoder


def run_regression() -> None:
    source_contracts()
    java, lib, std = compiler_tools()
    android = sdk_path()
    with zipfile.ZipFile(android) as archive:
        for required in ("android/app/Dialog.class", "android/graphics/Canvas.class", "android/animation/ValueAnimator.class",
                         "android/graphics/BitmapFactory.class", "android/view/Window.class", "android/widget/ProgressBar.class"):
            assert required in archive.namelist(), required
    temp_root = Path(os.environ.get("HCHAT_TEST_TMP", str(REPO.parent.parent)))
    with tempfile.TemporaryDirectory(prefix="qpanel-", dir=temp_root) as td:
        temp = Path(td)
        state = BASE / "QuoteAiTaskState.kt"
        policy = BASE / "QuoteAiPanelLogic.kt"
        logic = compile_kotlin(java, lib, std, temp / "logic", [state, policy], {"Result.kt": RESULT, "Main.kt": LOGIC_MAIN})
        subprocess.run([java, "-cp", os.pathsep.join(map(str, [logic, std])), "t.mma.hooks.items.quoteai.MainKt",
                        str(temp / "data")], check=True, timeout=25)
        progress = compile_kotlin(java, lib, std, temp / "progress", [state, policy],
                                  {"Result.kt": RESULT, "Main.kt": progress_harness()})
        subprocess.run([java, "-Dfile.encoding=UTF-8", "-cp", os.pathsep.join(map(str, [progress, std])),
                        "t.mma.hooks.items.quoteai.MainKt", str(temp / "progress-data")], check=True, timeout=25)
        review = compile_kotlin(java, lib, std, temp / "text-review", [state, policy],
                                {"Result.kt": RESULT, "Main.kt": text_review_harness()})
        subprocess.run([java, "-Dfile.encoding=UTF-8", "-cp", os.pathsep.join(map(str, [review, std])),
                        "t.mma.hooks.items.quoteai.MainKt", str(temp / "text-review-data")], check=True, timeout=25)
        decoder = compile_kotlin(java, lib, std, temp / "decode", [state, policy, BASE / "QuoteAiPanelBitmaps.kt"],
                                 DECODER_STUBS | {"Result.kt": RESULT, "Log.kt": LOG, "Main.kt": DECODER_MAIN})
        subprocess.run([java, "-cp", os.pathsep.join(map(str, [decoder, std])), "t.mma.hooks.items.quoteai.MainKt",
                        str(temp / "decode-data")], check=True, timeout=25)
        sdk = compile_kotlin(java, lib, std, temp / "sdk", [state, policy, BASE / "QuoteAiPanelBitmaps.kt",
                             BASE / "QuoteAiCompareView.kt", BASE / "QuoteAiTaskPanel.kt", BASE / "QuoteAiAlbum.kt"],
                             {"Result.kt": RESULT, "Log.kt": LOG, "QualityMain.kt": PANEL_HINT_MAIN}, android)
        for name in ("QuoteAiTaskPanel", "QuoteAiCompareView", "QuoteAiPanelBitmaps", "QuoteAiPanelState", "QuoteAiAlbum"):
            assert (sdk / "t/mma/hooks/items/quoteai" / (name + ".class")).is_file(), name
        subprocess.run([java, "-Dfile.encoding=UTF-8", "-cp", os.pathsep.join(map(str, [sdk, std, android])),
                        "t.mma.hooks.items.quoteai.QualityMainKt", str(temp / "quality-data")], check=True, timeout=25)
    print("PASS panel real-Android SDK typecheck: TaskPanel/CompareView/Bitmaps/production policy + TaskState; circular ProgressBar/status row, Dialog, Canvas clipping, touch/accessibility, ValueAnimator, window, Activity lifecycle and EditText APIs")
    print("Boundary: executable production policy/decoder/progress/text-review bindings use deterministic doubles; SDK UI signatures are real; native ProgressBar animation/attachment/window frames are not executed; no Gradle, APK, R8, software screenshot or device run")


def main() -> None:
    checked = [BASE / name for name in ("QuoteAiTaskState.kt", "QuoteAiPanelLogic.kt", "QuoteAiPanelBitmaps.kt",
                                       "QuoteAiCompareView.kt", "QuoteAiTaskPanel.kt", "QuoteAiAlbum.kt")]
    hashes = lambda: {str(path.relative_to(REPO)): hashlib.sha256(path.read_bytes()).hexdigest() for path in checked}
    before = hashes()
    try:
        run_regression()
    finally:
        after = hashes()
        changed = [name for name in before if before[name] != after[name]]
        if changed:
            raise RuntimeError("Production sources changed during panel regression; rerun required: " + ", ".join(changed))
        digest = hashlib.sha256("\n".join(f"{name}:{value}" for name, value in sorted(after.items())).encode()).hexdigest()
        print(f"PASS panel production SHA256 unchanged: {digest} ({len(after)} sources)")


if __name__ == "__main__":
    main()
