"""Run native-mode settings against production UI/storage/backup, without Gradle.

Reuses the whole-page Kotlin harness, including gated IO, FastKV fault injection,
backup round trips and a fresh JVM process. No native answer adapter is simulated.
"""
from __future__ import annotations

import test_quote_ai_settings as harness


MAIN = r'''package t.mma.ui.miuix
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Memory
import io.fastkv.FastKV
import java.io.File
import kotlinx.coroutines.*
import t.mma.hooks.items.quoteai.*
import t.mma.preferences.HchatStorage as Store

private var assertions=0
private fun expect(value:Boolean,label:String){assertions++;check(value){label}}
suspend fun until(label:String,condition:()->Boolean) {
 check(withTimeoutOrNull(3000) {while(!condition())delay(10);true}==true){label}
}
fun main(args:Array<String>)=runBlocking {
 val base=File(args[0]);val context=Context(File(base,"native"),"com.quote.native")
 val prefs=Store.preferences(context,QuoteAiSettings.PREFS_NAME)
 val restored=Context(File(base,"restore"),"com.quote.native.restore")
 if(args.getOrNull(1)=="restart") {
  expect(QuoteAiSettings.isXiaoweiTakeover(context) && QuoteAiSettings.longPressEnabled(context),"independent mode and long-press survive fresh JVM")
  expect(QuoteAiSettings.xiaoweiKeyword(context)=="#问微" && QuoteAiSettings.xiaoweiKeyword(restored)=="#问微","custom native command survives backup and fresh JVM")
  expect(QuoteAiSettings.isXiaoweiTakeover(restored) && QuoteAiSettings.longPressEnabled(restored),"backup mode survives fresh JVM")
  expect(Store.preferences(restored,QuoteAiSettings.PREFS_NAME).all==prefs.all,"whole store bytes restored")
  println("PASS native settings fresh JVM: mode, long-press, preserved presets/keywords and backup")
  return@runBlocking
 }
 expect(!QuoteAiSettings.isXiaoweiTakeover(context) && prefs.all.isEmpty(),"read defaults without initialization")
 prefs.edit().putBoolean(QuoteAiSettings.KEY_ENABLE,true).putBoolean(QuoteAiSettings.KEY_LONG_PRESS,true)
  .putString(QuoteAiSettings.KEY_PRESETS,"{broken KEEP-ME").putString("base_url","https://legacy.example/v1")
  .putString("api_key","legacy-secret").putString("model","legacy-model").commit()
 val modelBytes=prefs.all
 QuoteAiSettings.setXiaoweiTakeover(context,true)
 expect(prefs.all==modelBytes+(QuoteAiSettings.KEY_XIAOWEI_TAKEOVER to true),"toggle writes only mode, never parses invalid presets or migrates images")
 val nativeBytes=prefs.all
 Memory.scope=this;QuoteAiClient.mainThread=Thread.currentThread()
 val provider=QuoteAiSettingsProvider();var pageContext=context
 fun render(){Memory.begin();Ui.clear();QuoteAiMiuixPage(pageContext,provider,{});Memory.end()}
 fun input(title:String,value:String){Ui.inputs.getValue(title)(value);render()}
 fun action(title:String){Ui.actions.getValue(title)();render()}
 fun toggle(value:Boolean){Ui.switches.getValue("小微接管（实验）")(value);render()}
 fun hidden(){
  expect(Ui.inputs.keys==setOf("小微触发指令") && Ui.choices.isEmpty() && Ui.icons.isEmpty() && Ui.primary==null,"native mode exposes only its own command, hides all model inputs/presets/secrets/save")
  expect(Ui.switches.keys==setOf("引用问 AI","长按问豆包","小微接管（实验）"),"native mode keeps independent long-press toggle")
  expect(Ui.checked.getValue("长按问豆包") && Ui.checked.getValue("小微接管（实验）"),"both native and long-press enabled")
 }
 render();hidden()
 expect(prefs.all==nativeBytes && !prefs.contains("image_keyword") && !prefs.contains("image_base_url"),"first native render leaves presets and legacy migration untouched")
  expect(Ui.summaries.getValue("小微接管（实验）").contains("通过微信小微后台处理引用文字或图片，结果在本地预览，确认后发送"),"experimental UI describes background processing with local review and manual send")
 delay(800);expect(QuoteAiClient.calls.isEmpty(),"first native render dispatches zero model requests")
 for(fault in listOf("false-clean","false-mutated","throw-mutated")) {
  FastKV.fault=fault;toggle(false)
  expect(prefs.all==nativeBytes && Ui.checked.getValue("小微接管（实验）"),"failed native commit rolls back store and UI: $fault")
  expect(Toast.shown.last().contains("小微接管开关保存失败"),"failed commit reports fixed error")
 }
 // Opening model mode is the first point where corrupt presets are read; they stay intact.
 toggle(false)
 expect("重试读取方案" in Ui.actions && prefs.getString(QuoteAiSettings.KEY_PRESETS,null)=="{broken KEEP-ME","model resume reports malformed presets without replacement")
 toggle(true);hidden()
 expect(Ui.values.getValue("小微触发指令")=="#小微" && !prefs.contains(QuoteAiSettings.KEY_XIAOWEI_KEYWORD),"default native command does not initialize storage")
 val beforeCommand=prefs.all
 for(value in listOf("","含 空格","x".repeat(41))) {
  input("小微触发指令",value)
  expect(prefs.all==beforeCommand,"invalid command remains a draft: $value")
  expect(Ui.summaries.getValue("小微触发指令").startsWith("当前生效：#小微；")&&Ui.summaries.getValue("引用问 AI").contains("#小微+"),"invalid draft never replaces effective-command examples")
  toggle(false);toggle(true)
  expect(Ui.values.getValue("小微触发指令")=="#小微","mode round trip restores effective token after invalid draft")
 }
 for(fault in listOf("false-clean","false-mutated","throw-mutated")) {
  FastKV.fault=fault;input("小微触发指令","#失败")
  expect(prefs.all==beforeCommand && Toast.shown.last().contains("小微指令保存失败"),"native command rolls back failed commit: $fault")
  expect(Ui.values.getValue("小微触发指令")=="#失败"&&Ui.summaries.getValue("小微触发指令").startsWith("当前生效：#小微；"),"failed save keeps editable draft separate from effective token")
  toggle(false);toggle(true)
  expect(Ui.values.getValue("小微触发指令")=="#小微"&&Ui.summaries.getValue("引用问 AI").contains("#小微+"),"failed command never appears effective after mode ABA")
 }
 input("小微触发指令"," #问微 ")
 expect(QuoteAiSettings.xiaoweiKeyword(context)=="#问微" && prefs.all==beforeCommand+(QuoteAiSettings.KEY_XIAOWEI_KEYWORD to "#问微"),"native command saves alone without model migration")
 val staleNative=Ui.inputs.getValue("小微触发指令")
 toggle(false);toggle(true);val savedCommand=prefs.all;staleNative("#旧回调");render()
 expect(prefs.all==savedCommand && Ui.values.getValue("小微触发指令").trim()=="#问微","retired native callback stays inert across mode ABA")
 expect(!prefs.contains("image_keyword"),"failed resume still did not initialize image keyword")

 // Build a real saved model in the same store, then open native-first once more.
 prefs.edit().putString(QuoteAiSettings.KEY_PRESETS,"{\"schemaVersion\":1,\"presets\":[],\"activeId\":null}").commit()
 val saved=QuoteAiConfig(baseUrl="https://saved-chat.example/v1",apiKey="saved-chat-key",model="saved-chat",
  imageBaseUrl="https://saved-image.example/v1",imageApiKey="saved-image-key",imageModel="saved-image",imageProtocol="ark_images")
 QuoteAiSettings.saveKeywords(context,"#问","#画")
 QuoteAiSettings.savePreset(context,null,"保存方案",saved)
 Memory.reset();val beforeOpen=prefs.all;render();hidden()
 expect(prefs.all==beforeOpen,"valid native-first page also performs no model migration")
 toggle(false)
 expect(Ui.values.getValue("聊天模型")==saved.model && Ui.values.getValue("图片模型")==saved.imageModel,"first model resume loads both saved connections")
 input("聊天 API 站点","https://draft-chat.example/v1");input("聊天模型","unsaved-chat")
 input("图片 API 站点","https://draft-image.example/v1");input("图片模型","unsaved-image")
 input("方案名称","未保存草稿");input("系统提示词","unsaved system");input("请求超时（秒）","333")
 input("聊天触发关键词","#画") // invalid pair remains an intentional local draft.
 Ui.switches.getValue("生成图片去水印")(true);render()
 val drafts=Ui.values.toMap();val selectedImageProtocol=Ui.summaries.getValue("图片协议")
 expect(QuoteAiSettings.load(context)==saved && QuoteAiSettings.keyword(context)=="#问","unsaved model and invalid keyword drafts do not replace storage")
 val staleInput=Ui.inputs.map{(key,callback)->{callback("STALE-$key")}}
 val staleChoices=Ui.choiceActions.map{(_,callback)->{callback("gemini")}}
 val staleSwitches=Ui.switches.filterKeys{it !in setOf("引用问 AI","长按问豆包","小微接管（实验）")}.map{(_,callback)->{callback(false)}}
 val requestNames=listOf("拉取聊天模型","拉取图片模型","测试聊天连接","测试图片连接")
 val staleActions=Ui.actions.filterKeys{it !in setOf("清理本地缓存","刷新缓存用量")}.values.toList()
 val staleIcons=Ui.icons.values.toList();val staleSave=Ui.primary!!
 val nativeToggle=Ui.switches.getValue("小微接管（实验）")
 action("选择聊天模型")
 val oldPickerInput=Ui.inputs.getValue("聊天模型");val oldPickerReload=Ui.actions.getValue("拉取聊天模型")
 Ui.back!!.invoke();render()
 val operations=listOf("models" to false,"models" to true,"test" to false,"test" to true)
 fun gates(label:String)=operations.map{(operation,image)->
  val address=if(image)drafts.getValue("图片 API 站点") else drafts.getValue("聊天 API 站点")
  QuoteAiClient.Gate("$label-$operation-$image",if(label=="old" && image)"old failure" else null).also{QuoteAiClient.gates[operation+address]=it}
 }
 suspend fun start(gated:List<QuoteAiClient.Gate>):List<QuoteAiClient.Call> {
  val count=QuoteAiClient.calls.size;requestNames.forEach{Ui.actions.getValue(it)()}
  until("all four requests started"){gated.all{it.started.count==0L}}
  return QuoteAiClient.calls.drop(count).also{expect(it.size==4,"four independent page requests")}
 }
 val oldGates=gates("old");val oldCalls=start(oldGates)
 var commitPrecedesCancel=false
 prefs.registerOnSharedPreferenceChangeListener{p,key->if(key==QuoteAiSettings.KEY_XIAOWEI_TAKEOVER && p.getBoolean(key,false))commitPrecedesCancel=oldCalls.none{it.client.cancelled}}
 nativeToggle(true)
 expect(commitPrecedesCancel && oldCalls.all{it.client.cancelled},"successful mode commit precedes immediate cancellation of all four clients")
 val count=QuoteAiClient.calls.size
 staleInput.forEach{it()};staleChoices.forEach{it()};staleSwitches.forEach{it()};staleActions.forEach{it()};staleIcons.forEach{it()};staleSave()
 oldPickerInput("STALE-PICKER");oldPickerReload();render();hidden()
 expect(QuoteAiClient.calls.size==count && QuoteAiSettings.load(context)==saved,"all old UI callbacks remain inert while native mode is active")
 // Same key / same page ABA: controls captured before the mode switch remain retired.
 nativeToggle(false);render()
 staleInput.forEach{it()};staleChoices.forEach{it()};staleSwitches.forEach{it()};staleActions.forEach{it()};staleIcons.forEach{it()};staleSave()
 oldPickerInput("STALE-PICKER");oldPickerReload();render()
 expect(Ui.values==drafts && Ui.checked.getValue("生成图片去水印"),"all drafts and watermark survive native off/on; stale callbacks stay retired after ABA")
 expect(Ui.summaries.getValue("图片协议")==selectedImageProtocol && Ui.masked.values.all{it},"protocol preserved, secrets re-masked")
 expect("确认删除整套方案" !in Ui.actions && QuoteAiSettings.load(context)==saved && QuoteAiClient.calls.size==count,"retired delete/save/model requests cannot mutate storage or start IO")
 val newGates=gates("new");val newCalls=start(newGates)
 val states=Memory.slots.values.map{it.value}.filterIsInstance<QuoteAiConnectionUiState>()
 oldGates.forEach{it.release.countDown()};until("old IO finishes"){oldGates.all{it.completed.count==0L}};yield()
 expect(states.all{it.modelLoading && it.testing && it.models.isEmpty()},"old success and errors cannot complete replacement requests")
 expect(newCalls.none{it.client.cancelled},"old callbacks cannot cancel replacement clients")
 newGates.forEach{it.release.countDown()}
 until("new IO applies"){states.all{!it.modelLoading && !it.testing && it.models.size==1}}
 expect(states.all{it.models.single().startsWith("new-") && it.testMessage.startsWith("new-")},"only current response data becomes visible")
 QuoteAiClient.gates.clear()
 toggle(true);hidden()
 val archive=File(base,"native-settings.zip");HchatConfigBackup.exportToUri(context,Uri(archive));HchatConfigBackup.importFromUri(restored,Uri(archive))
 expect(Store.preferences(restored,QuoteAiSettings.PREFS_NAME).all==prefs.all,"native mode, independent long-press and saved model backup round trip")
 Memory.reset()
 // Unsupported host versions leave the saved new flag alone and retain the original model UI.
 for((version,code) in listOf("8.0.80" to 3219,"8.0.78" to 3180,"8.0.81" to 3220)) {
  PackageManager.versionName=version;PackageManager.versionCode=code;val before=prefs.all
  render();expect("小微接管（实验）" !in Ui.switches && "聊天 API 站点" in Ui.inputs,"exact host gate: $version/$code")
  expect(prefs.all==before && QuoteAiSettings.isXiaoweiTakeover(context),"unsupported host preserves dormant flag and saved model settings")
  Memory.reset()
 }
 PackageManager.versionName="8.0.80";PackageManager.versionCode=3220
 // Both modes can be configured without any valid model or preset data.
 pageContext=Context(File(base,"empty"),"com.quote.native.empty")
 val empty=Store.preferences(pageContext,QuoteAiSettings.PREFS_NAME)
 empty.edit().putBoolean(QuoteAiSettings.KEY_ENABLE,true).putBoolean(QuoteAiSettings.KEY_XIAOWEI_TAKEOVER,true).commit()
 render();expect(Ui.inputs.keys==setOf("小微触发指令") && !empty.contains(QuoteAiSettings.KEY_PRESETS),"empty native-first store remains uninitialized")
 Ui.switches.getValue("长按问豆包")(true);render()
 expect(QuoteAiSettings.longPressEnabled(pageContext) && QuoteAiSettings.isXiaoweiTakeover(pageContext),"long-press independently enabled with native mode and no model validation")
 expect(empty.all.keys==setOf(QuoteAiSettings.KEY_ENABLE,QuoteAiSettings.KEY_XIAOWEI_TAKEOVER,QuoteAiSettings.KEY_LONG_PRESS),"switches never create model or keyword defaults")
 Memory.reset()
 println("PASS native production settings/UI: $assertions assertions; independent transactions/rollback; native-first no migration; precise version isolation; hidden models/keywords; draft preservation; all stale callbacks/ABA; immediate four-client cancellation; late response isolation; backup and fresh JVM")
}
'''


def main() -> None:
    harness.main.__globals__["MAIN"] = MAIN
    harness.main()


if __name__ == "__main__":
    main()
