package t.mma.ui.miuix
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Memory
import java.io.File
import kotlinx.coroutines.*
import t.mma.hooks.items.quoteai.*
import t.mma.preferences.HchatStorage as Store

private var assertions=0
private fun expect(value:Boolean,label:String){assertions++;check(value){label}}
fun main(args:Array<String>)=runBlocking {
 Memory.scope=this;QuoteAiClient.mainThread=Thread.currentThread()
 val context=Context(File(args[0],"presets-ui"),"com.quote.presets.ui")
 val prefs=Store.preferences(context,QuoteAiSettings.PREFS_NAME)
 prefs.edit().putBoolean("enabled",true).commit()
 QuoteAiSettings.saveKeywords(context,"#问","#画")
 val provider=QuoteAiSettingsProvider()
 fun render(){Memory.begin();Ui.clear();QuoteAiMiuixPage(context,provider,{});Memory.end()}
 fun input(name:String,value:String){Ui.inputs.getValue(name)(value);render()}
 fun action(name:String){Ui.actions.getValue(name)();render()}
 fun state()=QuoteAiSettings.loadPresets(context)
 fun globals()=listOf(QuoteAiSettings.keyword(context),QuoteAiSettings.imageKeyword(context),QuoteAiSettings.isEnabled(context).toString())
 val originalGlobals=globals()
 render()
 expect(!Ui.checked.getValue("生成图片去水印"),"watermark defaults false")
 expect(!Ui.switchEnabled.getValue("生成图片去水印"),"unsupported protocol disabled")
 Ui.switches.getValue("生成图片去水印")(true);render()
 expect(!Ui.checked.getValue("生成图片去水印"),"unsupported callback preserves false")
 input("聊天 API 站点","https://chat.example/v1");input("聊天 API 密钥","chat-key");input("聊天模型","chat-one")
 input("图片 API 站点","https://ark.cn-beijing.volces.com/api/v3");input("图片 API 密钥","image-key");input("图片模型","seedream")
 render();expect(Ui.switchEnabled.getValue("生成图片去水印"),"official host effective Ark enabled")
 Ui.switches.getValue("生成图片去水印")(true);render()
 expect(!QuoteAiSettings.load(context).imageRemoveWatermark,"watermark switch stays draft")
 input("方案名称","方案一");Ui.primary!!.invoke();render()
 expect(state().presets.size==1 && QuoteAiSettings.load(context).imageRemoveWatermark,"save complete first preset watermark")
 val first=state().presets.single()
 // A global keyword commit failure must occur before any preset replacement.
 val beforeFailedSave=prefs.all
 input("聊天模型","FAILED-SAVE-MODEL")
 io.fastkv.FastKV.failName=QuoteAiSettings.PREFS_NAME;io.fastkv.FastKV.failOnce=true
 Ui.primary!!.invoke();render()
 expect(prefs.all==beforeFailedSave && QuoteAiSettings.load(context)==first.config,"failed keyword precommit leaves preset untouched")
 input("聊天模型",first.config.model)
 Ui.choiceActions.getValue("图片协议")("gemini");render()
 expect(!Ui.switchEnabled.getValue("生成图片去水印") && Ui.checked.getValue("生成图片去水印"),"unsupported protocol retains saved watermark draft value")
 Ui.switches.getValue("生成图片去水印")(false);render()
 expect(Ui.checked.getValue("生成图片去水印"),"disabled unsupported callback preserves prior true")
 Ui.choiceActions.getValue("图片协议")("ark_images");render()
 for(i in 2..5){action("另存为新方案");input("方案名称","方案$i");input("聊天模型","model-$i");Ui.primary!!.invoke();render()}
 expect(state().presets.size==5,"five saved through full page")
 val beforeFull=prefs.all
 action("另存为新方案")
 expect(prefs.all==beforeFull && Ui.texts.any{"最多保存五套" in it},"sixth draft rejected without replacement")
 input("聊天模型","edited-five");Ui.primary!!.invoke();render()
 expect(state().presets.size==5 && state().presets.last().config.model=="edited-five","update selected at capacity")
 expect(state().presets.first().id==first.id,"stable original identity")
 expect(Ui.icons.size==5 && state().presets.all{"删除方案：${it.name}" in Ui.icons},"all entries have independent delete icon")
 Ui.icons.getValue("删除方案：方案一")();render()
 expect("确认删除整套方案" in Ui.actions,"icon opens confirmation")
 action("取消删除");expect(state().presets.size==5,"cancel keeps all entries")
 input("聊天模型","unsaved-draft")
 Ui.icons.getValue("删除方案：方案一")();render();action("确认删除整套方案")
 expect(state().presets.size==4 && Ui.values["聊天模型"]=="unsaved-draft","inactive delete preserves active unsaved draft")
 expect(QuoteAiSettings.load(context).model=="edited-five","inactive delete preserves saved active flat config")
 val next=state().presets[1]
 action(state().presets.first().name)
 expect(Ui.values["聊天模型"]==state().presets.first().config.model,"switch applies whole saved config")
 val active=state().presets.first()
 Ui.icons.getValue("删除方案：${active.name}")();render();action("确认删除整套方案")
 expect(state().activeId==next.id && QuoteAiSettings.load(context)==next.config,"active deletion selects original next")
 expect(globals()==originalGlobals,"preset save switch delete leave globals isolated")
 // Same-connection plans must still retire pending work and old picker callbacks.
 val a=state().presets.first();val b=state().presets.last()
 action(a.name)
 val gate=QuoteAiClient.Gate();QuoteAiClient.gates["models"+a.config.baseUrl]=gate
 action("拉取聊天模型")
 withTimeout(3000){while(gate.started.count!=0L)yield()}
 val retired=QuoteAiClient.calls.last{it.operation=="models" && !it.image}
 action("选择聊天模型")
 input("聊天模型","picker-draft")
 val oldPicker=Ui.inputs.getValue("聊天模型")
 Ui.back!!.invoke();render();action(b.name)
 expect(retired.client.cancelled,"equal connection switch cancels client immediately")
 oldPicker("STALE-PICKER");render()
 expect(Ui.values["聊天模型"]==b.config.model,"retired picker epoch cannot mutate new preset")
 gate.release.countDown();QuoteAiClient.gates.clear()
 yield();render()
 // Backup full JSON + independent watermark field, restore exact complete state.
 val savedState=state();val zip=File(args[0],"ui-presets.zip")
 HchatConfigBackup.exportToUri(context,Uri(zip))
 val restored=Context(File(args[0],"restored"),"com.quote.presets.restored")
 HchatConfigBackup.importFromUri(restored,Uri(zip))
 expect(QuoteAiSettings.loadPresets(restored)==savedState,"backup all complete preset IDs configs")
 expect(QuoteAiSettings.load(restored).imageRemoveWatermark,"backup watermark true")
 // Reloading the same selected preset resets request identity and schedules fresh models.
 val reloadTarget=state().presets.first{it.id==state().activeId}
 val previousCalls=QuoteAiClient.calls.count{it.operation=="models" && !it.image}
 action(reloadTarget.name)
 withTimeout(3000){while(QuoteAiClient.calls.count{it.operation=="models" && !it.image}<=previousCalls)yield()}
 expect(QuoteAiClient.calls.count{it.operation=="models" && !it.image}>previousCalls,"same preset reload refetches models")
 // Normal summaries carry just the useful bytes; exceptional states stay short and truthful.
 expect(quoteAiCacheSummary(QuoteAiFiles.CacheInfo())=="暂无缓存","empty summary hides all zero-byte and zero-task counters")
 expect(quoteAiCacheSummary(QuoteAiFiles.CacheInfo(totalBytes=4096,reclaimableBytes=4096))=="用量 4.0 KiB · 可清理 4.0 KiB","ordinary summary contains only usage and reclaimable bytes")
 expect(quoteAiCacheSummary(QuoteAiFiles.CacheInfo(totalBytes=4096,reclaimableBytes=1024,protectedBytes=3072,activeDirectories=2,retainedDirectories=1))=="用量 4.0 KiB · 可清理 1.0 KiB · 含受保护图片","nonzero protection adds one short hint without counters")
 expect(quoteAiCacheSummary(QuoteAiFiles.CacheInfo(activeDirectories=1,retainedDirectories=1))=="暂无缓存","empty task directories do not add zero-byte protection noise")
 expect(quoteAiCacheSummary(QuoteAiFiles.CacheInfo(failedFiles=1))=="用量读取异常 · 部分读取失败，可重试","failed metadata is not misreported as empty")
 expect(quoteAiCacheSummary(QuoteAiFiles.CacheInfo(skippedFiles=1))=="用量读取异常 · 部分已跳过，可重试","skipped metadata is not misreported as empty")
 expect(quoteAiCacheSummary(QuoteAiFiles.CacheInfo(totalBytes=31,reclaimableBytes=31,failedFiles=1,skippedFiles=2))=="用量 31 B · 可清理 31 B · 部分读取失败或跳过，可重试","partial totals keep one combined warning")
 val clearResult=QuoteAiFiles.CacheClearResult(deletedBytes=72,deletedFiles=2)
 val emptyInfo=QuoteAiFiles.CacheInfo()
 expect(quoteAiCacheClearFeedback(clearResult,emptyInfo)=="已释放 72 B","successful clear feedback contains only actual released bytes")
 expect(quoteAiCacheClearFeedback(clearResult.copy(failedFiles=1),emptyInfo)=="已释放 72 B；部分清理失败，可重试","partial deletion failure preserves actual bytes")
 expect(quoteAiCacheClearFeedback(clearResult.copy(skippedFiles=1),emptyInfo)=="已释放 72 B；部分已跳过，可重试","partial deletion skip adds no zero failure counter")
 expect(quoteAiCacheClearFeedback(clearResult.copy(failedFiles=1,skippedFiles=1),emptyInfo)=="已释放 72 B；部分清理失败或跳过，可重试","combined deletion issue stays one short warning")
 expect(quoteAiCacheClearFeedback(clearResult,emptyInfo.copy(failedFiles=1))=="已释放 72 B；用量读取异常，可刷新","post-clear metadata fault is distinct from deletion failure")
 action("刷新缓存用量")
 withTimeout(3000){while(true){yield();render();if(!Ui.summaries.getValue("清理本地缓存").contains("正在处理"))break}}
 expect(Ui.summaries.getValue("清理本地缓存")=="暂无缓存","real empty cache row is concise")
 expect(Ui.texts.any{it=="仅清理引用问 AI 的闲置图片，保留处理中、待确认及发送保护图片。"},"persistent cache help is one short sentence")
 expect(Ui.texts.none{"无需等待 24 小时" in it || "后台自动清理" in it},"persistent cache card omits long policy explanation")
 // Cache page drives real cache IO, leases and byte counters rather than a fake result.
 val activeDir=QuoteAiFiles.create(context);File(activeDir,"active.png").writeBytes(ByteArray(23))
 val retained=QuoteAiFiles.create(context);File(retained,"recent.png").writeBytes(ByteArray(29));QuoteAiFiles.release(retained,retainForSend=true)
 val idle=QuoteAiFiles.create(context);File(idle,"cancelled.png").writeBytes(ByteArray(31));QuoteAiFiles.release(idle)
 val expired=File(context.cacheDir,"Hchat_quote_ai/expired-old").apply{mkdirs()}
 val oldTime=System.currentTimeMillis()-3L*24*60*60*1000
 File(expired,"expired.png").apply{writeBytes(ByteArray(41));setLastModified(oldTime)};expired.setLastModified(oldTime)
 action("刷新缓存用量")
 withTimeout(3000){while(true){yield();render();if(!Ui.summaries.getValue("清理本地缓存").contains("正在处理"))break}}
 expect(Ui.summaries.getValue("清理本地缓存")=="用量 124 B · 可清理 72 B · 含受保护图片","real cache usage and reclaimable bytes add only a short protection hint")
 action("清理本地缓存");expect("确认清理缓存" in Ui.actions,"clear requires page confirmation")
 expect(Ui.texts.any{"立即清理闲置缓存" in it && "发送未满 24 小时" in it},"confirmation explains immediate cleanup and asynchronous send protection on demand")
 action("取消清理");expect(File(expired,"expired.png").exists(),"cancel leaves bytes")
 action("清理本地缓存");action("确认清理缓存")
 withTimeout(3000){while(true){yield();render();if(!Ui.summaries.getValue("清理本地缓存").contains("正在处理"))break}}
 expect(File(activeDir,"active.png").length()==23L && File(retained,"recent.png").length()==29L,"active and recent bytes protected")
 expect(!expired.exists() && !idle.exists(),"expired and recent cancelled directories really removed")
 expect(Toast.shown.last()=="已释放 72 B","clear shows short actual released-byte feedback")
 expect(Ui.summaries.getValue("清理本地缓存")=="用量 52 B · 可清理 0 B · 含受保护图片","successful clear rereads remaining cache without accumulating result text")
 action("刷新缓存用量")
 withTimeout(3000){while(true){yield();render();if(!Ui.summaries.getValue("清理本地缓存").contains("正在处理"))break}}
 expect(Ui.summaries.getValue("清理本地缓存")=="用量 52 B · 可清理 0 B · 含受保护图片","refresh retains current accounting rather than stale clear feedback")
 QuoteAiFiles.release(activeDir)
 Ui.switches.getValue("引用问 AI")(false);render()
 expect("清理本地缓存" in Ui.actions && Ui.primary==null,"disabled page retains cache tools")
 Ui.switches.getValue("引用问 AI")(true);render()
 // Metadata/list failures are rendered truthfully and can recover without replacing settings.
 val cacheRoot=File(context.cacheDir,"Hchat_quote_ai")
 expect(activeDir.deleteRecursively() && retained.deleteRecursively() && cacheRoot.delete(),"remove only verified empty fixture cache tree")
 cacheRoot.writeText("wrong-type-root")
 action("刷新缓存用量")
 withTimeout(3000){while(true){yield();render();if(!Ui.summaries.getValue("清理本地缓存").contains("正在处理"))break}}
 expect(Ui.summaries.getValue("清理本地缓存")=="用量读取异常 · 部分读取失败，可重试","root IO fault is a short truthful warning instead of empty cache")
 action("清理本地缓存");action("确认清理缓存")
 withTimeout(3000){while(true){yield();render();if(!Ui.summaries.getValue("清理本地缓存").contains("正在处理"))break}}
 expect(Toast.shown.last()=="已释放 0 B；部分清理失败，可重试","clear failure reports real released bytes and one retry hint")
 expect(Ui.summaries.getValue("清理本地缓存")=="用量读取异常 · 部分读取失败，可重试","failed clear still refreshes the cache read state")
 expect(cacheRoot.delete(),"remove verified wrong-type fixture root")
 action("清理本地缓存");action("确认清理缓存")
 withTimeout(3000){while(true){yield();render();if(!Ui.summaries.getValue("清理本地缓存").contains("正在处理"))break}}
 expect(Toast.shown.last()=="已释放 0 B" && Ui.summaries.getValue("清理本地缓存")=="暂无缓存","cache retry recovers to a concise empty row and actual zero feedback")
 while(state().presets.isNotEmpty()){
  val victim=state().presets.first();Ui.icons.getValue("删除方案：${victim.name}")();render();action("确认删除整套方案")
 }
 expect(QuoteAiSettings.load(context)==QuoteAiConfig(),"delete all clears all runtime connection fields")
 expect(state()==QuoteAiPresetState(emptyList(),null) && globals()==originalGlobals,"explicit empty state and untouched globals")
 // Broken preset JSON is preserved and retry recovers after external restoration.
 Memory.reset();val corrupt="{broken SECRET-API-KEY";prefs.edit().putString("presets_json",corrupt).commit();render()
 expect("重试读取方案" in Ui.actions,"broken data offers retry")
 expect(prefs.getString("presets_json",null)==corrupt,"broken original bytes kept")
 t.mma.utils.HLog.events.clear()
 action("重试读取方案")
 expect(t.mma.utils.HLog.events.single()==("[Hchat:QuoteAi] 读取方案失败" to null),"damaged JSON error logs only fixed string without Throwable or secret")
 prefs.edit().putString("presets_json","{\"schemaVersion\":1,\"presets\":[],\"activeId\":null}").commit()
 action("重试读取方案");expect("方案名称" in Ui.inputs && "重试读取方案" !in Ui.actions,"retry restores usable page")
 Memory.reset()
 println("PASS new production presets/watermark/cache UI checks=$assertions; real whole-page callbacks, production settings/storage/backup/cache IO")
}
