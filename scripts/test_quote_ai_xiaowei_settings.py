"""Execute production takeover settings/UI/storage/backup on the JVM, without Gradle.

Uses existing JDK/Kotlin/JSON dependencies only; network is represented by the
same gated clients as test_quote_ai_ui. A fresh JVM checks on-disk persistence.
"""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import subprocess
import tempfile

from test_quote_ai_presets import dependencies
from test_quote_ai_ui import ui_stubs

REPO = Path(__file__).resolve().parents[1]
SOURCE = REPO / "app/src/main/java/t/mma"

MAIN = r'''package t.mma.ui.miuix
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Memory
import io.fastkv.FastKV
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.*
import org.json.JSONObject
import t.mma.hooks.items.quoteai.*
import t.mma.preferences.HchatStorage as Store

suspend fun until(label:String,condition:()->Boolean) {
 withTimeout(3000) {while(!condition())delay(10)}
 check(condition()){label}
}
fun main(args:Array<String>)=runBlocking {
 val base=File(args[0]);val global=Context(File(base,"global"),"com.quote.takeover.global")
 val key=QuoteAiSettings.KEY_XIAOWEI_TAKEOVER
 check(key=="xiaowei_takeover")
 val expected=QuoteAiConfig(baseUrl="https://chat.example/v1",apiKey="chat-secret",model="saved-chat",
  imageBaseUrl="https://image.example/v1",imageApiKey="image-secret",imageModel="saved-image",timeoutSeconds=123)
 if(args.getOrNull(1)=="restart") {
  check(QuoteAiSettings.isXiaoweiTakeover(global))
  check(QuoteAiSettings.load(global)==expected)
  check(QuoteAiSettings.loadPresets(global).presets.size==5)
  val restored=Context(File(base,"restored"),"com.quote.takeover.restored")
  check(QuoteAiSettings.isXiaoweiTakeover(restored) && QuoteAiSettings.load(restored)==expected)
  check(QuoteAiSettings.keyword(restored)=="#问" && QuoteAiSettings.imageKeyword(restored)=="#画")
  println("PASS Xiaowei settings restart: true switch, all five plans, active config and dual keywords persist in a fresh JVM")
  return@runBlocking
 }
 // The production API defaults off without materializing a key or migrating plans.
 val globalPrefs=Store.preferences(global,QuoteAiSettings.PREFS_NAME)
 check(!QuoteAiSettings.isXiaoweiTakeover(global) && !globalPrefs.contains(key))
 check(globalPrefs.all.isEmpty())
 val faultContext=Context(File(base,"faults"),"com.quote.takeover.faults")
 val faultPrefs=Store.preferences(faultContext,QuoteAiSettings.PREFS_NAME)
 for(present in listOf(false,true)) {
  if(present)QuoteAiSettings.setXiaoweiTakeover(faultContext,true)
  for(fault in listOf("false-clean","false-mutated","throw-mutated","readback")) {
   val before=faultPrefs.all;val commits=FastKV.commits.size
   FastKV.fault=fault
   check(runCatching{QuoteAiSettings.setXiaoweiTakeover(faultContext,!present)}.isFailure){fault}
   check(faultPrefs.all==before && QuoteAiSettings.isXiaoweiTakeover(faultContext)==present){fault}
   check(FastKV.commits.drop(commits).all{it.second==setOf(key)})
  }
 }
 QuoteAiSettings.saveKeywords(global,"#问","#画")
 globalPrefs.edit().putBoolean("enabled",true).commit()
 repeat(5){index->QuoteAiSettings.savePreset(global,null,"方案 ${index+1}",expected.copy(model="model-$index"))}
 val first=QuoteAiSettings.loadPresets(global).presets.first()
 QuoteAiSettings.selectPreset(global,first.id)
 QuoteAiSettings.save(global,expected)
 val plans=globalPrefs.getString(QuoteAiSettings.KEY_PRESETS,null)
 val withoutSwitch=globalPrefs.all
 for(on in listOf(true,false,true)) {
  val commits=FastKV.commits.size
  QuoteAiSettings.setXiaoweiTakeover(global,on)
  check(QuoteAiSettings.isXiaoweiTakeover(global)==on && globalPrefs.getBoolean(key,!on)==on)
  check(FastKV.commits.drop(commits)==listOf(QuoteAiSettings.PREFS_NAME to setOf(key)))
  check(globalPrefs.all.filterKeys{it!=key}==withoutSwitch)
  check(globalPrefs.getString(QuoteAiSettings.KEY_PRESETS,null)==plans && QuoteAiSettings.load(global)==expected)
  Store.runtimePreferences(global,"Hchat_quote_ai_takeover_runtime").edit().putString("pending","skip").commit()
  val archive=File(base,"takeover.zip")
  val exported=HchatConfigBackup.exportToUri(global,Uri(archive))
  check(exported.items==globalPrefs.all.size && exported.stores==1)
  ZipFile(archive).use{zip->
   val stores=JSONObject(zip.getInputStream(zip.getEntry("config.json")).reader().readText()).getJSONObject("prefs")
   val entry=stores.getJSONObject(QuoteAiSettings.PREFS_NAME).getJSONObject(key)
   check(entry.getString("type")=="boolean" && entry.getBoolean("value")==on)
   check(!stores.has("Hchat_quote_ai_takeover_runtime"))
  }
  val restored=Context(File(base,"restored"),"com.quote.takeover.restored")
  HchatConfigBackup.importFromUri(restored,Uri(archive))
  check(QuoteAiSettings.isXiaoweiTakeover(restored)==on && QuoteAiSettings.load(restored)==expected)
  check(Store.preferences(restored,QuoteAiSettings.PREFS_NAME).getString(QuoteAiSettings.KEY_PRESETS,null)==plans)
 }
 println("PASS Xiaowei transaction: default off, exact Boolean readback, single-key commit, clean/mutated/throw/readback rollback with absent/present keys; five presets byte-preserved; true/false ZIP round trips")

 Memory.scope=this;QuoteAiClient.mainThread=Thread.currentThread()
 var pageContext=Context(File(base,"page"),"com.quote.takeover.page")
 val provider=QuoteAiSettingsProvider()
 fun render(){Memory.begin();Ui.clear();QuoteAiMiuixPage(pageContext,provider,{});Memory.end()}
 fun input(title:String,value:String){Ui.inputs.getValue(title)(value);render()}
 fun action(title:String){Ui.actions.getValue(title)();render()}
 fun switch(title:String,on:Boolean){Ui.switches.getValue(title)(on);render()}
 fun collapsed(){
  check(Ui.inputs.keys==setOf("聊天触发关键词","图片触发关键词")){Ui.inputs.keys}
  check(Ui.choices.isEmpty() && Ui.icons.isEmpty() && Ui.masked.isEmpty())
  check(Ui.titles.none{it.startsWith("模型方案") || it=="请求设置"})
  check("聊天模型设置" !in Ui.textStyles && "图片模型设置" !in Ui.textStyles)
  check(Ui.actions.keys.none{it.contains("模型") || it.contains("方案") || it.contains("连接")})
  check(Ui.switches.keys.toList()==listOf("引用问 AI","小微接管"))
  check(Ui.summaries.getValue("引用问 AI").let{"外部模型已暂停" in it && "回答回传尚未就绪" in it})
  check(Ui.summaries.getValue("小微接管").contains("回答回传尚未就绪"))
  check(Ui.texts.any{"回答回传尚未就绪" in it && "外部模型已暂停" in it})
 }
 render()
 check(Ui.switches.keys.toList()==listOf("引用问 AI","小微接管"))
 check(!Ui.checked.getValue("小微接管") && !Ui.switchEnabled.getValue("小微接管"))
 switch("小微接管",true);check(!QuoteAiSettings.isXiaoweiTakeover(pageContext))
 Memory.reset()
 QuoteAiSettings.savePreset(pageContext,null,"原方案",expected)
 val second=QuoteAiSettings.savePreset(pageContext,null,"第二套",expected.copy(model="second-chat"))
 QuoteAiSettings.selectPreset(pageContext,second.presets.first().id)
 val pagePrefs=Store.preferences(pageContext,QuoteAiSettings.PREFS_NAME)
 pagePrefs.edit().putBoolean("enabled",true).commit()
 render()
 check(Ui.switches.keys.take(2)==listOf("引用问 AI","小微接管"))
 input("聊天 API 站点","https://draft-chat.example/v1")
 input("图片 API 站点","https://draft-image.example/v1")
 input("聊天模型","draft-chat");input("图片模型","draft-image")
 input("系统提示词","未保存的提示词");input("请求超时（秒）","bad-timeout");input("方案名称","")
 switch("显示聊天密钥",true);switch("显示图片密钥",true)
 val staleSave=Ui.primary!!;val staleSelect=Ui.actions.getValue("第二套")
 val staleInput=Ui.inputs.getValue("聊天模型")
 val reloadChat=Ui.actions.getValue("拉取聊天模型");val testImage=Ui.actions.getValue("测试图片连接")
 // Four independent blocked requests must be cancelled before recomposition.
 val operations=listOf("modelshttps://draft-chat.example/v1","modelshttps://draft-image.example/v1",
  "testhttps://draft-chat.example/v1","testhttps://draft-image.example/v1")
 val gates=operations.map{operation->QuoteAiClient.Gate().also{QuoteAiClient.gates[operation]=it}}
 for(title in listOf("拉取聊天模型","拉取图片模型","测试聊天连接","测试图片连接"))Ui.actions.getValue(title)()
 until("all four requests started"){gates.all{it.started.count==0L}}
 val pending=QuoteAiClient.calls.takeLast(4)
 val preserved=pagePrefs.all.filterKeys{it!=key && it!="keyword" && it!="image_keyword"}
 for(fault in listOf("false-clean","false-mutated","throw-mutated","readback")) {
  val before=pagePrefs.all
  FastKV.fault=fault
  Ui.switches.getValue("小微接管")(true)
  check(pagePrefs.all==before && !QuoteAiSettings.isXiaoweiTakeover(pageContext) && pending.none{it.client.cancelled})
  check(Toast.shown.last().contains("保存失败"))
  render();check(!Ui.checked.getValue("小微接管"))
 }
 var committedBeforeCancel=false
 FastKV.onCommit={name,keys->if(name==QuoteAiSettings.PREFS_NAME && keys==setOf(key)) {
  committedBeforeCancel=QuoteAiSettings.isXiaoweiTakeover(pageContext) && pending.none{it.client.cancelled}
 }}
 Ui.switches.getValue("小微接管")(true)
 FastKV.onCommit=null
 check(committedBeforeCancel){"HTTP cancellation must follow synchronous commit, never precede it"}
 check(QuoteAiSettings.isXiaoweiTakeover(pageContext) && pending.all{it.client.cancelled})
 reloadChat();testImage();val stoppedCalls=QuoteAiClient.calls.size
 gates.forEach{it.release.countDown()};render();collapsed()
 for(fault in listOf("false-clean","false-mutated","throw-mutated","readback")) {
  val before=pagePrefs.all
  FastKV.fault=fault
  Ui.switches.getValue("小微接管")(false);render();collapsed()
  check(pagePrefs.all==before && QuoteAiSettings.isXiaoweiTakeover(pageContext) && Ui.checked.getValue("小微接管"))
 }
 check(Ui.texts.any{"本页未保存草稿暂存" in it && "已保存方案" in it})
 staleSelect();staleInput("retired-model");staleSave()
 check(Toast.shown.last().contains("关键词已保存"))
 input("聊天触发关键词","#小微问");input("图片触发关键词","#小微画")
 check(QuoteAiSettings.keyword(pageContext)=="#小微问" && QuoteAiSettings.imageKeyword(pageContext)=="#小微画")
 Ui.primary!!.invoke()
 check(pagePrefs.all.filterKeys{it!=key && it!="keyword" && it!="image_keyword"}==preserved)
 check(QuoteAiSettings.load(pageContext)==expected)
 input("图片触发关键词","#小微问");val invalid=pagePrefs.all
 Ui.primary!!.invoke();check(pagePrefs.all==invalid && Toast.shown.last().contains("关键词"))
 input("图片触发关键词","#小微画")
 delay(850);check(QuoteAiClient.calls.size==stoppedCalls)
 switch("小微接管",false)
 check(Ui.values.getValue("聊天 API 站点")=="https://draft-chat.example/v1")
 check(Ui.values.getValue("图片 API 站点")=="https://draft-image.example/v1")
 check(Ui.values.getValue("聊天模型")=="draft-chat" && Ui.values.getValue("图片模型")=="draft-image")
 check(Ui.values.getValue("方案名称")=="" && Ui.values.getValue("系统提示词")=="未保存的提示词")
 check(Ui.values.getValue("请求超时（秒）")=="bad-timeout" && Ui.masked.values.all{it})
 check(QuoteAiSettings.load(pageContext)==expected)
 until("cancelled model fetches resume once"){QuoteAiClient.calls.size==stoppedCalls+2}
 delay(40);render()
 check(Ui.summaries.getValue("拉取聊天模型").contains("3 个模型"))
 check(Ui.summaries.getValue("测试聊天连接").contains("当前草稿"))
 // A retired picker callback cannot apply a model or reload after takeover.
 val takeoverSwitch=Ui.switches.getValue("小微接管")
 action("选择聊天模型");val retiredChoice=Ui.inputs.getValue("聊天模型");val retiredReload=Ui.actions.getValue("拉取聊天模型")
 takeoverSwitch(true);render();collapsed()
 val pickerCalls=QuoteAiClient.calls.size;retiredChoice("retired-picker");retiredReload()
 switch("引用问 AI",false);check(Ui.inputs.isEmpty() && QuoteAiSettings.isXiaoweiTakeover(pageContext))
 switch("引用问 AI",true);collapsed()
 delay(750);check(QuoteAiClient.calls.size==pickerCalls)
 Memory.reset();render();collapsed()
 switch("小微接管",false)
 check(Ui.values.getValue("聊天 API 站点")==expected.baseUrl && Ui.values.getValue("聊天模型")==expected.model)
 check(Ui.values.getValue("方案名称")=="原方案" && Ui.values.getValue("请求超时（秒）")=="123")
 println("PASS Xiaowei production UI: immediate four-client cancellation and failed-switch rollback; full model/preset/request collapse; live validated keywords; model validation/save bypass; draft resume and fresh-page saved-plan recovery; automatic fetch resume; stale callbacks retired")

 // ABA: ON/OFF twice without recomposition, same connection, all four old IO calls finish late.
 Memory.reset();pageContext=Context(File(base,"aba"),"com.quote.takeover.aba")
 QuoteAiSettings.savePreset(pageContext,null,"ABA",expected)
 Store.preferences(pageContext,QuoteAiSettings.PREFS_NAME).edit().putBoolean("enabled",true).commit()
 render()
 val abaOperations=listOf("models" to false,"models" to true,"test" to false,"test" to true)
 fun gateRequests()=abaOperations.map{(operation,image)->
  QuoteAiClient.Gate().also{QuoteAiClient.gates[operation+(if(image)expected.imageBaseUrl else expected.baseUrl)]=it}
 }
 val firstGates=gateRequests();val firstIndex=QuoteAiClient.calls.size
 val requestTitles=listOf("拉取聊天模型","拉取图片模型","测试聊天连接","测试图片连接")
 requestTitles.forEach{Ui.actions.getValue(it)()}
 until("first ABA requests started"){firstGates.all{it.started.count==0L}}
 val firstCalls=QuoteAiClient.calls.drop(firstIndex)
 firstCalls.forEach{call->if(call.image==(call.operation=="models")) {
  QuoteAiClient.clientFailures[call.client]="retired-error"
 }else if(call.operation=="models")QuoteAiClient.modelResponses[call.client]=listOf("retired-model")
 else QuoteAiClient.testResponses[call.client]="retired-test"}
 val abaSwitch=Ui.switches.getValue("小微接管")
 repeat(2){abaSwitch(true);abaSwitch(false)}
 check(firstCalls.all{it.client.cancelled} && !QuoteAiSettings.isXiaoweiTakeover(pageContext))
 val secondGates=gateRequests();val secondIndex=QuoteAiClient.calls.size
 requestTitles.forEach{Ui.actions.getValue(it)()}
 until("replacement ABA requests started"){secondGates.all{it.started.count==0L}}
 val secondCalls=QuoteAiClient.calls.drop(secondIndex)
 secondCalls.forEach{call->if(call.operation=="models")QuoteAiClient.modelResponses[call.client]=listOf(if(call.image)"new-image" else "new-chat")
 else QuoteAiClient.testResponses[call.client]=if(call.image)"new-image-test" else "new-chat-test"}
 val abaStates=Memory.slots.values.map{it.value}.filterIsInstance<QuoteAiConnectionUiState>()
 firstGates.forEach{it.release.countDown()}
 until("all retired ABA IO completed"){firstCalls.all{call->QuoteAiClient.completed.any{it.client===call.client}}}
 delay(40)
 check(abaStates.all{it.modelLoading && it.testing && it.models.isEmpty()})
 check(abaStates.all{it.modelMessage=="正在拉取模型…" && it.testMessage=="正在测试连接…"})
 check(secondCalls.none{it.client.cancelled})
 secondGates.forEach{it.release.countDown()}
 until("replacement ABA results applied"){abaStates.all{!it.modelLoading && !it.testing && it.models.size==1}}
 check(abaStates.first{it.key.baseUrl==expected.baseUrl}.let{it.models==listOf("new-chat") && it.testMessage=="new-chat-test"})
 check(abaStates.first{it.key.baseUrl==expected.imageBaseUrl}.let{it.models==listOf("new-image") && it.testMessage=="new-image-test"})
 render()
 println("PASS Xiaowei ABA: two ON/OFF cycles without recomposition; four retired success/error callbacks cannot change replacement models/status/loading/test flags or cancel new clients")

 // Cold takeover must work even with malformed model plans, without reading/migrating them.
 Memory.reset();pageContext=Context(File(base,"cold-corrupt"),"com.quote.takeover.corrupt")
 val corruptPrefs=Store.preferences(pageContext,QuoteAiSettings.PREFS_NAME)
 corruptPrefs.edit().putBoolean("enabled",true).putString("keyword","#问").putString("image_keyword","#画")
  .putString("presets_json","{malformed-plan").putString("base_url",expected.baseUrl).putString("api_key",expected.apiKey).putString("model",expected.model)
  .putString("image_base_url",expected.imageBaseUrl).putString("image_api_key",expected.imageApiKey).putString("image_model",expected.imageModel)
  .putInt("timeout_seconds",0).commit()
 QuoteAiSettings.setXiaoweiTakeover(pageContext,true)
 val corruptBefore=corruptPrefs.all
 FastKV.reads.clear()
 render();collapsed();Ui.primary!!.invoke()
 check(corruptPrefs.all==corruptBefore && Toast.shown.last().contains("关键词已保存"))
 check(Ui.texts.none{it.contains("方案读取失败")})
 check(FastKV.reads.none{it.second in setOf("presets_json","base_url","api_key","model","timeout_seconds","image_base_url","image_api_key","image_model")})
 val corruptCalls=QuoteAiClient.calls.size
 delay(750);check(QuoteAiClient.calls.size==corruptCalls)
 switch("小微接管",false)
 check("重试读取方案" in Ui.actions && corruptPrefs.getString("presets_json",null)=="{malformed-plan")
 delay(800)
 check(QuoteAiClient.calls.size==corruptCalls){"OFF from cold takeover dispatched HTTP after corrupt preset read: "+QuoteAiClient.calls.drop(corruptCalls)}
 for(title in requestTitles)Ui.actions.getValue(title)()
 delay(40);check(QuoteAiClient.calls.size==corruptCalls){"Corrupt plans dispatched manual model/test HTTP"}
 // An explicit successful reread reopens the request gate rather than losing recovery.
 val validPlan=QuoteAiSettings.loadPresets(global)
 val validRaw=Store.preferences(global,QuoteAiSettings.PREFS_NAME).getString("presets_json",null)
 check(validPlan.presets.size==5)
 corruptPrefs.edit().putString("presets_json",validRaw).commit()
 action("重试读取方案")
 until("repaired presets resume automatic HTTP"){QuoteAiClient.calls.size==corruptCalls+2}
 check(Ui.values.getValue("聊天模型")==expected.model)
 // A legacy plan is only migrated when the user exits takeover, never on cold entry.
 Memory.reset();pageContext=Context(File(base,"cold-legacy"),"com.quote.takeover.legacy")
 val legacyPrefs=Store.preferences(pageContext,QuoteAiSettings.PREFS_NAME)
 legacyPrefs.edit().putBoolean("enabled",true).putString("keyword","#问").putString("image_keyword","#画")
  .putString("base_url",expected.baseUrl).putString("api_key",expected.apiKey).putString("model",expected.model).commit()
 QuoteAiSettings.setXiaoweiTakeover(pageContext,true)
 val legacyBefore=legacyPrefs.all;render();collapsed();Ui.primary!!.invoke()
 check(legacyPrefs.all==legacyBefore && !legacyPrefs.contains("presets_json") && !legacyPrefs.contains("image_base_url"))
 switch("小微接管",false)
 check(legacyPrefs.contains("presets_json") && Ui.values.getValue("聊天模型")==expected.model)
 check(Ui.values.getValue("图片 API 站点")==expected.baseUrl && Ui.values.getValue("图片模型")==expected.model)
 Memory.reset()
 println("PASS Xiaowei cold entry: corrupt presets bypassed/preserved; valid legacy model migration deferred until explicit takeover exit")

 // When rollback itself fails, render and request activity must follow the actual stored Boolean.
 pageContext=Context(File(base,"rollback-failed"),"com.quote.takeover.rollback.failed")
 QuoteAiSettings.savePreset(pageContext,null,"回滚失败",expected)
 val recoveryPrefs=Store.preferences(pageContext,QuoteAiSettings.PREFS_NAME)
 recoveryPrefs.edit().putBoolean("enabled",true).commit()
 render()
 val recoveryGates=gateRequests();val recoveryIndex=QuoteAiClient.calls.size
 requestTitles.forEach{Ui.actions.getValue(it)()}
 until("rollback failure requests started"){recoveryGates.all{it.started.count==0L}}
 val recoveryCalls=QuoteAiClient.calls.drop(recoveryIndex)
 FastKV.faultQueue.addAll(listOf("false-mutated","false-clean"))
 Ui.switches.getValue("小微接管")(true)
 val backendAfterFailure=QuoteAiSettings.isXiaoweiTakeover(pageContext)
 val cancelledAfterFailure=recoveryCalls.all{it.client.cancelled}
 recoveryGates.forEach{it.release.countDown()}
 render()
 check(backendAfterFailure && Ui.checked.getValue("小微接管") && cancelledAfterFailure){
  "Rollback failure left UI/backend inconsistent: backend=$backendAfterFailure ui=${Ui.checked["小微接管"]} allCancelled=$cancelledAfterFailure"}
 collapsed()
 FastKV.faultQueue.addAll(listOf("false-mutated","false-clean"))
 Ui.switches.getValue("小微接管")(false);render()
 check(!QuoteAiSettings.isXiaoweiTakeover(pageContext) && !Ui.checked.getValue("小微接管") && "聊天模型" in Ui.inputs)
 Memory.reset()
 println("PASS Xiaowei double-fault recovery: failed rollback rereads persisted ON/OFF; UI and request activation match backend instead of stale pre-click state")
}
'''


