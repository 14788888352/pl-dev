"""Run production archive and storage with file-backed host stubs, no Gradle/device."""
from pathlib import Path
import subprocess,tempfile,os
repo=Path(__file__).resolve().parents[3]
lib=Path(os.environ.get('KOTLIN_LIB_DIR','/tmp/pl-kotlin-libs'));stdlib=next(lib.glob('kotlin-stdlib-[0-9]*.jar'))
jsonjar=Path(os.environ.get('JSON_JAR','/tmp/backup-json.jar'))
assert jsonjar.exists(), 'Set JSON_JAR to org.json:json:20240303 (Maven Central)'
sources={
'Context.kt':'''package android.content
import java.io.File
import android.net.Uri
open class Context(val dataDir:File,val packageName:String="com.test") {
 val applicationContext:Context get()=this
 val filesDir=File(dataDir,"files").apply{mkdirs()}
 val cacheDir=File(dataDir,"cache").apply{mkdirs()}
 companion object {const val MODE_PRIVATE=0}
 val legacy=mutableMapOf<String,SharedPreferences>()
 fun getSharedPreferences(n:String,m:Int):SharedPreferences=legacy.getOrPut(n){io.fastkv.FastKV(n)}
 val contentResolver=Resolver()
}
class Resolver{fun openOutputStream(u:Uri,m:String)=u.file.outputStream();fun openInputStream(u:Uri)=u.file.inputStream()}
interface SharedPreferences {
 val all:Map<String,Any?>
 fun edit():Editor
 fun contains(k:String)=all.containsKey(k)
 fun getString(k:String,d:String?):String?=all[k] as? String?:d
 fun getBoolean(k:String,d:Boolean):Boolean=all[k] as? Boolean?:d
 fun getInt(k:String,d:Int):Int=all[k] as? Int?:d
 fun getLong(k:String,d:Long):Long=all[k] as? Long?:d
 fun getFloat(k:String,d:Float):Float=all[k] as? Float?:d
 fun registerOnSharedPreferenceChangeListener(listener:OnSharedPreferenceChangeListener){}
 fun interface OnSharedPreferenceChangeListener {fun onSharedPreferenceChanged(prefs:SharedPreferences,key:String?)}
 interface Editor {
 fun clear():Editor
 fun remove(k:String):Editor
 fun putBoolean(k:String,v:Boolean):Editor
 fun putInt(k:String,v:Int):Editor
 fun putLong(k:String,v:Long):Editor
 fun putFloat(k:String,v:Float):Editor
 fun putString(k:String,v:String?):Editor
 fun putStringSet(k:String,v:Set<String>?):Editor
 fun commit():Boolean
 fun apply(){commit()}
 }
}
''',
'Uri.kt':'''package android.net
class Uri(val file:java.io.File,val scheme:String="content")
''',
'Graphics.kt':'''package android.graphics
class Bitmap {
 enum class Config { ARGB_8888 }
 val allocationByteCount=0
 fun recycle(){}
}
object BitmapFactory {
 class Options {
  var inJustDecodeBounds=false;var outWidth=0;var outHeight=0;var inSampleSize=1
  var inPreferredConfig:Bitmap.Config?=null;var inScaled=false
 }
 fun decodeFileDescriptor(fd:java.io.FileDescriptor,padding:Any?,options:Options):Bitmap?=
  error("Backup must preserve the original image without decoding it")
}
''',
'Log.kt':'''package t.mma.utils
object HLog{fun e(s:String,t:Throwable?=null){}}
''',
'FastKV.kt':'''package io.fastkv
import android.content.SharedPreferences
import java.io.File
class FastKV(val name:String):SharedPreferences {
 companion object{val stores=mutableMapOf<String,FastKV>();var failName="";var failOnce=false}
 val values=linkedMapOf<String,Any?>()
 val listeners=mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()
 override fun registerOnSharedPreferenceChangeListener(listener:SharedPreferences.OnSharedPreferenceChangeListener){listeners.add(listener)}
 override val all get()=values.toMap()
 fun close(){}
 class Builder(val path:String,val name:String){fun build():FastKV {
 File(path,"$name.kva").apply{parentFile.mkdirs();createNewFile()}
 return stores.getOrPut("$path/$name"){FastKV(name)}
 }}
 override fun edit()=object:SharedPreferences.Editor {
 val next=values.toMutableMap()
 override fun clear()=apply{next.clear()}
 override fun remove(k:String)=apply{next.remove(k)}
 override fun putBoolean(k:String,v:Boolean)=apply{next[k]=v}
 override fun putInt(k:String,v:Int)=apply{next[k]=v}
 override fun putLong(k:String,v:Long)=apply{next[k]=v}
 override fun putFloat(k:String,v:Float)=apply{next[k]=v}
 override fun putString(k:String,v:String?)=apply{next[k]=v}
 override fun putStringSet(k:String,v:Set<String>?)=apply{next[k]=v}
 override fun commit():Boolean{if(failOnce&&name==failName){failOnce=false;return false};val changed=(values.keys+next.keys).filter{values[it]!=next[it]};values.clear();values.putAll(next);for(k in changed)for(listener in listeners.toList())listener.onSharedPreferenceChanged(this@FastKV,k);return true}
 }
}
''',
'Main.kt':'''package t.mma.ui.miuix
import android.content.Context
import android.net.Uri
import t.mma.preferences.HchatStorage as Store
import t.mma.hooks.items.conversationlistbeauty.ConversationListBeautySettings as ListSettings
import t.mma.hooks.items.voicepreview.VoicePreviewSettings as PanelSettings
import t.mma.hooks.items.floatingfooter.FooterConfig
import t.mma.hooks.items.globalbackground.GlobalBackgroundSettings as Background
import t.mma.hooks.items.globalbackground.GlobalBackgroundStore
import t.mma.hooks.items.groupbar.*
import t.mma.hooks.items.quoteai.QuoteAiSettings
import t.mma.hooks.items.mentionextension.MentionSelectionMemory as Memory
import io.fastkv.FastKV
import java.io.File
import java.util.zip.*
import org.json.*
private fun checkQuoteLongPress(base:File){
 val source=Context(File(base,"quote"),"com.quote")
 val target=Context(File(base,"quote-out"),"com.quote.out")
 val quote=Store.preferences(source,QuoteAiSettings.PREFS_NAME)
 val restored=Store.preferences(target,QuoteAiSettings.PREFS_NAME)
 check(quote.edit().putBoolean("enabled",true).putString("keyword","#旧助手").commit())
 val oldQuote=quote.all
 val oldZip=File(base,"quote-old.zip")
 check(!QuoteAiSettings.longPressEnabled(source) && quote.all==oldQuote)
 check(HchatConfigBackup.exportToUri(source,Uri(oldZip)).items==2)
 val zip=File(base,"quote.zip")
 for(master in listOf(true,false))for(longPress in listOf(false,true)){
  check(quote.edit().putBoolean(QuoteAiSettings.KEY_ENABLE,master).commit())
  QuoteAiSettings.setLongPressEnabled(source,longPress)
  val result=HchatConfigBackup.exportToUri(source,Uri(zip))
  check(result.stores==1 && result.items==3)
  ZipFile(zip).use { archive ->
   val prefs=JSONObject(archive.getInputStream(archive.getEntry("config.json")).bufferedReader().readText()).getJSONObject("prefs")
   val toggle=prefs.getJSONObject("Hchat_quote_ai_config").getJSONObject("quote_ai_long_press")
   check(toggle.getString("type")=="boolean" && toggle.getBoolean("value")==longPress)
  }
  HchatConfigBackup.importFromUri(target,Uri(zip))
  check(restored.all==quote.all && QuoteAiSettings.isEnabled(target)==master && QuoteAiSettings.longPressEnabled(target)==longPress)
 }
 HchatConfigBackup.importFromUri(target,Uri(oldZip))
 check(restored.all==oldQuote && QuoteAiSettings.isEnabled(target) && !QuoteAiSettings.longPressEnabled(target))
 println("PASS quote AI: all four master/long-press switch combinations in a single store, legacy ZIP defaults long press off")
}
private fun checkBackgroundAndFooter(base:File){
 val source=Context(File(base,"appearance"),"com.appearance")
 val target=Context(File(base,"appearance-out"),"com.appearance.out")
 val background=Background.preferences(source)
 val footerName="Hchat_floating_footer_config"
 val footer=Store.preferences(source,footerName)
 val restored=Background.preferences(target)
 val restoredFooter=Store.preferences(target,footerName)
 val imageDir=Store.resourceDirectory(source,"global_background")
 val image=File(imageDir,"global_background.png")
 val bytes=java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=")
 image.writeBytes(bytes)
 File(imageDir,"pending.tmp").writeText("in progress")
 File(imageDir,"pending.import").writeText("in progress")
 check(!GlobalBackgroundStore.hasImage(source) && !GlobalBackgroundStore.hasImage(target))
 val caches=listOf("Hchat_global_background_method_cache","Hchat_background_beauty_method_cache",
  "Hchat_floating_footer_method_cache","Hchat_floating_footer_method_cache_v2")
 // Exercise name-based exclusion even when the runtime has not registered the stores yet.
 for (name in caches) {
  check(Store.preferences(source,name).edit().putString("method","source").commit())
  check(Store.preferences(target,name).edit().putString("method","local").commit())
 }
 val names=setOf("Hchat_global_background_config",footerName)
 check(Store.backupPreferenceNames(source)==names)
 val archive=File(base,"appearance.zip")
 for (enabled in listOf(true,false)) {
  check(background.edit().putBoolean("enable",enabled).putBoolean("disable_chat_background_dimming",!enabled)
   .putInt("global_bg_opacity",47).putBoolean("global_bg_transparent_status_bar",enabled)
   .putString("global_bg_uri",image.name).putInt("revision",19).commit())
  check(footer.edit().putBoolean("enabled",enabled).putBoolean("floating_chat_footer_panel_above",!enabled)
   .putInt("floating_chat_footer_corner_radius",29).putInt("floating_chat_footer_side_margin",13)
   .putInt("floating_chat_footer_bottom_gap",7).putInt("floating_chat_footer_elevation",9).commit())
  check(GlobalBackgroundStore.hasImage(source))
  val result=HchatConfigBackup.exportToUri(source,Uri(archive))
  check(result==HchatConfigBackup.Result(2,12,1))
  ZipFile(archive).use { zip ->
   val manifest=JSONObject(zip.getInputStream(zip.getEntry("config.json")).bufferedReader().use { it.readText() })
   check(manifest.getJSONObject("prefs").keys().asSequence().toSet()==names)
   val path="resources/global_background/global_background.png"
   check(manifest.getJSONArray("resources").getString(0)==path)
   check(zip.getInputStream(zip.getEntry("resources/$path")).use { it.readBytes() }.contentEquals(bytes))
  }
  check(HchatConfigBackup.importFromUri(target,Uri(archive))==result)
  check(restored.all==background.all && restoredFooter.all==footer.all)
  check(Background.enabled(target)==enabled && Background.dimmingDisabled(target)==!enabled)
  check(restored.getBoolean(Background.KEY_STATUS,!enabled)==enabled)
  check(Background.opacity(restored)==47 && Background.revision(restored)==19)
  check(GlobalBackgroundStore.hasImage(target))
  check(File(Store.resourceDirectory(target,Background.DIRECTORY),Background.FILE_NAME).readBytes().contentEquals(bytes))
  check(FooterConfig.read(restoredFooter.all)==FooterConfig(enabled,!enabled,29,13,7,9))
  for (name in caches) check(Store.preferences(target,name).getString("method",null)=="local")
 }
 // Older backups carrying a cache must be rejected before changing the local descriptor.
 val old=File(base,"appearance-old.json")
 val entry=JSONObject().put("method",JSONObject().put("type","string").put("value","external"))
 for (name in caches) {
  old.writeText(JSONObject().put("format","HchatConfigBackup").put("version",1)
   .put("prefs",JSONObject().put(name,entry)).toString())
  check(runCatching { HchatConfigBackup.importFromUri(target,Uri(old)) }.isFailure)
  check(Store.preferences(target,name).getString("method",null)=="local")
 }
 println("PASS global background + floating footer: 12 settings and exact image ZIP round trip; temporary files and method caches excluded")
}
 private fun checkVoiceArtwork(base:File){
  val source=Context(File(base,"voice-artwork-source"),"com.voice.artwork.source")
  val target=Context(File(base,"voice-artwork-target"),"com.voice.artwork.target")
  val settings=Store.preferences(source,PanelSettings.PREFS_NAME)
  settings.edit().putString(PanelSettings.KEY_FLOATING_STYLE,"record")
   .putString(PanelSettings.KEY_FLOATING_ARTWORK,"picture-revision").commit()
  val bytes=java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=")
  File(Store.resourceDirectory(source,"voice_floating"),"record.png").writeBytes(bytes)
  val work=File(source.cacheDir,"hchat_voice_artwork").apply{mkdirs()}
  File(work,"record.import").writeText("uncommitted source")
  File(work,"record.tmp").writeText("uncommitted PNG")
  val archive=File(base,"voice-artwork.zip")
  val result=HchatConfigBackup.exportToUri(source,Uri(archive))
  check(result==HchatConfigBackup.Result(1,2,1))
  ZipFile(archive).use { zip ->
   val manifest=JSONObject(zip.getInputStream(zip.getEntry("config.json")).bufferedReader().use{it.readText()})
   check(manifest.getJSONArray("resources").getString(0)=="resources/voice_floating/record.png")
   check(zip.getInputStream(zip.getEntry("resources/resources/voice_floating/record.png")).use{it.readBytes()}.contentEquals(bytes))
   check(zip.entries().asSequence().none{it.name.endsWith(".import")||it.name.endsWith(".tmp")})
  }
  check(HchatConfigBackup.importFromUri(target,Uri(archive))==result)
   check(Store.preferences(target,PanelSettings.PREFS_NAME).all==settings.all)
   check(File(Store.resourceDirectory(target,"voice_floating"),"record.png").readBytes().contentEquals(bytes))
   println("PASS voice record artwork: production archive preserves exact PNG/style/revision and excludes picker cache staging")
   val gif=java.util.Base64.getDecoder().decode("R0lGODlhAQABAIAAAAAAAP///ywAAAAAAQABAAACAUwALAAAAAABAAEAAAIBTAA7")
   File(Store.resourceDirectory(source,"voice_floating"),"record.png").writeBytes(gif)
   settings.edit().putString(PanelSettings.KEY_FLOATING_ARTWORK,"gif-revision").commit()
   check(HchatConfigBackup.exportToUri(source,Uri(archive))==result)
   check(HchatConfigBackup.importFromUri(target,Uri(archive))==result)
   check(File(Store.resourceDirectory(target,"voice_floating"),"record.png").readBytes().contentEquals(gif))
   check(Store.preferences(target,PanelSettings.PREFS_NAME).all==settings.all)
   println("PASS voice record GIF: production archive round trip retains complete two-frame bytes at legacy .png path and exact revision")
 }
 private fun checkTiantianMusic(base:File){
  // This fixture owns every file and preference below; never inspect user/script data.
  val source=Context(File(base,"tiantian-source"),"com.tiantian.source")
  val target=Context(File(base,"tiantian-target"),"com.tiantian.target")
  val returned=Context(File(base,"tiantian-returned"),"com.tiantian.returned")
  val name="Hchat_tiantian_music_config"
  val prefs=Store.preferences(source,name)
  val restored=Store.preferences(target,name)
  val key="tiantian_legacy_api_key_music"
  val display="geek_voice_display_duration_enabled"
  val minimum="geek_voice_display_duration_min"
  val maximum="geek_voice_display_duration_max"
  val title="geek_fake_card_title"
  val artist="geek_fake_card_artist"
  val covers="geek_fake_card_cover_urls"
  check(!prefs.contains(key) && prefs.getString(key,"")=="")
  check(prefs.getBoolean(display,true) && prefs.getString(minimum,"3")=="3" && prefs.getString(maximum,"10")=="10")
  // Synthetic PCM bytes, not a recording/song; archive must preserve every byte.
  val pcm=ByteArray(256){index -> (index*37).toByte()}
  val bytes=java.nio.ByteBuffer.allocate(44+pcm.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
   .put("RIFF".toByteArray(Charsets.US_ASCII)).putInt(36+pcm.size)
   .put("WAVEfmt ".toByteArray(Charsets.US_ASCII)).putInt(16).putShort(1.toShort()).putShort(1.toShort())
   .putInt(8000).putInt(8000).putShort(1.toShort()).putShort(8.toShort())
   .put("data".toByteArray(Charsets.US_ASCII)).putInt(pcm.size).put(pcm).array()
  val resource="resources/tiantian_music/声音管理自定义/fixture.wav"
  val audio=File(Store.resourceDirectory(source,"tiantian_music"),"声音管理自定义/fixture.wav")
  audio.parentFile.mkdirs();audio.writeBytes(bytes)
  for(extension in listOf("tmp","import","part")) File(audio.parentFile,"fixture.$extension").writeText("unfinished audio")
  val work=File(source.cacheDir,"hchat_tiantian_music").apply{mkdirs()}
  val cacheFiles=listOf("plugin/sound_payload.java","plugin/sound_tools_compat.java","plugin/sound-clip-helper.dex",
   "plugin/sound_payload.java.tmp","audio/download.wav","audio/preview.wav","audio/converted.silk")
  for(relative in cacheFiles) File(work,relative).apply{parentFile.mkdirs();writeText("synthetic cache: $relative")}
  Store.runtimePreferences(source,"Hchat_tiantian_music_test_runtime").edit().putString("task","source cache").commit()
  val targetCache=File(target.cacheDir,"hchat_tiantian_music/audio/local.wav").apply{parentFile.mkdirs();writeText("local cache remains")}
  val zip=File(base,"tiantian.zip")

  fun checkArchive(file:File,expected:Map<String,Any?>){
   ZipFile(file).use { archive ->
    check(archive.entries().asSequence().map{it.name}.toSet()==setOf("config.json","resources/$resource"))
    val manifest=JSONObject(archive.getInputStream(archive.getEntry("config.json")).bufferedReader().use{it.readText()})
    val stores=manifest.getJSONObject("prefs")
    check(stores.keys().asSequence().toSet()==setOf(name))
    val entries=stores.getJSONObject(name)
    check(entries.keys().asSequence().toSet()==expected.keys)
    for((entry,value) in expected){
     val encoded=entries.getJSONObject(entry)
     when(value){
      is String -> check(encoded.getString("type")=="string" && encoded.getString("value")==value)
      is Boolean -> check(encoded.getString("type")=="boolean" && encoded.getBoolean("value")==value)
      is Int -> check(encoded.getString("type")=="int" && encoded.getInt("value")==value)
      is Long -> check(encoded.getString("type")=="long" && encoded.getLong("value")==value)
      is Float -> check(encoded.getString("type")=="float" && encoded.getDouble("value").toFloat()==value)
      else -> error("Unexpected fixture value")
     }
    }
    val resources=manifest.getJSONArray("resources")
    check(resources.length()==1 && resources.getString(0)==resource)
    check(archive.getInputStream(archive.getEntry("resources/$resource")).use{it.readBytes()}.contentEquals(bytes))
   }
  }

  // An absent credential stays absent, not materialized from the script default.
  check(HchatConfigBackup.exportToUri(source,Uri(zip))==HchatConfigBackup.Result(1,0,1))
  checkArchive(zip,emptyMap())
  check(HchatConfigBackup.importFromUri(target,Uri(zip))==HchatConfigBackup.Result(1,0,1))
  check(restored.all.isEmpty() && !restored.contains(key) && restored.getString(key,"")=="")
  check(restored.getBoolean(display,true) && restored.getString(minimum,"3")=="3" && restored.getString(maximum,"10")=="10")
  val restoredAudio=File(Store.resourceDirectory(target,"tiantian_music"),"声音管理自定义/fixture.wav")
  check(restoredAudio.readBytes().contentEquals(bytes))
  for(enabled in listOf(false,true)){
   check(prefs.edit().putString(key,"").putBoolean(display,enabled)
    .putString(minimum,"3").putString(maximum,"60").putString(title,"自造标题\\\"\\n雪")
    .putString(artist,"").putString(covers,"https://fixture.invalid/cover.png")
    .putInt("typed_int",42).putLong("typed_long",1234567890123L).putFloat("typed_float",1.25f).commit())
   val expected=prefs.all
   val result=HchatConfigBackup.Result(1,expected.size,1)
   check(Store.backupPreferenceNames(source)==setOf(name))
   check(HchatConfigBackup.exportToUri(source,Uri(zip))==result)
   checkArchive(zip,expected)
   check(restored.edit().putString(key,"local-value").putString("stale","remove on restore").commit())
   restoredAudio.writeBytes(byteArrayOf(0))
   check(HchatConfigBackup.importFromUri(target,Uri(zip))==result)
   check(restored.all==expected && restored.contains(key) && restored.getString(key,null)=="")
   check(restored.getBoolean(display,!enabled)==enabled)
   check(restored.getString(minimum,"")=="3" && restored.getString(maximum,"")=="60")
   check(restored.getInt("typed_int",0)==42 && restored.getLong("typed_long",0L)==1234567890123L && restored.getFloat("typed_float",0f)==1.25f)
   check(restoredAudio.readBytes().contentEquals(bytes))
   val roundTrip=File(base,"tiantian-return.zip")
   check(HchatConfigBackup.exportToUri(target,Uri(roundTrip))==result)
   checkArchive(roundTrip,expected)
   check(HchatConfigBackup.importFromUri(returned,Uri(roundTrip))==result)
   check(Store.preferences(returned,name).all==expected)
   check(File(Store.resourceDirectory(returned,"tiantian_music"),"声音管理自定义/fixture.wav").readBytes().contentEquals(bytes))
  }
  check(targetCache.readText()=="local cache remains")
  for(relative in cacheFiles) check(!File(target.cacheDir,"hchat_tiantian_music/$relative").exists())
  for(extension in listOf("tmp","import","part")) check(!File(restoredAudio.parentFile,"fixture.$extension").exists())
  check(!File(returned.cacheDir,"hchat_tiantian_music").exists())
  println("PASS Tiantian music: auto-discovered config, boolean/int/long/float and numeric strings, absent/empty credential defaults, exact synthetic WAV bytes over two ZIP round trips; script/audio cache and pending resources excluded")
 }
 private fun checkListAndGroups(source:Context,target:Context,archive:File){
  // Re-save a restored legacy group list using the current typed format and user options.
  GroupBarStore.prefs(source).edit().putString(GroupBarStore.GROUPS,
   JSONArray().put(JSONObject().put("id","custom_1").put("name","家人").put("enabled",true)
    .put("members",JSONArray().put("friend").put("room@chatroom")))
    .put(JSONObject().put("id","all").put("name","全部").put("enabled",true)).toString()).commit()
  val legacy=GroupBarStore.load(source)
  check(legacy==listOf(ChatGroup("custom_1","家人",listOf("friend","room@chatroom")),ChatGroup(ALL_TAB_ID)))
 val groups=legacy+ChatGroup("wekit_group_unread",type=GroupType.PRESET_UNREAD)+
  ChatGroup("wekit_group_custom_2","工作",type=GroupType.SQL,whereClause="r.unReadCount > 1")
 GroupBarStore.save(source,groups)
 val bar=GroupBarStore.prefs(source)
 check(bar.edit().putBoolean(GroupBarStore.PIN,false).putBoolean(GroupBarStore.SWIPE,false)
  .putBoolean(GroupBarStore.REMEMBER,true).putBoolean(GroupBarStore.UNREAD,false)
  .putBoolean(GroupBarStore.OFFICIAL,true).commit())
 val list=Store.preferences(source,ListSettings.PREFS_NAME)
 val restoredList=Store.preferences(target,ListSettings.PREFS_NAME)
 check(list.edit().putBoolean("enable",true).putBoolean("island_layout",false)
  .putBoolean("unread_highlight",true).putBoolean("divider",true).commit())
 HchatConfigBackup.exportToUri(source,Uri(archive))
 HchatConfigBackup.importFromUri(target,Uri(archive))
 check(GroupBarStore.prefs(target).all==bar.all && GroupBarStore.load(target)==groups)
 check(ListSettings.read(restoredList)==ListSettings.Options(true,false,true,false))
 ListSettings.save(list,ListSettings.KEY_HIDE_DIVIDERS,true)
 HchatConfigBackup.exportToUri(source,Uri(archive))
 HchatConfigBackup.importFromUri(target,Uri(archive))
 check(!restoredList.contains("divider") && restoredList.getBoolean("hide_dividers",false))
 check(ListSettings.read(restoredList)==ListSettings.Options(true,false,true,true))
 println("PASS 1970 typed group order, members, preset and SQL settings, five tab options, legacy and current list divider settings")
}
fun main(args:Array<String>){
 val base=File(args[0]);val a=Context(File(base,"a"));val b=Context(File(base,"b"),"com.test.b")
  checkQuoteLongPress(base)
  checkBackgroundAndFooter(base)
  checkVoiceArtwork(base)
  checkTiantianMusic(base)
 val mentionAll=Store.preferences(a,"Hchat_mention_all_config")
 mentionAll.edit().putBoolean("enable",true).putString("command","#notify").commit()
 val p=Store.preferences(a,"Hchat_brand_new_feature")
 p.edit().putBoolean("enabled",true).putInt("i",42).putLong("l",1234567890123L).putFloat("f",1.25f).putStringSet("s",setOf("a","b")).commit()
 // Legacy AI values are exported without opening the AI settings page.
 a.getSharedPreferences("Hchat_conversation_analysis_config",0).edit().putString("api_key","legacy-test").commit()
 val image=File(Store.resourceDirectory(a,"future"),"image.png");image.writeText("image-data")
 p.edit().putString("path",image.absolutePath).commit()
 File(Store.storageDir(a),"Hchat_unopened.kvb").writeText("")
 Store.preferences(a,"Hchat_weather_cache").edit().putString("data","runtime").commit()
 Store.runtimePreferences(a,"Hchat_custom_locator").edit().putInt("dex",5).commit()
 Store.preferences(a,"Hchat_mention_notice_config_seen").edit().putBoolean("id",true).commit()
 check(Store.backupPreferenceNames(a).containsAll(listOf("Hchat_brand_new_feature","Hchat_unopened","Hchat_mention_all_config")))
 check("Hchat_custom_locator" !in Store.backupPreferenceNames(a))
 val backup=File(base,"test.zip");val result=HchatConfigBackup.exportToUri(a,Uri(backup))
 check(result.stores==4 && result.resources==1)
 val restored=HchatConfigBackup.importFromUri(b,Uri(backup));check(restored.items==9)
 val restoredMentionAll=Store.preferences(b,"Hchat_mention_all_config")
 check(restoredMentionAll.getBoolean("enable",false) && restoredMentionAll.getString("command","")=="#notify")
 val out=Store.preferences(b,"Hchat_brand_new_feature")
 check(out.getInt("i",0)==42 && out.getLong("l",0)==1234567890123L && out.getFloat("f",0f)==1.25f)
 check(File(out.getString("path","")!!).readText()=="image-data")
 check(Store.preferences(b,"Hchat_conversation_analysis_config").getString("api_key","")=="legacy-test")
 check(out.getString("path","")!!.startsWith(Store.storageDir(b).absolutePath))
 val only=Context(File(base,"only"),"com.only")
 File(Store.resourceDirectory(only,"new"),"icon").writeText("icon")
 val onlyZip=File(base,"only.zip");check(HchatConfigBackup.exportToUri(only,Uri(onlyZip)).items==0)
 check(HchatConfigBackup.importFromUri(b,Uri(onlyZip)).resources==1)
 // Mention-all settings remain independent of hidden-mention and survive enabled/disabled restore.
 val allContext=Context(File(base,"mention-all"),"com.mention.all")
 val allRestored=Context(File(base,"mention-all-restored"),"com.mention.all.restored")
 val allConfig=Store.preferences(allContext,"Hchat_mention_all_config")
 val hiddenConfig=Store.preferences(allContext,"Hchat_hidden_at_config")
 Store.runtimePreferences(allContext,"Hchat_mention_all_runtime").edit().putString("members","not-user-config").commit()
 for (allOn in listOf(false,true)) for (hiddenOn in listOf(false,true)) for (textOn in listOf(false,true)) {
  allConfig.edit().putBoolean("enable",allOn).putString("command",if(allOn) "#notify" else "#aa").commit()
  hiddenConfig.edit().putBoolean("enable",hiddenOn).putBoolean("text_enable",textOn).commit()
  val allZip=File(base,"mention-all-$allOn-$hiddenOn-$textOn.zip")
  check(HchatConfigBackup.exportToUri(allContext,Uri(allZip)).items==4)
  HchatConfigBackup.importFromUri(allRestored,Uri(allZip))
  val allResult=Store.preferences(allRestored,"Hchat_mention_all_config")
  check(allResult.getBoolean("enable",!allOn)==allOn)
  check(allResult.getString("command","")==if(allOn) "#notify" else "#aa")
  check(Store.preferences(allRestored,"Hchat_hidden_at_config").getBoolean("enable",!hiddenOn)==hiddenOn)
  check(Store.preferences(allRestored,"Hchat_hidden_at_config").getBoolean("text_enable",!textOn)==textOn)
  check("Hchat_mention_all_runtime" !in Store.backupPreferenceNames(allContext))
 }
 println("PASS mention settings: all eight all/hidden/text switch combinations and custom/default command archive round trip; runtime excluded")
 // Both picker histories are ordinary user stores, discovered by production HchatStorage.
 val memoryContext=Context(File(base,"mention-memory"),"com.mention.memory")
 val memoryOut=Context(File(base,"mention-memory-out"),"com.mention.memory.out")
 val legacyMemoryName="Hchat_mention_selection_memory"
 val textMemoryName="Hchat_text_hidden_selection_memory"
 val memoryKey="selections_v1"
 check(Memory.save(memoryContext,"anonymous","self","room@chatroom",listOf("anonymous-person")))
 check(Memory.save(memoryContext,"emoji","self","room@chatroom",emptyList()))
 val legacyMemory=Store.preferences(memoryContext,legacyMemoryName).getString(memoryKey,null)!!
 check(Memory.save(memoryContext,"text_hidden","self","room@chatroom",listOf("text-person","text-person@openim")))
 val textMemory=Store.preferences(memoryContext,textMemoryName).getString(memoryKey,null)!!
 check(Store.preferences(memoryContext,legacyMemoryName).getString(memoryKey,null)==legacyMemory)
 check(Store.backupPreferenceNames(memoryContext)==setOf(legacyMemoryName,textMemoryName))
 val memoryZip=File(base,"mention-memory.zip")
 val memoryExport=HchatConfigBackup.exportToUri(memoryContext,Uri(memoryZip))
 check(memoryExport.stores==2&&memoryExport.items==2&&memoryExport.resources==0)
 ZipFile(memoryZip).use { zip ->
  val manifest=JSONObject(zip.getInputStream(zip.getEntry("config.json")).bufferedReader().readText())
  val archived=manifest.getJSONObject("prefs")
  check(archived.length()==2)
  for((name,raw)in listOf(legacyMemoryName to legacyMemory,textMemoryName to textMemory)) {
   val entry=archived.getJSONObject(name).getJSONObject(memoryKey)
   check(entry.getString("type")=="string"&&entry.getString("value")==raw)
  }
 }
 val memoryImport=HchatConfigBackup.importFromUri(memoryOut,Uri(memoryZip))
 check(memoryImport.stores==2&&memoryImport.items==2)
 check(Store.preferences(memoryOut,legacyMemoryName).getString(memoryKey,null)==legacyMemory)
 check(Store.preferences(memoryOut,textMemoryName).getString(memoryKey,null)==textMemory)
 check(Memory.load(memoryOut,"anonymous","self","room@chatroom")==listOf("anonymous-person"))
 check(Memory.load(memoryOut,"emoji","self","room@chatroom")==emptyList<String>())
 check(Memory.load(memoryOut,"text_hidden","self","room@chatroom")==listOf("text-person","text-person@openim"))
 check(Memory.load(memoryOut,"text_hidden","other","room@chatroom")==null)
 check(Memory.load(memoryOut,"text_hidden","self","other@chatroom")==null)
 val memoryReturnZip=File(base,"mention-memory-return.zip")
 check(HchatConfigBackup.exportToUri(memoryOut,Uri(memoryReturnZip)).stores==2)
 val memoryReturned=Context(File(base,"mention-memory-returned"),"com.mention.memory.returned")
 HchatConfigBackup.importFromUri(memoryReturned,Uri(memoryReturnZip))
 check(Store.preferences(memoryReturned,legacyMemoryName).getString(memoryKey,null)==legacyMemory)
 check(Store.preferences(memoryReturned,textMemoryName).getString(memoryKey,null)==textMemory)
 check(Memory.load(memoryReturned,"anonymous","self","room@chatroom")==listOf("anonymous-person"))
 check(Memory.load(memoryReturned,"emoji","self","room@chatroom")==emptyList<String>())
 check(Memory.load(memoryReturned,"text_hidden","self","room@chatroom")==listOf("text-person","text-person@openim"))
 println("PASS mention selection memory: production Memory + HchatStorage auto-discovers both isolated stores; exact selections_v1 bytes, anonymous/emoji/text IDs and explicit empty survive two ZIP round trips")
 // Message menu layout values use the existing automatically discovered config store.
 val menu=Context(File(base,"menu"),"com.menu")
 val menuOut=Context(File(base,"menu-out"),"com.menu.out")
 for (columns in 5..8) for (rows in 3..5) {
  val menuPrefs=Store.preferences(menu,"Hchat_message_menu_extension_config")
  menuPrefs.edit().putBoolean("message_menu_extension_enable",true)
   .putInt("message_menu_extension_columns",columns).putInt("message_menu_extension_max_rows",rows).commit()
  val menuZip=File(base,"menu-$columns-$rows.zip")
  check(HchatConfigBackup.exportToUri(menu,Uri(menuZip)).items==3)
  HchatConfigBackup.importFromUri(menuOut,Uri(menuZip))
  val restoredMenu=Store.preferences(menuOut,"Hchat_message_menu_extension_config")
  check(restoredMenu.getBoolean("message_menu_extension_enable",false))
  check(restoredMenu.getInt("message_menu_extension_columns",0)==columns)
  check(restoredMenu.getInt("message_menu_extension_max_rows",0)==rows)
 }
 println("PASS: message menu all 12 column/row configurations production archive round trip")
 // Global private-chat switch: absent defaults off; true and false survive archive restore.
 val hb=Context(File(base,"redpacket"),"com.redpacket")
 val hbOut=Context(File(base,"redpacket-restored"),"com.redpacket.restored")
 val hbPrefs=Store.preferences(hb,"Hchat_redpacket_config")
 check(!hbPrefs.getBoolean("hb_skip_private",false))
 for (enabled in listOf(true,false)) {
  hbPrefs.edit().putBoolean("hb_skip_private",enabled).commit()
  Store.runtimePreferences(hb,"Hchat_redpacket_runtime_test").edit().putString("pending","packet").commit()
  val hbZip=File(base,"redpacket-$enabled.zip")
  check(HchatConfigBackup.exportToUri(hb,Uri(hbZip)).stores==1)
  HchatConfigBackup.importFromUri(hbOut,Uri(hbZip))
  val restoredHb=Store.preferences(hbOut,"Hchat_redpacket_config")
  check(restoredHb.contains("hb_skip_private") && restoredHb.getBoolean("hb_skip_private",!enabled)==enabled)
  check("Hchat_redpacket_runtime_test" !in Store.backupPreferenceNames(hbOut))
 }
 println("PASS: private-chat skip default off, true/false archive round trip, runtime excluded")
 // Card settings are normal user configuration; drawing state is never persisted.
 val card=Context(File(base,"moments-card"),"com.card")
 val cardOut=Context(File(base,"moments-card-restored"),"com.card.restored")
 val cardPrefs=Store.preferences(card,"Hchat_moments_card_config")
 check(!cardPrefs.getBoolean("enable",false) && !cardPrefs.getBoolean("border_enable",false))
 for (enabled in listOf(true,false)) {
  cardPrefs.edit().putBoolean("enable",enabled).putBoolean("border_enable",enabled)
   .putString("border_colors","#123456,#789ABC,#DEF012").commit()
  Store.runtimePreferences(card,"Hchat_moments_card_test_runtime").edit().putInt("view",12).commit()
  val cardZip=File(base,"card-$enabled.zip")
  check(HchatConfigBackup.exportToUri(card,Uri(cardZip)).stores==1)
  HchatConfigBackup.importFromUri(cardOut,Uri(cardZip))
  val restoredCard=Store.preferences(cardOut,"Hchat_moments_card_config")
  check(restoredCard.contains("enable") && restoredCard.getBoolean("enable",!enabled)==enabled)
  check(restoredCard.contains("border_enable") && restoredCard.getBoolean("border_enable",!enabled)==enabled)
  check(restoredCard.getString("border_colors","")=="#123456,#789ABC,#DEF012")
  check("Hchat_moments_card_test_runtime" !in Store.backupPreferenceNames(cardOut))
 }
 println("PASS: moments card two default-off toggles and three colors true/false round trip; runtime excluded")
 // Shortcut label background is a user preference, independent of text/icon colors.
 val label=Context(File(base,"shortcut-label"),"com.shortcut.label")
 val labelOut=Context(File(base,"shortcut-label-out"),"com.shortcut.label.out")
 val labelPrefs=Store.preferences(label,"floating_shortcut_menu")
 check(!Store.validBackupName("unmanaged_other_store"))
 val labelIcon=File(Store.storageDir(label),"FloatingShortcut/icons/label-test.png")
 labelIcon.parentFile.mkdirs();labelIcon.writeBytes(byteArrayOf(7,8,9))
 labelPrefs.edit().putString("bubble_icon",labelIcon.absolutePath).commit()
 for (color in listOf("", "#112233", "#112233,#445566,#778899", "#80112233,#90445566,#A0778899")) {
  labelPrefs.edit().putString("label_background_color",color).putString("label_color","#123456").putString("action_color","#654321").commit()
  Store.runtimePreferences(label,"Hchat_shortcut_label_test_runtime").edit().putInt("view",1).commit()
  val labelZip=File(base,"shortcut-label.zip")
  val labelExport=HchatConfigBackup.exportToUri(label,Uri(labelZip))
  check(labelExport.stores==1 && labelExport.resources==1)
  HchatConfigBackup.importFromUri(labelOut,Uri(labelZip))
  val restoredLabel=Store.preferences(labelOut,"floating_shortcut_menu")
  check(restoredLabel.getString("label_background_color",null)==color)
  check(restoredLabel.getString("label_color",null)=="#123456")
  check(restoredLabel.getString("action_color",null)=="#654321")
  val restoredIcon=File(Store.storageDir(labelOut),"FloatingShortcut/icons/label-test.png")
  check(restoredIcon.readBytes().contentEquals(labelIcon.readBytes()))
  check(restoredLabel.getString("bubble_icon",null)==restoredIcon.absolutePath)
  check("Hchat_shortcut_label_test_runtime" !in Store.backupPreferenceNames(labelOut))
 }
 println("PASS: shortcut label background blank/single/three/alpha colors round trip; text/icon unchanged; runtime excluded")
 // Floating header member statistics is user configuration; snapshots stay out of archives.
 val memberContext=Context(File(base,"member-statistics"),"com.member.statistics")
 val memberOut=Context(File(base,"member-statistics-out"),"com.member.statistics.out")
 val memberPrefs=Store.preferences(memberContext,"Hchat_global_config")
 val memberKey="floating_chat_header_member_statistics_enabled"
 check(!memberPrefs.getBoolean(memberKey,false))
 for (enabled in listOf(false,true,false)) {
  memberPrefs.edit().putBoolean(memberKey,enabled).putBoolean("floating_chat_header_enabled",true).commit()
  val memberZip=File(base,"member-statistics.zip")
  check(HchatConfigBackup.exportToUri(memberContext,Uri(memberZip)).items==2)
  HchatConfigBackup.importFromUri(memberOut,Uri(memberZip))
  val memberRestored=Store.preferences(memberOut,"Hchat_global_config")
  check(memberRestored.getBoolean(memberKey,!enabled)==enabled)
  check(memberRestored.getBoolean("floating_chat_header_enabled",false))
  java.util.zip.ZipFile(memberZip).use { zip ->
   check(zip.entries().asSequence().none { it.name.contains("member_statistics_runtime") })
  }
 }
 println("PASS: member statistics default-off and false/true/false production archive round trip; memory-only snapshots")
  // Shadow strength is an Int in the same auto-discovered global user store.
  val shadowSource=Context(File(base,"header-shadow"),"com.header.shadow")
  val shadowTarget=Context(File(base,"header-shadow-out"),"com.header.shadow.out")
  val shadowPrefs=Store.preferences(shadowSource,"Hchat_global_config")
  val shadowKey="floating_chat_header_shadow_strength"
  check(!shadowPrefs.getBoolean("floating_chat_header_enabled",false))
  check(shadowPrefs.getInt(shadowKey,50)==50)
  for (strength in listOf(0,50,100)) {
   shadowPrefs.edit().putBoolean("floating_chat_header_enabled",true).putInt(shadowKey,strength).commit()
   val shadowZip=File(base,"header-shadow.zip")
   check(HchatConfigBackup.exportToUri(shadowSource,Uri(shadowZip)).items==2)
   HchatConfigBackup.importFromUri(shadowTarget,Uri(shadowZip))
   val shadowRestored=Store.preferences(shadowTarget,"Hchat_global_config")
   check(shadowRestored.getBoolean("floating_chat_header_enabled",false))
   check(shadowRestored.getInt(shadowKey,-1)==strength)
   java.util.zip.ZipFile(shadowZip).use { zip ->
    val manifest=JSONObject(zip.getInputStream(zip.getEntry("config.json")).bufferedReader().readText())
    val stored=manifest.getJSONObject("prefs").getJSONObject("Hchat_global_config").getJSONObject(shadowKey)
    check(stored.getString("type")=="int" && stored.getInt("value")==strength)
   }
  }
  println("PASS: floating header shadow default50 and 0/50/100 production backup Int round trip")
 // Calendar uses a fixed resource path, so restore never needs the source URI.
 val cal=Context(File(base,"calendar"),"com.calendar")
 val calOut=Context(File(base,"calendar-restored"),"com.calendar.restored")
 Store.preferences(cal,"Hchat_home_extension_config").edit().putInt("calendar_alpha",61).putLong("calendar_background_revision",9L).commit()
 val calImage=File(Store.resourceDirectory(cal,"home_calendar"),"background.jpg")
 calImage.writeBytes(byteArrayOf(1,2,3,4,5))
 File(calImage.parentFile,"background.import").writeText("partial")
 File(calImage.parentFile,"background.tmp").writeText("partial")
 Store.preferences(cal,"Hchat_home_photo_transform").edit().putFloat("home_calendar_background_9_z",2f).putFloat("home_calendar_background_9_x",.3f).putFloat("home_calendar_background_9_y",.8f).commit()
 val calZip=File(base,"calendar.zip")
 check(HchatConfigBackup.exportToUri(cal,Uri(calZip)).resources==1)
 check(HchatConfigBackup.importFromUri(calOut,Uri(calZip)).resources==1)
 check(File(Store.resourceDirectory(calOut,"home_calendar"),"background.jpg").readBytes().contentEquals(calImage.readBytes()))
 check(Store.preferences(calOut,"Hchat_home_extension_config").getInt("calendar_alpha",0)==61)
 check(!File(Store.resourceDirectory(calOut,"home_calendar"),"background.import").exists())
 val calTransform=Store.preferences(calOut,"Hchat_home_photo_transform")
 check(calTransform.getFloat("home_calendar_background_9_z",0f)==2f && calTransform.getFloat("home_calendar_background_9_x",0f)==.3f && calTransform.getFloat("home_calendar_background_9_y",0f)==.8f)
 println("PASS: calendar resource, opacity, zoom and offsets round trip; temporary files excluded")
 // Music style2 background and transform survive changed file timestamps/root paths.
 val music=Context(File(base,"music"),"com.music")
 val musicOut=Context(File(base,"music-out"),"com.music.out")
 val musicImage=File(Store.resourceDirectory(music,"home_music"),"style2_background.jpg");musicImage.writeBytes(byteArrayOf(4,3,2,1))
 File(musicImage.parentFile,"style2_background.tmp").writeText("temporary")
 Store.preferences(music,"Hchat_home_extension_config").edit().putLong("music_style2_background_revision",17L).putInt("music_alpha",63).commit()
 Store.preferences(music,"Hchat_home_photo_transform").edit().putFloat("music_style2_17_z",2f).putFloat("music_style2_17_x",.2f).putFloat("music_style2_17_y",.8f).commit()
 val musicZip=File(base,"music.zip");HchatConfigBackup.exportToUri(music,Uri(musicZip));HchatConfigBackup.importFromUri(musicOut,Uri(musicZip))
 check(File(Store.resourceDirectory(musicOut,"home_music"),"style2_background.jpg").readBytes().contentEquals(musicImage.readBytes()))
 check(!File(Store.resourceDirectory(musicOut,"home_music"),"style2_background.tmp").exists())
 check(Store.preferences(musicOut,"Hchat_home_extension_config").getLong("music_style2_background_revision",0L)==17L)
 check(Store.preferences(musicOut,"Hchat_home_extension_config").getInt("music_alpha",0)==63)
 check(Store.preferences(musicOut,"Hchat_home_photo_transform").getFloat("music_style2_17_x",0f)==.2f)
 println("PASS: music background, opacity, persistent revision and transform round trip; temporary excluded")
 // Me switches use the automatically discovered background preference store.
 val me=Context(File(base,"me"),"com.me")
 val meOut=Context(File(base,"me-restored"),"com.me.restored")
 val mePrefs=Store.preferences(me,"Hchat_background_beauty_config")
 val meKeys=listOf("me_hide_favorite","me_hide_moments","me_hide_works","me_hide_cards","me_hide_emoji")
 meKeys.forEachIndexed { i,k -> mePrefs.edit().putBoolean(k,i%2==0).commit() }
 Store.runtimePreferences(me,"Hchat_background_beauty_method_cache").edit().putString("locator","runtime").commit()
 val meZip=File(base,"me.zip")
 check(HchatConfigBackup.exportToUri(me,Uri(meZip)).stores==1)
 HchatConfigBackup.importFromUri(meOut,Uri(meZip))
 val meRestored=Store.preferences(meOut,"Hchat_background_beauty_config")
 meKeys.forEachIndexed { i,k -> check(meRestored.contains(k) && meRestored.getBoolean(k,false)==(i%2==0)) }
 check("Hchat_background_beauty_method_cache" !in Store.backupPreferenceNames(meOut))
 println("PASS: five Me switches true/false round trip, runtime cache excluded")
  // New switches are independent, default off, and share the existing user store.
  for (mask in 0..3) {
   val extra=Context(File(base,"extra-$mask"),"com.extra.$mask")
   val extraOut=Context(File(base,"extra-restored-$mask"),"com.extra.restored.$mask")
   val extraPrefs=Store.preferences(extra,"Hchat_background_beauty_config")
   val extraKeys=listOf("hide_home_computer_login","hide_input_voice_icon")
   extraKeys.forEach { check(!extraPrefs.getBoolean(it,false)) }
   extraKeys.forEachIndexed { i,k -> extraPrefs.edit().putBoolean(k,(mask and (1 shl i))!=0).commit() }
   Store.runtimePreferences(extra,"Hchat_background_beauty_method_cache").edit().putString("locator","not-user-config").commit()
   val extraZip=File(base,"extra-$mask.zip")
   check(HchatConfigBackup.exportToUri(extra,Uri(extraZip)).stores==1)
   HchatConfigBackup.importFromUri(extraOut,Uri(extraZip))
   val extraRestored=Store.preferences(extraOut,"Hchat_background_beauty_config")
   extraKeys.forEachIndexed { i,k -> check(extraRestored.contains(k) && extraRestored.getBoolean(k,false)==((mask and (1 shl i))!=0)) }
   check("Hchat_background_beauty_method_cache" !in Store.backupPreferenceNames(extraOut))
  }
  println("PASS extra visibility: default off, four independent combinations archive round trip; runtime excluded")
 val voice=Context(File(base,"voice-source"),"com.voice.source");val voicePrefs=Store.preferences(voice,"Hchat_voice_to_text_config")
 check(!voicePrefs.getBoolean("enable",false))
 voicePrefs.edit().putBoolean("enable",true).commit()
 Store.runtimePreferences(voice,"Hchat_voice_to_text_method_cache").edit().putString("runtime","exclude").commit()
 val voiceZip=File(base,"voice.zip");HchatConfigBackup.exportToUri(voice,Uri(voiceZip))
 val voiceOut=Context(File(base,"voice-dest"),"com.voice.dest");HchatConfigBackup.importFromUri(voiceOut,Uri(voiceZip))
 check(Store.preferences(voiceOut,"Hchat_voice_to_text_config").getBoolean("enable",false))
 check("Hchat_voice_to_text_method_cache" !in Store.backupPreferenceNames(voiceOut))
 voicePrefs.edit().putBoolean("enable",false).commit();HchatConfigBackup.exportToUri(voice,Uri(voiceZip));HchatConfigBackup.importFromUri(voiceOut,Uri(voiceZip))
 check(!Store.preferences(voiceOut,"Hchat_voice_to_text_config").getBoolean("enable",true))
 println("PASS: voice-to-text toggle true/false round trip and runtime exclusion")
  for(mask in 0..7) {
    val panel=Context(File(base,"panel-source-$mask"),"com.panel.source.$mask")
    val panelOut=Context(File(base,"panel-target-$mask"),"com.panel.target.$mask")
    val prefs=Store.preferences(panel,PanelSettings.PREFS_NAME)
    check(!prefs.getBoolean("voice_preview_enable",false) && !prefs.getBoolean("voice_panel_takeover_enable",false))
    check(!prefs.getBoolean(PanelSettings.KEY_FLOATING_ENABLE,PanelSettings.DEFAULT_FLOATING_ENABLE))
    check(prefs.getString(PanelSettings.KEY_FLOATING_STYLE,PanelSettings.DEFAULT_FLOATING_STYLE)=="standard")
    val style=listOf("capsule","standard","record","bar")[mask%4]
    val positionX=(mask%4)/3f;val positionY=1f-(mask%4)/3f
    prefs.edit().putBoolean("voice_preview_enable",mask and 1 != 0).putBoolean("voice_panel_takeover_enable",mask and 2 != 0)
     .putBoolean(PanelSettings.KEY_FLOATING_ENABLE,mask and 4 != 0).putString(PanelSettings.KEY_FLOATING_STYLE,style)
     .putFloat(PanelSettings.KEY_FLOATING_POSITION_X,positionX).putFloat(PanelSettings.KEY_FLOATING_POSITION_Y,positionY).commit()
    val resources=Store.resourceDirectory(panel,"voice_panel")
    File(resources,"saved.wav").writeBytes(byteArrayOf(82,73,70,70,1,2,3))
    File(resources,"saved.json").writeText(JSONObject().put("file","saved.wav").toString())
    File(panel.cacheDir,"floating-current.wav").writeBytes(byteArrayOf(1,2,3))
    Store.runtimePreferences(panel,"Hchat_voice_panel_method_cache").edit().putString("locator","exclude").commit()
    val panelZip=File(base,"voice-panel-$mask.zip")
    val exported=HchatConfigBackup.exportToUri(panel,Uri(panelZip))
    check(exported.resources==2 && exported.items==6)
    ZipFile(panelZip).use { archive -> check(archive.entries().asSequence().none { it.name.contains("floating-current") }) }
    HchatConfigBackup.importFromUri(panelOut,Uri(panelZip))
    val restoredPanel=Store.preferences(panelOut,PanelSettings.PREFS_NAME)
    check(restoredPanel.getBoolean("voice_preview_enable",false)==(mask and 1 != 0))
    check(restoredPanel.getBoolean("voice_panel_takeover_enable",false)==(mask and 2 != 0))
    check(restoredPanel.getBoolean(PanelSettings.KEY_FLOATING_ENABLE,false)==(mask and 4 != 0))
    check(restoredPanel.getString(PanelSettings.KEY_FLOATING_STYLE,"")==style)
    check(restoredPanel.getFloat(PanelSettings.KEY_FLOATING_POSITION_X,-1f)==positionX)
    check(restoredPanel.getFloat(PanelSettings.KEY_FLOATING_POSITION_Y,-1f)==positionY)
    check(File(Store.resourceDirectory(panelOut,"voice_panel"),"saved.wav").readBytes().contentEquals(byteArrayOf(82,73,70,70,1,2,3)))
    check(JSONObject(File(Store.resourceDirectory(panelOut,"voice_panel"),"saved.json").readText()).getString("file")=="saved.wav")
    check("Hchat_voice_panel_method_cache" !in Store.backupPreferenceNames(panelOut))
  }
   val legacyPanel=Context(File(base,"panel-legacy-source"),"com.panel.legacy.source")
   val legacyPanelOut=Context(File(base,"panel-legacy-target"),"com.panel.legacy.target")
   Store.preferences(legacyPanel,PanelSettings.PREFS_NAME).edit().putBoolean(PanelSettings.KEY_TAKEOVER_ENABLE,true).commit()
   val legacyPanelZip=File(base,"voice-panel-legacy.zip")
   HchatConfigBackup.exportToUri(legacyPanel,Uri(legacyPanelZip));HchatConfigBackup.importFromUri(legacyPanelOut,Uri(legacyPanelZip))
   val legacyResult=Store.preferences(legacyPanelOut,PanelSettings.PREFS_NAME)
   check(legacyResult.getBoolean(PanelSettings.KEY_TAKEOVER_ENABLE,false))
   check(!legacyResult.getBoolean(PanelSettings.KEY_FLOATING_ENABLE,PanelSettings.DEFAULT_FLOATING_ENABLE))
   check(legacyResult.getString(PanelSettings.KEY_FLOATING_STYLE,PanelSettings.DEFAULT_FLOATING_STYLE)=="standard")
   check(legacyResult.all.keys==setOf(PanelSettings.KEY_TAKEOVER_ENABLE))
   println("PASS: voice panel eight toggle combinations, four floating styles, normalized drag positions, saved audio/relative metadata round trip, runtime exclusion and unchanged legacy defaults")
  // The 1970 home panel stores extensionless image IDs under side_panel/panel_1970.
  // The temporary sibling .part and cache drafts are not user resources and must stay out of backup.
  val homePanel=Context(File(base,"home-panel-source"),"com.home.panel.source")
  val homePanelOut=Context(File(base,"home-panel-target"),"com.home.panel.target")
  Store.preferences(homePanel,"Hchat_home_side_panel").edit().putBoolean("enable",true)
   .putBoolean("show_profile",false).putBoolean("home_side_panel_hide_wechat_title",true).putString("home_side_panel_layout","1970").commit()
  val panel1970=File(Store.storageDir(homePanel),"side_panel/panel_1970").apply{mkdirs()}
  val panelImage=File(panel1970,"7b44cf9b-30a0-4028-9146-6eb2d6ef0b1f")
  panelImage.writeBytes(byteArrayOf(0x89.toByte(),0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a))
  File(panel1970,"7b44cf9b-30a0-4028-9146-6eb2d6ef0b1f.part").writeText("draft")
  File(homePanel.cacheDir,"panel-draft").writeText("cache")
  val homePanelZip=File(base,"home-panel-1970.zip")
  val homePanelResult=HchatConfigBackup.exportToUri(homePanel,Uri(homePanelZip))
  check(homePanelResult.resources==1 && homePanelResult.items==4)
  ZipFile(homePanelZip).use { archive ->
   check(archive.getEntry("resources/side_panel/panel_1970/${panelImage.name}")!=null)
   check(archive.entries().asSequence().none { it.name.endsWith(".part") || it.name.contains("panel-draft") })
  }
  HchatConfigBackup.importFromUri(homePanelOut,Uri(homePanelZip))
  val restoredPanel1970=File(Store.storageDir(homePanelOut),"side_panel/panel_1970")
  check(File(restoredPanel1970,panelImage.name).readBytes().contentEquals(panelImage.readBytes()))
  val homePanelRestored=Store.preferences(homePanelOut,"Hchat_home_side_panel")
  check(homePanelRestored.getBoolean("enable",false) && !homePanelRestored.getBoolean("show_profile",true) &&
   homePanelRestored.getBoolean("home_side_panel_hide_wechat_title",false) && homePanelRestored.getString("home_side_panel_layout","")=="1970")
  check(!File(restoredPanel1970,"7b44cf9b-30a0-4028-9146-6eb2d6ef0b1f.part").exists())
  println("PASS WeKit 1970 home panel: extensionless image archive round trip, prefs included, .part/cache drafts excluded")
  val nick=Context(File(base,"nick-source"),"com.nick.source")
 val nickPrefs=Store.preferences(nick,"Hchat_group_nickname_width_config")
 check(!nickPrefs.getBoolean("enable",false))
 val nickOut=Context(File(base,"nick-dest"),"com.nick.dest");val nickZip=File(base,"nick.zip")
 Store.runtimePreferences(nick,"Hchat_group_nickname_width_method_cache").edit().putString("runtime","exclude").commit()
 for(value in listOf(true,false)) {
 nickPrefs.edit().putBoolean("enable",value).commit()
 HchatConfigBackup.exportToUri(nick,Uri(nickZip));HchatConfigBackup.importFromUri(nickOut,Uri(nickZip))
 check(Store.preferences(nickOut,"Hchat_group_nickname_width_config").getBoolean("enable",!value)==value)
 check("Hchat_group_nickname_width_method_cache" !in Store.backupPreferenceNames(nickOut))
 }
 println("PASS nickname width default-off and true/false round trip, runtime exclusion")

 // Auto merge is a new ordinary store: actual settings constants, on/off ZIP round trip.
 val merge=Context(File(base,"merge"),"com.merge.source")
 val mergeOut=Context(File(base,"merge-out"),"com.merge.dest")
 val mergePrefs=t.mma.hooks.items.automerge.AutoMergeSettings.preferences(merge)
 val mergeDest=t.mma.hooks.items.automerge.AutoMergeSettings.preferences(mergeOut)
 val mergeKey=t.mma.hooks.items.automerge.AutoMergeSettings.KEY_ENABLE
 check(!mergePrefs.getBoolean(mergeKey,t.mma.hooks.items.automerge.AutoMergeSettings.DEFAULT_ENABLE))
 Store.runtimePreferences(merge,"Hchat_auto_merge_method_cache").edit().putString("descriptor","exclude").commit()
 val mergeZip=File(base,"merge.zip")
 for (enabled in listOf(true,false)) {
  mergePrefs.edit().putBoolean(mergeKey,enabled).commit()
  check(HchatConfigBackup.exportToUri(merge,Uri(mergeZip)).stores==1)
  ZipFile(mergeZip).use { z ->
   val manifest=JSONObject(z.getInputStream(z.getEntry("config.json")).bufferedReader().readText())
   check(!manifest.getJSONObject("prefs").has("Hchat_auto_merge_method_cache"))
  }
  HchatConfigBackup.importFromUri(mergeOut,Uri(mergeZip))
  check(mergeDest.getBoolean(mergeKey,!enabled)==enabled)
 }
 check(!Store.backupPreferenceNames(mergeOut).contains("Hchat_auto_merge_method_cache"))
 println("PASS auto merge actual settings: default-off, true/false export-import ZIP round trip and runtime cache exclusion")
 // Avatar mention: actual constants, independent toggle/position/alpha gradient and runtime exclusion.
 val avatar=Context(File(base,"avatar-mention"))
 val avatarPrefs=t.mma.hooks.items.mentionextension.AvatarMentionSettings.preferences(avatar)
 check(!t.mma.hooks.items.mentionextension.AvatarMentionSettings.enabled(avatar))
 for (enabled in listOf(false,true)) for(position in listOf("above","below")) {
  val color="#40FF0000,#8000FF00,#FF0000FF"
  avatarPrefs.edit().putBoolean("enabled",enabled).putString("position",position).putString("color",color).commit()
  Store.runtimePreferences(avatar,"Hchat_chat_avatar_method_cache").edit().putString("descriptor","runtime-only").commit()
  val zip=File(base,"avatar-$enabled-$position.zip")
  HchatConfigBackup.exportToUri(avatar,Uri(zip))
  java.util.zip.ZipFile(zip).use { archive ->
   val manifest=JSONObject(archive.getInputStream(archive.getEntry("config.json")).bufferedReader().readText())
   check(!manifest.getJSONObject("prefs").has("Hchat_chat_avatar_method_cache"))
  }
  val restored=Context(File(base,"avatar-restored-$enabled-$position"))
  HchatConfigBackup.importFromUri(restored,Uri(zip))
  val result=t.mma.hooks.items.mentionextension.AvatarMentionSettings.preferences(restored)
  check(t.mma.hooks.items.mentionextension.AvatarMentionSettings.enabled(restored)==enabled)
  check(result.getString("position","")==position && result.getString("color","")==color)
 }
 println("PASS avatar mention: default off, independent on/off, above/below, alpha three-color ZIP round trip; method cache excluded")
 // Screenshot shortcut owns one independent user toggle; locator descriptors are runtime-only.
 val screenshot=Context(File(base,"screenshot"),"com.screenshot")
 val screenshotOut=Context(File(base,"screenshot-out"),"com.screenshot.out")
 val screenshotName=t.mma.hooks.items.screenshotforward.ScreenshotForwardSettings.PREFS_NAME
 val screenshotPrefs=Store.preferences(screenshot,screenshotName)
 check(!t.mma.hooks.items.screenshotforward.ScreenshotForwardSettings.isEnabled(screenshot))
 val unrelatedScreenshot=Store.preferences(screenshotOut,"Hchat_other_feature_config")
 unrelatedScreenshot.edit().putBoolean("enable",true).putString("text","unchanged").commit()
 Store.runtimePreferences(screenshot,"Hchat_hide_screenshot_forward_method_cache").edit().putString("show_screenshot_shortcut","host method").commit()
 val screenshotZip=File(base,"screenshot.zip")
 for(enabled in listOf(true,false,true)) {
  screenshotPrefs.edit().putBoolean("enable",enabled).commit()
  HchatConfigBackup.exportToUri(screenshot,Uri(screenshotZip))
  java.util.zip.ZipFile(screenshotZip).use { archive ->
   val manifest=JSONObject(archive.getInputStream(archive.getEntry("config.json")).bufferedReader().readText())
   check(manifest.getJSONObject("prefs").has(screenshotName))
   check(!manifest.getJSONObject("prefs").has("Hchat_hide_screenshot_forward_method_cache"))
  }
  HchatConfigBackup.importFromUri(screenshotOut,Uri(screenshotZip))
  check(t.mma.hooks.items.screenshotforward.ScreenshotForwardSettings.isEnabled(screenshotOut)==enabled)
  check(unrelatedScreenshot.getBoolean("enable",false)&&unrelatedScreenshot.getString("text","")=="unchanged")
 }
 HchatConfigBackup.importFromUri(screenshotOut,Uri(backup))
 check(t.mma.hooks.items.screenshotforward.ScreenshotForwardSettings.isEnabled(screenshotOut))
 println("PASS screenshot forward: default off, true/false ZIP round trips, old backup retains toggle, unrelated settings unchanged; method cache excluded")
 // Empty stores also round trip.
 val c=Context(File(base,"c"),"com.test.c");HchatConfigBackup.importFromUri(c,Uri(backup))
 fun legacy(value:JSONObject):File {
 val f=File(base,"old.json");f.writeText(JSONObject().put("format","HchatConfigBackup").put("version",1)
 .put("prefs",JSONObject().put("Hchat_future_unknown",JSONObject().put("key",value))).toString());return f
 }
 HchatConfigBackup.importFromUri(b,Uri(legacy(JSONObject().put("type","string").put("value","old"))))
 check(Store.preferences(b,"Hchat_future_unknown").getString("key","")=="old")
 val before=out.all
 val invalid=legacy(JSONObject().put("type","int").put("value",1)).readText()
 val forbidden=File(base,"forbidden.json");forbidden.writeText(invalid.replace("Hchat_future_unknown","Hchat_weather_cache"))
 check(runCatching{HchatConfigBackup.importFromUri(b,Uri(forbidden))}.isFailure)

 check(runCatching{HchatConfigBackup.importFromUri(b,Uri(legacy(JSONObject().put("type","int").put("value","bad"))))}.isFailure)
 check(out.all==before)
 // Group bar user configuration is automatically discovered; projection caches stay in memory.
 val bar=Context(File(base,"bar"),"com.bar")
 val barOut=Context(File(base,"bar-out"),"com.bar.out")
 val barPrefs=Store.preferences(bar,"Hchat_conversation_group_bar_config")
 check(!barPrefs.getBoolean("enable",false))
 val groupJson="""[{"id":"custom_1","name":"家人","enabled":true,"members":["friend","room@chatroom"]},{"id":"all","name":"全部","enabled":false}]"""
 barPrefs.edit().putBoolean("enable",true).putInt("style",1).putInt("transparency",37).putString("groups",groupJson).putInt("next_number",8).commit()
 Store.runtimePreferences(bar,"Hchat_group_bar_method_cache").edit().putString("method","runtime").commit()
 val barZip=File(base,"bar.zip");check(HchatConfigBackup.exportToUri(bar,Uri(barZip)).stores==2)
 HchatConfigBackup.importFromUri(barOut,Uri(barZip))
 val restoredBar=Store.preferences(barOut,"Hchat_conversation_group_bar_config")
 check(restoredBar.getBoolean("enable",false)&&restoredBar.getInt("style",0)==1)
 check(restoredBar.getInt("transparency",0)==37&&restoredBar.getString("groups","")==groupJson&&restoredBar.getInt("next_number",0)==8)
 barPrefs.edit().putBoolean("enable",false).commit()
 HchatConfigBackup.exportToUri(bar,Uri(barZip));HchatConfigBackup.importFromUri(barOut,Uri(barZip))
 check(!restoredBar.getBoolean("enable",true))
 check("Hchat_group_bar_method_cache" !in Store.backupPreferenceNames(bar))
 println("PASS legacy group bar default/off/on, style, transparency, ordered group/member JSON, next number round trip; runtime cache excluded")
 // Direct settings writes, quick toggles and import use these same production preference listeners.
 val grouped=Store.preferences(bar,"Hchat_conversation_groups")
 grouped.edit().putString("groups_v1","preserved").putBoolean("enabled",true).commit()
 check(!barPrefs.getBoolean("enable",false))
 barPrefs.edit().putBoolean("enable",true).commit()
 check(!grouped.getBoolean("enabled",true)&&grouped.getString("groups_v1","")=="preserved")
 grouped.edit().putBoolean("enabled",true).commit()
 check(!barPrefs.getBoolean("enable",true)&&barPrefs.getString("groups","")==groupJson)
 // Importing the enabled-bar backup must disable an already enabled chat-group feature.
 HchatConfigBackup.importFromUri(bar,Uri(barZip))
 check(!barPrefs.getBoolean("enable",true)) // latest backup explicitly saved bar off
 barPrefs.edit().putBoolean("enable",true).commit()
 HchatConfigBackup.exportToUri(bar,Uri(barZip))
 grouped.edit().putBoolean("enabled",true).commit()
 HchatConfigBackup.importFromUri(bar,Uri(barZip))
 check(!(barPrefs.getBoolean("enable",false)&&grouped.getBoolean("enabled",false)))
 println("PASS bidirectional grouping exclusion for direct/quick preference writes; both group configurations preserved")
 checkListAndGroups(barOut,bar,barZip)
 // Retired footer stores and global keys remain separate from the new footer and the header.
 val retired=Context(File(base,"retired"),"com.retired")
 Store.preferences(retired,"Hchat_global_config").edit().putBoolean("floating_chat_header_enabled",true).putInt("floating_chat_header_transparency",23).putBoolean("floating_chat_footer_enabled",true).putInt("floating_chat_footer_transparency",80).commit()
 val retiredFooters=listOf("Hchat_feature_floating_chat_footer","Hchat_floating_chat_footer_config")
 for (name in retiredFooters) Store.preferences(retired,name).edit().putBoolean("enabled",true).commit()
 val oldAssistant="Hchat_ask_xiaowei_config"
 Store.preferences(retired,oldAssistant).edit().putBoolean("ask_xiaowei_enable",true).commit()
 val retiredZip=File(base,"retired.zip");HchatConfigBackup.exportToUri(retired,Uri(retiredZip))
 java.util.zip.ZipFile(retiredZip).use { archive ->
  val manifest=JSONObject(archive.getInputStream(archive.getEntry("config.json")).bufferedReader().readText())
  val exported=manifest.getJSONObject("prefs")
  for (name in retiredFooters) check(!exported.has(name))
  check(!exported.has(oldAssistant))
  val global=exported.getJSONObject("Hchat_global_config")
  check(!global.has("floating_chat_footer_enabled")&&!global.has("floating_chat_footer_transparency"))
  check(global.has("floating_chat_header_enabled")&&global.has("floating_chat_header_transparency"))
 }
 val oldGlobal=JSONObject().put("floating_chat_footer_enabled",JSONObject().put("type","boolean").put("value",true)).put("floating_chat_footer_transparency",JSONObject().put("type","int").put("value",80)).put("floating_chat_header_enabled",JSONObject().put("type","boolean").put("value",true))
 val oldPrefs=JSONObject().put("Hchat_global_config",oldGlobal)
 for (name in retiredFooters) oldPrefs.put(name,JSONObject().put("enabled",JSONObject().put("type","boolean").put("value",true)))
 oldPrefs.put(oldAssistant,JSONObject().put("ask_xiaowei_enable",JSONObject().put("type","boolean").put("value",true)))
 val oldFile=File(base,"retired-old.json");oldFile.writeText(JSONObject().put("format","HchatConfigBackup").put("version",1).put("prefs",oldPrefs).toString())
 val retiredOut=Context(File(base,"retired-out"),"com.retired.out")
 HchatConfigBackup.importFromUri(retiredOut,Uri(oldFile))
 val importedGlobal=Store.preferences(retiredOut,"Hchat_global_config")
 check(importedGlobal.getBoolean("floating_chat_header_enabled",false))
 check(!importedGlobal.contains("floating_chat_footer_enabled")&&!importedGlobal.contains("floating_chat_footer_transparency"))
 for (name in retiredFooters) check(Store.preferences(retiredOut,name).all.isEmpty())
 check(Store.preferences(retiredOut,"Hchat_floating_footer_config").all.isEmpty())
 check(Store.preferences(retiredOut,oldAssistant).all.isEmpty() && !QuoteAiSettings.longPressEnabled(retiredOut))
 println("PASS retired assistant store skipped on export and legacy import; no implicit activation of quote AI long press")
 println("PASS retired footer excluded from export/legacy import; new footer stays off and header settings are preserved")
 // Profile real-name settings use the production archive.
 val tail=Context(File(base,"profile-tail"),"com.tail")
 val tailOut=Context(File(base,"profile-tail-out"),"com.tail.out")
 val tailName="Hchat_profile_real_name_tail_config"
 val tailPrefs=Store.preferences(tail,tailName)
 check(!tailPrefs.getBoolean("enabled",false))
 Store.runtimePreferences(tail,"Hchat_feature_real_name_tail_runtime").edit().putString("pending","wxid_test").commit()
 val tailZip=File(base,"profile-tail.zip")
 for (prefix in listOf("", "小", "可能是个", "＊＊")) {
  for (enabled in listOf(false,true)) {
   tailPrefs.edit().putBoolean("enabled",enabled).putString("prefix",prefix).putString("color","#112233,#445566,#778899").commit()
   HchatConfigBackup.exportToUri(tail,Uri(tailZip))
   java.util.zip.ZipFile(tailZip).use { archive ->
    val manifest=JSONObject(archive.getInputStream(archive.getEntry("config.json")).bufferedReader().readText())
    check(manifest.getJSONObject("prefs").has(tailName))
    check(!manifest.getJSONObject("prefs").has("Hchat_feature_real_name_tail_runtime"))
   }
   HchatConfigBackup.importFromUri(tailOut,Uri(tailZip))
   val restored=Store.preferences(tailOut,tailName)
   check(restored.getBoolean("enabled",!enabled)==enabled)
   check(restored.getString("prefix",null)==prefix)
   check(restored.getString("color",null)=="#112233,#445566,#778899")
  }
 }
 println("PASS profile real-name enabled/off, empty/custom/default prefix, three colors archive round trip; runtime excluded")
 // Import settings, never account baselines from either archive generation.
 val enhance=Context(File(base,"enhance"),"com.enhance")
 val enhanceOut=Context(File(base,"enhance-out"),"com.enhance.out")
 val autoMuteName="Hchat_group_auto_mute_config"
 val autoMuteRuntime="Hchat_group_auto_mute_runtime"
 Store.preferences(enhance,autoMuteName).edit().putBoolean("enable",true)
  .putString("account","old-account").putString("baseline_groups",JSONArray().put("old@chatroom").toString())
  .putString("processed_groups",JSONArray().put("new@chatroom").toString()).putBoolean("baseline_ready",true).commit()
 Store.runtimePreferences(enhance,autoMuteRuntime).edit().putString("account","runtime-account").commit()
 Store.runtimePreferences(enhanceOut,autoMuteRuntime).edit().putString("account","local-account").commit()
 val dpiName="Hchat_dpi_override_config"
 Store.preferences(enhance,dpiName).edit().putBoolean("dpi_override_enable",true).putInt("dpi_override_value",333).commit()
  val monetName="Hchat_monet_engine_config"
  Store.preferences(enhance,monetName).edit().putString("settings_theme_mode","DARK").putInt("settings_theme_seed_color",0xff336699.toInt())
   .putString("settings_theme_palette_style","VIBRANT").putString("settings_theme_color_spec","SPEC_2025").putBoolean("settings_theme_dynamic_wallpaper",false)
   .putString("monet_bubble_style","PRO").putBoolean("monet_multi_scene_corners",false).putBoolean("enabled",true).commit()
  val retiredMonet=listOf("Hchat_monet_engine","Hchat_monet_module_generator")
  retiredMonet.forEach { Store.preferences(enhance,it).edit().putBoolean("retired",true).commit() }
 val inputName="Hchat_chat_input_menu_config"
 Store.preferences(enhance,inputName).edit().putBoolean("enable",true).putBoolean("send_card_message",false)
  .putBoolean("send_voice_file",true).putInt("bubble_transparency",37)
  .putString("bubble_background","#123456").putString("bubble_capsule","#ABCDEF")
  .putString("bubble_foreground","#112233").commit()
 val aggregateName="Hchat_message_menu_aggregate_config"
 Store.preferences(enhance,aggregateName).edit().putBoolean("message_menu_aggregate_enable",true)
  .putString("panel_color","#80112233").putString("module_capsule_color","#AABBCC")
  .putString("plugin_capsule_color","#DDEEFF").putString("foreground_color","").commit()
 val highlightName="Hchat_mention_highlight_config"
 Store.preferences(enhance,highlightName).edit().putString("mention_highlight_capsule_color","#80112233").commit()
 val enhanceZip=File(base,"enhance.zip");HchatConfigBackup.exportToUri(enhance,Uri(enhanceZip))
 java.util.zip.ZipFile(enhanceZip).use { archive ->
  val prefs=JSONObject(archive.getInputStream(archive.getEntry("config.json")).bufferedReader().readText()).getJSONObject("prefs")
  check(!prefs.has(autoMuteRuntime))
  check(retiredMonet.none { prefs.has(it) })
  val mute=prefs.getJSONObject(autoMuteName)
  check(mute.length()==1 && mute.has("enable"))
  check(prefs.getJSONObject(dpiName).getJSONObject("dpi_override_value").getInt("value")==333)
  check(prefs.getJSONObject(inputName).getJSONObject("bubble_transparency").getInt("value")==37)
  check(prefs.getJSONObject(inputName).getJSONObject("bubble_background").getString("value")=="#123456")
  check(prefs.getJSONObject(aggregateName).getJSONObject("panel_color").getString("value")=="#80112233")
 }
 HchatConfigBackup.importFromUri(enhanceOut,Uri(enhanceZip))
 check(Store.preferences(enhanceOut,autoMuteName).getBoolean("enable",false))
 check(Store.preferences(enhanceOut,autoMuteName).all.keys==setOf("enable"))
 check(Store.preferences(enhanceOut,dpiName).getInt("dpi_override_value",0)==333)
 check(Store.preferences(enhanceOut,dpiName).getBoolean("dpi_override_enable",false))
 for (name in listOf(monetName,inputName,aggregateName)) {
  val original=Store.preferences(enhance,name).all
  check(original.isNotEmpty() && Store.preferences(enhanceOut,name).all==original)
 }
 println("PASS runtime Monet palette, bubbles, corners; input menu switches, transparency and three palette colors archive round trip")
 println("PASS aggregate menu switch and four capsule palettes archive round trip, including alpha and empty auto-theme value")
 check(Store.preferences(enhanceOut,highlightName).getString("mention_highlight_capsule_color",null)=="#80112233")
 val oldMute=JSONObject().put("enable",JSONObject().put("type","boolean").put("value",false))
  .put("account",JSONObject().put("type","string").put("value","foreign-account"))
  .put("baseline_ready",JSONObject().put("type","boolean").put("value",true))
 for (key in listOf("baseline_groups","processed_groups")) {
  oldMute.put(key,JSONObject().put("type","string").put("value","foreign-groups"))
 }
  val oldStores=JSONObject().put(autoMuteName,oldMute)
  retiredMonet.forEach { oldStores.put(it,oldMute) }
  val oldMuteFile=File(base,"old-mute.json").apply{writeText(JSONObject().put("format","HchatConfigBackup").put("version",1).put("prefs",oldStores).toString())}
  HchatConfigBackup.importFromUri(enhanceOut,Uri(oldMuteFile))
  check(retiredMonet.all { Store.preferences(enhanceOut,it).all.isEmpty() })
  check(Store.preferences(enhanceOut,monetName).all==Store.preferences(enhance,monetName).all)
 check(Store.preferences(enhanceOut,autoMuteName).all.keys==setOf("enable"))
 check(!Store.preferences(enhanceOut,autoMuteName).getBoolean("enable",true))
 check(Store.runtimePreferences(enhanceOut,autoMuteRuntime).getString("account",null)=="local-account")
 println("PASS DPI, mention capsule and auto-mute config round trip; current/legacy runtime excluded, local account unchanged")
 // Commit failure after resource replacement must restore both preferences and resource.
 val target=File(Store.resourceDirectory(b,"future"),"image.png");target.writeText("before")
 out.edit().putInt("i",99).commit();FastKV.failName="Hchat_brand_new_feature";FastKV.failOnce=true
 check(runCatching{HchatConfigBackup.importFromUri(b,Uri(backup))}.isFailure)
 check(out.getInt("i",0)==99 && target.readText()=="before")
 val evil=File(base,"evil.zip")
 ZipOutputStream(evil.outputStream()).use{it.putNextEntry(ZipEntry("resources/resources/../escape"));it.write(byteArrayOf(1));it.closeEntry()}
 check(runCatching{HchatConfigBackup.importFromUri(b,Uri(evil))}.isFailure)
 // Symbolic links must not escape a managed directory.
 val external=File(base,"outside").apply{mkdirs()}
 if (System.getProperty("os.name").startsWith("Windows")) {
  println("SKIP Windows symlink creation requires host privilege; Linux CI executes the unchanged symlink escape case")
 } else {
  java.nio.file.Files.createSymbolicLink(File(Store.resourceDirectory(b,"future"),"link").toPath(),external.toPath())
  val bad=File(base,"link.zip")
  ZipOutputStream(bad.outputStream()).use{it.putNextEntry(ZipEntry("resources/resources/future/link/bad"));it.write(byteArrayOf(1));it.closeEntry()}
  check(runCatching{HchatConfigBackup.importFromUri(b,Uri(bad))}.isFailure)
  println("PASS symbolic link escape rejection")
 }
 println("PASS: automatic new/unopened stores; runtime exclusion; all value types; resources; path relocation; legacy JSON; validation; commit rollback; traversal")
}
'''}
with tempfile.TemporaryDirectory() as td:
 p=Path(td)
 for n,s in sources.items():(p/n).write_text(s,encoding='utf-8')
 classes=p/'classes';classes.mkdir()
 production=[repo/'app/src/main/java/t/mma'/path for path in (
  'hooks/items/screenshotforward/ScreenshotForwardSettings.kt',
  'hooks/items/mentionextension/MentionSelectionMemory.kt',
  'hooks/items/mentionextension/AvatarMentionSettings.kt',
  'hooks/items/automerge/AutoMergeSettings.kt',
  'hooks/items/conversationlistbeauty/ConversationListBeautySettings.kt',
  'hooks/items/floatingfooter/FooterPolicy.kt',
  'hooks/items/globalbackground/BackgroundPolicy.kt',
  'hooks/items/globalbackground/GlobalBackgroundSettings.kt',
  'hooks/items/groupbar/GroupBarStore.kt',
  'hooks/items/groupautomute/GroupAutoMuteSettings.kt',
  'hooks/items/voicepreview/VoicePreviewSettings.kt',
  'hooks/items/quoteai/QuoteAiModels.kt',
  'preferences/HchatStorage.kt','preferences/ConversationGroupingExclusion.kt',
  'ui/miuix/HchatConfigBackup.kt',
 )]
 if os.name == 'nt':
  # Android production uses POSIX paths; adapt separators in a temporary JVM copy.
  # Archive validation and transaction code remain otherwise unchanged.
  original=production[-1];text=original.read_text(encoding='utf-8')
  adaptations={
   'rootDir.canonicalPath + "/" + path':'rootDir.canonicalPath + File.separator + path.replace(\'/\', File.separatorChar)',
   'root.canonicalPath + "/" + relative':'root.canonicalPath + File.separator + relative.replace(\'/\', File.separatorChar)',
   'value.startsWith("$oldRoot/")':'value.startsWith(oldRoot + File.separator)',
  }
  for before,after in adaptations.items():
   assert before in text,before
   text=text.replace(before,after)
  host=p/'HchatConfigBackup.kt';host.write_text(text,encoding='utf-8');production[-1]=host
  print('Windows JVM host: three explicit separator adaptations in temporary copy; repository production untouched',flush=True)
 subprocess.run(['java','-Xmx384m','-cp',str(lib/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',os.pathsep.join(map(str,[stdlib,jsonjar])),'-d',str(classes),*[str(p/n) for n in sources],*map(str,production)],check=True,timeout=60)
 subprocess.run(['java','-cp',os.pathsep.join(map(str,[classes,stdlib,jsonjar])),'t.mma.ui.miuix.MainKt',str(p/'data')],check=True,timeout=30)
