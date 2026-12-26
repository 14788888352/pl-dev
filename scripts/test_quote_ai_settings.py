"""Run production quote-AI settings, UI, storage and backup on the JVM, without Gradle.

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
import kotlinx.coroutines.*
import t.mma.hooks.items.quoteai.*
import t.mma.preferences.HchatStorage as Store

suspend fun until(label:String,condition:()->Boolean) {
 check(withTimeoutOrNull(3000) {while(!condition())delay(10);true}==true){label}
}
fun main(args:Array<String>)=runBlocking {
 val base=File(args[0])
 val source=Context(File(base,"source"),"com.quote.settings.source")
 val restored=Context(File(base,"restored"),"com.quote.settings.restored")
 val expected=QuoteAiConfig(baseUrl="https://chat.example/v1",apiKey="chat-secret",model="saved-chat",
  imageBaseUrl="https://image.example/v1",imageApiKey="image-secret",imageModel="saved-image",timeoutSeconds=123)
 fun checkSaved(context:Context) {
  check(QuoteAiSettings.isEnabled(context) && QuoteAiSettings.longPressEnabled(context) && QuoteAiSettings.load(context)==expected)
  check(QuoteAiSettings.keyword(context)=="#问" && QuoteAiSettings.imageKeyword(context)=="#画")
  val state=QuoteAiSettings.loadPresets(context)
  check(state.presets.size==5 && state.activeId==state.presets.first().id && state.presets.first().config==expected)
 }
 if(args.getOrNull(1)=="restart") {
  checkSaved(source);checkSaved(restored)
  check(QuoteAiSettings.loadPresets(source)==QuoteAiSettings.loadPresets(restored))
  println("PASS settings restart: active plan, all five presets, both switches and dual keywords persisted in both stores")
  return@runBlocking
 }
 val sourcePrefs=Store.preferences(source,QuoteAiSettings.PREFS_NAME)
 check(!QuoteAiSettings.isEnabled(source) && !QuoteAiSettings.longPressEnabled(source) && sourcePrefs.all.isEmpty())
 QuoteAiSettings.saveKeywords(source,"#问","#画")
 check(sourcePrefs.edit().putBoolean(QuoteAiSettings.KEY_ENABLE,true).commit())
 QuoteAiSettings.setLongPressEnabled(source,true)
 repeat(5){index->QuoteAiSettings.savePreset(source,null,"方案 ${index+1}",expected.copy(model="model-$index"))}
 QuoteAiSettings.selectPreset(source,QuoteAiSettings.loadPresets(source).presets.first().id)
 QuoteAiSettings.save(source,expected)
 val plans=requireNotNull(sourcePrefs.getString(QuoteAiSettings.KEY_PRESETS,null))
 check(QuoteAiSettings.longPressEnabled(source) && QuoteAiSettings.KEY_LONG_PRESS !in plans)
 val archive=File(base,"settings.zip")
 val exported=HchatConfigBackup.exportToUri(source,Uri(archive))
 check(exported.items==sourcePrefs.all.size && exported.stores==1)
 HchatConfigBackup.importFromUri(restored,Uri(archive))
 checkSaved(restored)
 val restoredPrefs=Store.preferences(restored,QuoteAiSettings.PREFS_NAME)
 check(restoredPrefs.getString(QuoteAiSettings.KEY_PRESETS,null)==plans)
 println("PASS settings backup: five presets restored byte-for-byte with the edited first plan active")

 Memory.scope=this;QuoteAiClient.mainThread=Thread.currentThread()
 var pageContext=restored
 val provider=QuoteAiSettingsProvider()
 fun render(){Memory.begin();Ui.clear();QuoteAiMiuixPage(pageContext,provider,{});Memory.end()}
 fun input(title:String,value:String){Ui.inputs.getValue(title)(value);render()}
 fun action(title:String){Ui.actions.getValue(title)();render()}
 fun switch(title:String,on:Boolean){Ui.switches.getValue(title)(on);render()}
 val requestTitles=listOf("拉取聊天模型","拉取图片模型","测试聊天连接","测试图片连接")
 val operations=listOf("models" to false,"models" to true,"test" to false,"test" to true)
 fun gateRequests(config:QuoteAiConfig,generation:String)=operations.map{(operation,image)->
  val target=if(image)"image" else "chat"
  val failure=if(generation=="old" && image==(operation=="models"))"late failure" else null
  QuoteAiClient.Gate("$generation-$target-$operation",failure).also{
   QuoteAiClient.gates[operation+(if(image)config.imageBaseUrl else config.baseUrl)]=it
  }
 }
 suspend fun startRequests(gates:List<QuoteAiClient.Gate>):List<QuoteAiClient.Call> {
  val start=QuoteAiClient.calls.size
  requestTitles.forEach{Ui.actions.getValue(it)()}
  until("all four requests started"){gates.all{it.started.count==0L}}
  return QuoteAiClient.calls.drop(start).also{check(it.size==4)}
 }
 render()
 check(Ui.values.getValue("方案名称")=="方案 1")
 check(Ui.checked.getValue("长按问豆包"))
 val withLongPress=restoredPrefs.all
 for(fault in listOf("false-clean","false-mutated","throw-mutated")){
  FastKV.fault=fault;switch("长按问豆包",false)
  check(Toast.shown.last().contains("长按问豆包开关保存失败") && Ui.checked.getValue("长按问豆包"))
  check(restoredPrefs.all==withLongPress)
 }
 switch("长按问豆包",false)
 check(!Ui.checked.getValue("长按问豆包") && !QuoteAiSettings.longPressEnabled(restored))
 check(restoredPrefs.all==withLongPress+(QuoteAiSettings.KEY_LONG_PRESS to false))
 action("方案 2");check(!Ui.checked.getValue("长按问豆包") && !QuoteAiSettings.longPressEnabled(restored))
 action("方案 1");check(!QuoteAiSettings.longPressEnabled(restored))
 switch("长按问豆包",true);check(restoredPrefs.all==withLongPress)
 val staleLongPress=Ui.switches.getValue("长按问豆包")
 val draft=expected.copy(baseUrl="https://draft.example/v1",model="draft-chat",imageModel="draft-image")
 input("聊天 API 站点",draft.baseUrl);input("聊天模型",draft.model);input("图片模型",draft.imageModel)
 switch("显示聊天密钥",true);switch("显示图片密钥",true)
 Ui.icons.getValue("删除方案：方案 2")();render()
 check("确认删除整套方案" in Ui.actions)
 val staleSave=Ui.primary!!;val staleSelect=Ui.actions.getValue("方案 2")
 val staleInput=Ui.inputs.getValue("聊天模型");val staleKeyword=Ui.inputs.getValue("聊天触发关键词")
 val staleRequests=requestTitles.map{Ui.actions.getValue(it)}
 val gates=gateRequests(draft,"draft");val pending=startRequests(gates)
 val before=restoredPrefs.all
 FastKV.fault="false-clean"
 switch("引用问 AI",false)
 check(restoredPrefs.all==before && Ui.checked.getValue("引用问 AI") && pending.none{it.client.cancelled})
 check(Toast.shown.last().contains("开关保存失败"))
 var committedBeforeCancel=false
 restoredPrefs.registerOnSharedPreferenceChangeListener{prefs,key->
  if(key==QuoteAiSettings.KEY_ENABLE && !prefs.getBoolean(key,true))committedBeforeCancel=pending.none{it.client.cancelled}
 }
 Ui.switches.getValue("引用问 AI")(false)
 check(committedBeforeCancel && pending.all{it.client.cancelled} && !QuoteAiSettings.isEnabled(pageContext))
 val stopped=QuoteAiClient.calls.size
 staleRequests.forEach{it()};staleSelect();staleInput("stale");staleKeyword("#旧");staleSave()
 staleLongPress(false);check(QuoteAiSettings.longPressEnabled(restored))
 gates.forEach{it.release.countDown()};QuoteAiClient.gates.clear();render()
 check(Ui.inputs.isEmpty() && Ui.choices.isEmpty() && Ui.icons.isEmpty() && Ui.primary==null)
 check(Ui.switches.keys==setOf("引用问 AI") && "本地缓存" in Ui.titles)
 delay(800);check(QuoteAiClient.calls.size==stopped)
 switch("引用问 AI",true)
 check(Ui.checked.getValue("长按问豆包") && restoredPrefs.all==before && "确认删除整套方案" !in Ui.actions)
 check(Ui.masked.values.all{it} && Ui.values.getValue("聊天模型")==draft.model && Ui.values.getValue("图片模型")==draft.imageModel)
 until("both cancelled fetches retried"){QuoteAiClient.calls.size==stopped+2}
 check(QuoteAiClient.calls.drop(stopped).all{it.operation=="models" && it.config==draft})
 val mainSwitch=Ui.switches.getValue("引用问 AI")
 action("选择聊天模型")
 val retiredChoice=Ui.inputs.getValue("聊天模型");val retiredReload=Ui.actions.getValue("拉取聊天模型")
 mainSwitch(false);mainSwitch(true);render();action("选择聊天模型")
 retiredChoice("retired");retiredReload();render();yield()
 check(Ui.values.getValue("聊天模型")==draft.model && QuoteAiClient.calls.size==stopped+2)
 Memory.reset();render()
 check(Ui.checked.getValue("长按问豆包"))
 println("PASS long-press switch: independent write, commit rollback, preset changes, stale callback, master off/on and reopening")
 check(Ui.values.getValue("聊天模型")==expected.model && Ui.values.getValue("聊天 API 站点")==expected.baseUrl)
 println("PASS main switch: failed write leaves requests running; successful shutdown cancels all four before render, hides keys, retires callbacks and retries only interrupted fetches")

 // Same connection, two off/on cycles before recomposition, then late IO successes and errors.
 val first=gateRequests(expected,"old");val retired=startRequests(first)
 val toggle=Ui.switches.getValue("引用问 AI")
 repeat(2){toggle(false);toggle(true)}
 check(retired.all{it.client.cancelled} && QuoteAiSettings.isEnabled(pageContext))
 // Controls rendered before the shutdown belong to a retired UI epoch.
 render()
 val second=gateRequests(expected,"new");val current=startRequests(second)
 val states=Memory.slots.values.map{it.value}.filterIsInstance<QuoteAiConnectionUiState>()
 check(states.size==2)
 first.forEach{it.release.countDown()}
 until("old IO finished"){first.all{it.completed.count==0L}}
 yield()
 check(states.all{it.modelLoading && it.testing && it.models.isEmpty()})
 check(states.all{it.modelMessage=="正在拉取模型…" && it.testMessage=="正在测试连接…"})
 check(current.none{it.client.cancelled})
 second.forEach{it.release.countDown()}
 until("replacement results applied"){states.all{!it.modelLoading && !it.testing && it.models.size==1}}
 check(states.single{it.key.baseUrl==expected.baseUrl}.let{it.models==listOf("new-chat-models") && it.testMessage=="new-chat-test"})
 check(states.single{it.key.baseUrl==expected.imageBaseUrl}.let{it.models==listOf("new-image-models") && it.testMessage=="new-image-test"})
 QuoteAiClient.gates.clear();Memory.reset()
 println("PASS same-connection restart: late successes and errors leave the four new requests and their results intact")

 // Valid flat connection fields must never trigger IO when the saved preset table is unreadable.
 pageContext=Context(File(base,"corrupt"),"com.quote.settings.corrupt")
 val corruptPrefs=Store.preferences(pageContext,QuoteAiSettings.PREFS_NAME)
 QuoteAiSettings.save(pageContext,expected);QuoteAiSettings.saveKeywords(pageContext,"#问","#画")
 check(corruptPrefs.edit().putBoolean(QuoteAiSettings.KEY_ENABLE,true).putString(QuoteAiSettings.KEY_PRESETS,"{broken").commit())
 val original=corruptPrefs.all;val count=QuoteAiClient.calls.size
 render();check("重试读取方案" in Ui.actions && Ui.texts.any{"方案读取失败" in it})
 Ui.primary!!.invoke();render();check(Ui.texts.any{"请先重试读取方案" in it})
 action("重试读取方案");requestTitles.forEach{Ui.actions.getValue(it)()}
 delay(800);check(QuoteAiClient.calls.size==count && corruptPrefs.all==original)
 check(corruptPrefs.edit().putString(QuoteAiSettings.KEY_PRESETS,plans).commit())
 action("重试读取方案")
 check("重试读取方案" !in Ui.actions && Ui.values.getValue("方案名称")=="方案 1")
 until("successful retry resumes both fetches"){QuoteAiClient.calls.size==count+2}
 check(QuoteAiClient.calls.drop(count).map{it.image}.toSet()==setOf(true,false))
 Memory.reset()
 println("PASS malformed presets: preserve original bytes, block saves and all requests until successful retry")
}
'''


def main() -> None:
    java, library, standard, json_jar = dependencies()
    coroutines = next(library.glob("kotlinx-coroutines-core-jvm-*.jar"), None)
    if coroutines is None:
        raise RuntimeError("Kotlin toolchain requires existing kotlinx-coroutines-core-jvm")
    fixtures = REPO / "scripts/tests/quote_ai_presets"
    sources = ui_stubs()
    sources["Context.kt"] = (fixtures / "AndroidHost.kt").read_text(encoding="utf-8").replace(
        '    val applicationContext: Context get() = this',
        '    val packageManager = android.content.pm.PackageManager()\n    val applicationContext: Context get() = this')
    sources["Uri.kt"] = (fixtures / "UriHost.kt").read_text(encoding="utf-8")
    sources["FastKV.kt"] = (fixtures / "FastKvHost.kt").read_text(encoding="utf-8")
    sources["QuoteFiles.kt"] = '''package t.mma.hooks.items.quoteai
object QuoteAiFiles {
 data class CacheInfo(
  val totalBytes:Long=0,val reclaimableBytes:Long=0,val protectedBytes:Long=0,
  val activeDirectories:Int=0,val retainedDirectories:Int=0,
  val failedFiles:Int=0,val skippedFiles:Int=0)
 data class CacheClearResult(
  val deletedBytes:Long=0,val remainingBytes:Long=0,val protectedBytes:Long=0,
  val deletedFiles:Int=0,val failedFiles:Int=0,val skippedFiles:Int=0)
 fun cacheInfo(context:android.content.Context):CacheInfo=CacheInfo()
 fun clearCache(context:android.content.Context):CacheClearResult=CacheClearResult()
}
'''
    sources["Main.kt"] = MAIN
    # Only the backup helper needs this unrelated feature's compile-time contract.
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
    with tempfile.TemporaryDirectory(prefix="quote-ai-settings-", dir=temp_root) as directory:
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
        print("Compiling unchanged production quote-AI settings/UI/storage/backup", flush=True)
        subprocess.run([java, "-Xmx512m", "-cp", str(library / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                        "@" + str(argument_file)], check=True, timeout=90)
        runtime = os.pathsep.join(map(str, (classes, standard, json_jar, coroutines)))
        command = [java, "-cp", runtime, "t.mma.ui.miuix.MainKt", str(temporary / "data")]
        subprocess.run(command, check=True, timeout=40)
        subprocess.run([*command, "restart"], check=True, timeout=15)
    assert before == {path: hashlib.sha256(path.read_bytes()).hexdigest() for path in production}
    print("PASS quote-AI production source fingerprints unchanged; no Gradle or network used", flush=True)


if __name__ == "__main__":
    main()