def main() -> None:
    java, library, standard, json_jar = dependencies()
    coroutines = next(library.glob("kotlinx-coroutines-core-jvm-*.jar"), None)
    if coroutines is None:
        raise RuntimeError("Kotlin toolchain requires existing kotlinx-coroutines-core-jvm")
    fixtures = REPO / "scripts/tests/quote_ai_presets"
    sources = ui_stubs()
    sources["Context.kt"] = (fixtures / "AndroidHost.kt").read_text(encoding="utf-8")
    sources["Uri.kt"] = (fixtures / "UriHost.kt").read_text(encoding="utf-8")
    fastkv = (fixtures / "FastKvHost.kt").read_text(encoding="utf-8")
    old_fault = 'if (injected == "readback") values["model"] = "FAULT-READBACK"'
    assert old_fault in fastkv
    sources["FastKV.kt"] = fastkv.replace(old_fault, '''if (injected == "readback") changes.forEach { (key, value) ->
                if (value is Boolean) values[key] = !value
            }''')
    sources["FastKV.kt"] = sources["FastKV.kt"].replace(
        'val commits = mutableListOf<Pair<String, Set<String>>>()',
        '''val commits = mutableListOf<Pair<String, Set<String>>>()
        val reads = mutableListOf<Pair<String,String>>()
        val faultQueue = mutableListOf<String>()
        var onCommit:((String,Set<String>)->Unit)?=null''')
    sources["FastKV.kt"] = sources["FastKV.kt"].replace(
        'fault.also { fault = null }',
        'if (faultQueue.isNotEmpty()) faultQueue.removeAt(0) else fault.also { fault = null }')
    sources["FastKV.kt"] = sources["FastKV.kt"].replace('fun close() {}', '''fun close() {}
    override fun contains(key:String):Boolean {reads.add(name to key);return values.containsKey(key)}
    override fun getString(key:String,fallback:String?):String? {reads.add(name to key);return values[key] as? String ?: fallback}
    override fun getBoolean(key:String,fallback:Boolean):Boolean {reads.add(name to key);return values[key] as? Boolean ?: fallback}
    override fun getInt(key:String,fallback:Int):Int {reads.add(name to key);return values[key] as? Int ?: fallback}''')
    sources["FastKV.kt"] = sources["FastKV.kt"].replace('flush()\n            changes.keys.forEach',
        'flush()\n            onCommit?.invoke(name,changes.keys.toSet())\n            changes.keys.forEach')
    client = sources["QuoteClient.kt"]
    client = client.replace('record("models",config,image);return if(image)', 'record("models",config,image);return modelResponses[this] ?: if(image)')
    client = client.replace('record("test",config,image);return (if(image)', 'record("test",config,image);return testResponses[this] ?: (if(image)')
    client = client.replace('calls.add(Call(operation,config,image,this))', 'val call=Call(operation,config,image,this);calls.add(call)\n   try {')
    client = client.replace('failures.remove(operation+address)?.let{throw IllegalStateException(it)}',
        'failures.remove(operation+address)?.let{throw IllegalStateException(it)}\n   clientFailures.remove(this)?.let{throw IllegalStateException(it)}\n   } finally {completed.add(call)}')
    client = client.replace('var mainThread:Thread?=null', '''var mainThread:Thread?=null
   val completed=CopyOnWriteArrayList<Call>()
   val modelResponses=ConcurrentHashMap<QuoteAiClient,List<String>>()
   val testResponses=ConcurrentHashMap<QuoteAiClient,String>()
   val clientFailures=ConcurrentHashMap<QuoteAiClient,String>()''')
    sources["QuoteClient.kt"] = client
    sources["QuoteFiles.kt"] = '''package t.mma.hooks.items.quoteai
object QuoteAiFiles {
 data class Info(val totalBytes:Long=0,val reclaimableBytes:Long=0,val protectedBytes:Long=0,
  val failedFiles:Int=0,val skippedFiles:Int=0,val deletedBytes:Long=0,val remainingBytes:Long=0)
 fun cacheInfo(context:android.content.Context)=Info()
 fun clearCache(context:android.content.Context)=Info()
}
'''
    sources["Main.kt"] = MAIN
    # main and release/6.1.9 intentionally have different surrounding feature
    # histories.  The main baseline's backup helper still imports the removed
    # GroupAutoMuteSettings type although that source is absent there; provide
    # only a compile-time compatibility shim for this isolated settings harness.
    backup_source = SOURCE / "ui/miuix/HchatConfigBackup.kt"
    group_settings = SOURCE / "hooks/items/groupautomute/GroupAutoMuteSettings.kt"
    if "GroupAutoMuteSettings" in backup_source.read_text(encoding="utf-8") and not group_settings.is_file():
        sources["GroupAutoMuteSettings.kt"] = '''package t.mma.hooks.items.groupautomute
object GroupAutoMuteSettings {
    const val PREFS_NAME = "Hchat_group_auto_mute_config"
    fun isRuntimeStateKey(key: String): Boolean = false
}
'''
    production = [SOURCE / path for path in (
        "hooks/items/quoteai/QuoteAiModels.kt", "hooks/items/quoteai/QuoteAiSettingsProvider.kt",
        "preferences/HchatStorage.kt", "preferences/ConversationGroupingExclusion.kt",
        "ui/FeatureSettingsProvider.kt", "ui/SimpleFeatureSettingsProvider.kt",
        "ui/miuix/HchatConfigBackup.kt", "ui/miuix/QuoteAiMiuixPage.kt",
    )]
    before = {path: hashlib.sha256(path.read_bytes()).hexdigest() for path in production}
    temp_root = os.environ.get("HCHAT_TEST_TMP") or (REPO.parent if os.name == "nt" else None)
    with tempfile.TemporaryDirectory(prefix="quote-xiaowei-", dir=temp_root) as directory:
        temporary = Path(directory)
        for name, code in sources.items():
            (temporary / name).write_text(code, encoding="utf-8")
        classes = temporary / "classes"
        classes.mkdir()
        classpath = os.pathsep.join(map(str, (standard, json_jar, coroutines)))
        compiler_args = ["-nowarn", "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", classpath,
                         "-d", str(classes), *map(str, production), *[str(temporary / name) for name in sources]]
        argument_file = temporary / "compiler.args"
        argument_file.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"'
                                           for arg in compiler_args), encoding="utf-8")
        print("Compiling unchanged production takeover settings/UI/storage/backup", flush=True)
        subprocess.run([java, "-Xmx512m", "-cp", str(library / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                        "@" + str(argument_file)], check=True, timeout=90)
        runtime = os.pathsep.join(map(str, (classes, standard, json_jar, coroutines)))
        command = [java, "-cp", runtime, "t.mma.ui.miuix.MainKt", str(temporary / "data")]
        subprocess.run(command, check=True, timeout=40)
        subprocess.run([*command, "restart"], check=True, timeout=15)
    assert before == {path: hashlib.sha256(path.read_bytes()).hexdigest() for path in production}
    print("PASS Xiaowei production source fingerprints unchanged; no Gradle or network used", flush=True)


if __name__ == "__main__":
    main()
