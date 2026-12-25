"""Exercise the complete production artwork store and picker without Gradle.

Android result/lifecycle and Bitmap/Movie APIs are explicit JVM doubles. ImageIO supplies
real PNG/GIF bytes for copy/decode/failure/round-trip checks; this is not device proof.
The SDK UI suite separately compiles both production files against Android APIs.
"""
from pathlib import Path
import os
import subprocess
import tempfile
from test_voice_floating_player import JAVA, LIB, STDLIB, STUBS as PLAYER_STUBS

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'app/src/main/java/t/mma/hooks/items/voicepreview'
STUBS = {
    'Context.kt': '''package android.content
import java.io.File
open class Context(val cacheDir:File, val contentResolver:ContentResolver) {
 open val applicationContext:Context get()=this
}
class ContentResolver {
 var opened=0
 fun openInputStream(uri:android.net.Uri):java.io.InputStream? {opened++;return File(uri.path).inputStream()}
}
class Intent(val action:String) {
 var type:String?=null;var data:android.net.Uri?=null;var flags=0
 fun addCategory(value:String)=this
 fun addFlags(value:Int)=apply{flags=flags or value}
 companion object {const val ACTION_OPEN_DOCUMENT="android.intent.action.OPEN_DOCUMENT";const val CATEGORY_OPENABLE="android.intent.category.OPENABLE";const val FLAG_GRANT_READ_URI_PERMISSION=1}
}
''' + 'interface SharedPreferences' + PLAYER_STUBS['Context.kt'].split('interface SharedPreferences', 1)[1],
    'Activity.kt': '''package android.app
import android.content.*
import android.os.Bundle
import java.io.File
open class Application(root:File):Context(File(root,"cache").apply{mkdirs()},ContentResolver()) {
 interface ActivityLifecycleCallbacks {
  fun onActivityCreated(activity:Activity,state:Bundle?);fun onActivityStarted(activity:Activity)
  fun onActivityResumed(activity:Activity);fun onActivityPaused(activity:Activity);fun onActivityStopped(activity:Activity)
  fun onActivitySaveInstanceState(activity:Activity,state:Bundle);fun onActivityDestroyed(activity:Activity)
 }
 val callbacks=linkedSetOf<ActivityLifecycleCallbacks>()
 fun registerActivityLifecycleCallbacks(value:ActivityLifecycleCallbacks){check(callbacks.add(value))}
 fun unregisterActivityLifecycleCallbacks(value:ActivityLifecycleCallbacks){check(callbacks.remove(value))}
 fun destroy(activity:Activity){activity.isDestroyed=true;callbacks.toList().forEach{it.onActivityDestroyed(activity)}}
}
class Activity(val application:Application):Context(application.cacheDir,application.contentResolver) {
 override val applicationContext get()=application
 var isFinishing=false;var isDestroyed=false
 data class Launch(val intent:Intent,val code:Int)
 var launch:Launch?=null
 fun startActivityForResult(intent:Intent,code:Int){launch=Launch(intent,code)}
 fun onActivityResult(code:Int,result:Int,data:Intent?){}
 fun deliver(code:Int,result:Int,data:Intent?){t.mma.hooks.core.HookRegistry.get().deliver(this,code,result,data)}
 companion object {const val RESULT_OK=-1;const val RESULT_CANCELED=0}
}
''',
    'Uri.kt': '''package android.net
class Uri(val path:String)
''',
    'Os.kt': PLAYER_STUBS['Os.kt'],
    'Bitmap.kt': '''package android.graphics
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
class Bitmap(val image:BufferedImage) {
 val width get()=image.width;val height get()=image.height;var isRecycled=false
 fun recycle(){isRecycled=true;recycled++}
 fun compress(format:CompressFormat,quality:Int,stream:java.io.OutputStream)=ImageIO.write(image,"png",stream)
 enum class CompressFormat{PNG}
 companion object{var recycled=0}
}
object BitmapFactory {
 class Options{var inJustDecodeBounds=false;var outWidth=0;var outHeight=0;var inSampleSize=1}
 fun decodeFile(path:String,options:Options):Bitmap?=runCatching {
  ImageIO.createImageInputStream(File(path)).use { input ->
   val readers=ImageIO.getImageReaders(input)
   if(!readers.hasNext())return@use null
   val reader=readers.next()
   try {
    reader.input=input;options.outWidth=reader.getWidth(0);options.outHeight=reader.getHeight(0)
    if(options.inJustDecodeBounds)return@use null
    val original=reader.read(0)
    val scaled=BufferedImage((original.width/options.inSampleSize).coerceAtLeast(1),(original.height/options.inSampleSize).coerceAtLeast(1),BufferedImage.TYPE_INT_ARGB)
    val graphics=scaled.createGraphics();try{graphics.drawImage(original,0,0,scaled.width,scaled.height,null)}finally{graphics.dispose()}
    Bitmap(scaled)
   }finally{reader.dispose()}
  }
 }.getOrNull()
}
class Movie(val widthValue:Int,val heightValue:Int) {
 fun width()=widthValue;fun height()=heightValue;fun setTime(time:Int)=false
  companion object {var decodes=0;fun decodeFile(path:String):Movie?=runCatching{
   decodes++
  val image=ImageIO.read(File(path))?:return@runCatching null
  Movie(image.width,image.height)
 }.getOrNull()}
}
''',
    'Storage.kt': '''package t.mma.preferences
import java.io.File
object HchatStorage {
 val prefs=android.content.Prefs()
 fun preferences(context:android.content.Context,name:String)=prefs
 fun resourceDirectory(context:android.content.Context,feature:String)=File(System.getProperty("artwork.root"),"Hchat/resources/$feature").apply{mkdirs()}
}
''',
    'Log.kt': PLAYER_STUBS['Log.kt'],
    'Hook.kt': '''package de.robv.android.xposed
open class XC_MethodHook {
 class MethodHookParam(val thisObject:Any,val args:Array<Any?>)
 open fun afterHookedMethod(param:MethodHookParam){}
 class Unhook
}
''',
    'Registry.kt': '''package t.mma.hooks.core
import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Method
class HookRegistry {
 val callbacks=linkedMapOf<Method,XC_MethodHook>()
 fun hook(method:Method,callback:XC_MethodHook):XC_MethodHook.Unhook{callbacks[method]=callback;return XC_MethodHook.Unhook()}
 fun deliver(owner:android.app.Activity,code:Int,result:Int,data:android.content.Intent?){callbacks.toList().forEach{(method,hook)->if(method.declaringClass.isInstance(owner))hook.afterHookedMethod(XC_MethodHook.MethodHookParam(owner,arrayOf(code,result,data)))}}
 companion object{private val instance=HookRegistry();fun get()=instance}
}
''',
    'Reflect.kt': '''package t.mma.utils
object KavaReflector {
 fun declaredMethods(clazz:Class<*>?):List<java.lang.reflect.Method> = clazz?.declaredMethods?.toList().orEmpty()
 fun accessible(method:java.lang.reflect.Method?)=method?.apply{isAccessible=true}
}
''',
    'Documents.kt': '''package t.mma.ui.miuix
fun android.content.Intent.preferSystemDocumentsUi(context:android.content.Context)=this
''',
}

TEST = '''package t.mma.hooks.items.voicepreview
import android.app.*
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.graphics.Bitmap
import t.mma.preferences.HchatStorage
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

fun flush() {
 val field=VoiceFloatingArtwork.javaClass.getDeclaredField("io").apply{isAccessible=true}
 val latch=CountDownLatch(1)
 (field.get(VoiceFloatingArtwork) as java.util.concurrent.Executor).execute{latch.countDown()}
 check(latch.await(10,TimeUnit.SECONDS));Handler.drain()
}
fun main() {
 val root=File(System.getProperty("artwork.root"));val app=Application(root);val owner=Activity(app)
 val image=File(root,"wide.png")
 val pixels=java.awt.image.BufferedImage(2048,1024,java.awt.image.BufferedImage.TYPE_INT_RGB)
 javax.imageio.ImageIO.write(pixels,"png",image)
 val results=mutableListOf<Boolean?>()
 fun pick(activity:Activity=owner,source:File?=image):AutoCloseable {
  val handle=VoiceFloatingArtworkPicker.launch(activity){results+=it}
  val launch=activity.launch!!
  check(launch.intent.action==Intent.ACTION_OPEN_DOCUMENT&&launch.intent.type=="image/*"&&launch.intent.flags==1)
  activity.deliver(launch.code,if(source==null)Activity.RESULT_CANCELED else Activity.RESULT_OK,
   source?.let{Intent("result").apply{data=Uri(it.path)}})
  return handle
 }
 val wrong=Activity(app)
 val handle=VoiceFloatingArtworkPicker.launch(owner){results+=it}
 val first=owner.launch!!
 wrong.deliver(first.code,Activity.RESULT_OK,Intent("result").apply{data=Uri(image.path)})
 check(app.contentResolver.opened==0&&results.isEmpty())
 owner.deliver(first.code,Activity.RESULT_OK,Intent("result").apply{data=Uri(image.path)})
 owner.deliver(first.code,Activity.RESULT_OK,Intent("result").apply{data=Uri(image.path)})
 flush();check(results==listOf(true)&&app.contentResolver.opened==1);handle.close()
 val target=File(root,"Hchat/resources/voice_floating/record.png")
 check(target.isFile&&VoiceFloatingArtwork.hasImage(app)&&app.callbacks.isEmpty())
 val original=target.readBytes();val revision=HchatStorage.prefs.getString(VoicePreviewSettings.KEY_FLOATING_ARTWORK,"")
  var loaded:VoiceFloatingArtwork.Image?=null;VoiceFloatingArtwork.load(app){loaded=it};flush()
  check(loaded!!.bitmap!!.width==512&&loaded!!.bitmap!!.height==256&&loaded!!.movie==null)
 println("PASS real production store/picker: image-only Android intent, owner identity, duplicate delivery once, bounded 512px decode and managed PNG")

 pick(source=null);check(results.last()==null)
 val broken=File(root,"broken.png").apply{writeText("invalid image")};pick(source=broken);flush();check(results.last()==false)
 val huge=File(root,"huge.png");java.io.RandomAccessFile(huge,"rw").use{it.setLength(16L*1024*1024+1)}
 pick(source=huge);flush();check(results.last()==false)
 check(target.readBytes().contentEquals(original)&&HchatStorage.prefs.getString(VoicePreviewSettings.KEY_FLOATING_ARTWORK,"")==revision)
 check(File(app.cacheDir,"hchat_voice_artwork").listFiles().orEmpty().isEmpty())
 println("PASS cancelled/corrupt/oversize input retains old image+revision and deletes source/staged cache files")

 val before=results.size
 val cancelled=VoiceFloatingArtworkPicker.launch(owner){results+=it};val late=owner.launch!!;cancelled.close()
 owner.deliver(late.code,Activity.RESULT_OK,Intent("result").apply{data=Uri(image.path)})
 flush();check(results.size==before&&app.callbacks.isEmpty()&&target.readBytes().contentEquals(original))
 val dead=Activity(app);VoiceFloatingArtworkPicker.launch(dead){results+=it};val deadLaunch=dead.launch!!
 app.destroy(dead);dead.deliver(deadLaunch.code,Activity.RESULT_OK,Intent("result").apply{data=Uri(image.path)})
 flush();check(results.size==before&&app.callbacks.isEmpty())
 val slots=(1..16).map { VoiceFloatingArtworkPicker.launch(owner){results+=it};owner.launch!!.code }
 check(slots.distinct().size==16)
 VoiceFloatingArtworkPicker.launch(owner){results+=it};check(results.last()==false)
 slots.forEach{owner.deliver(it,Activity.RESULT_CANCELED,null)}
 check(app.callbacks.isEmpty())
 var called=false;val recycled=Bitmap.recycled
 val loading=VoiceFloatingArtwork.load(app){called=true};loading.close();flush()
 check(!called&&Bitmap.recycled==recycled+1)
 println("PASS late/cancelled/destroyed picker results are inert, sixteen disjoint requests, full queue rejected, callbacks removed, cancelled decoded bitmap released")

 // Managed-resource bytes and preference value can be restored without a provider URI.
 val archive=java.io.ByteArrayOutputStream()
 java.util.zip.ZipOutputStream(archive).use { zip ->
  zip.putNextEntry(java.util.zip.ZipEntry("resources/voice_floating/record.png"));zip.write(original);zip.closeEntry()
 }
 var cleared=false;VoiceFloatingArtwork.clear(app){cleared=it};flush()
 check(cleared&&!target.exists()&&HchatStorage.prefs.getString(VoicePreviewSettings.KEY_FLOATING_ARTWORK,"")!=revision)
 java.util.zip.ZipInputStream(archive.toByteArray().inputStream()).use { zip ->
  check(zip.nextEntry.name=="resources/voice_floating/record.png");target.outputStream().use{zip.copyTo(it)}
 }
 HchatStorage.prefs.edit().putString(VoicePreviewSettings.KEY_FLOATING_ARTWORK,revision).apply()
 loaded=null;VoiceFloatingArtwork.load(app){loaded=it};flush()
  check(loaded!!.bitmap!!.width==512&&loaded!!.bitmap!!.height==256&&target.readBytes().contentEquals(original))
  // Real two-frame GIF bytes retain their animation; provider name/extension is irrelevant.
  val gif=File(root,"animation.dat")
  val writer=javax.imageio.ImageIO.getImageWritersByFormatName("gif").next()
  javax.imageio.ImageIO.createImageOutputStream(gif).use{out->
   writer.output=out;writer.prepareWriteSequence(null)
   for(color in listOf(0xff0000,0x0000ff)) {
    val frame=java.awt.image.BufferedImage(32,16,java.awt.image.BufferedImage.TYPE_INT_RGB)
    frame.setRGB(0,0,color);writer.writeToSequence(javax.imageio.IIOImage(frame,null,null),writer.defaultWriteParam)
   }
   writer.endWriteSequence();writer.dispose()
  }
  pick(source=gif);flush();check(results.last()==true&&target.readBytes().contentEquals(gif.readBytes()))
  loaded=null;VoiceFloatingArtwork.load(app){loaded=it};flush()
  check(loaded!!.movie!!.width()==32&&loaded!!.movie!!.height()==16&&loaded!!.bitmap==null)
  val gifOriginal=target.readBytes();val gifRevision=HchatStorage.prefs.getString(VoicePreviewSettings.KEY_FLOATING_ARTWORK,"")
  val gifArchive=java.io.ByteArrayOutputStream()
  java.util.zip.ZipOutputStream(gifArchive).use{zip->zip.putNextEntry(java.util.zip.ZipEntry("resources/voice_floating/record.png"));zip.write(gifOriginal);zip.closeEntry()}
  val invalid=File(root,"invalid.gif").apply{writeBytes("GIF89a".toByteArray())}
  pick(source=invalid);flush();check(results.last()==false&&target.readBytes().contentEquals(gifOriginal))
   val oversized=File(root,"wide.gif").apply{val bytes=gifOriginal.copyOf();bytes[6]=1;bytes[7]=16;writeBytes(bytes)}
   pick(source=oversized);flush();check(results.last()==false&&target.readBytes().contentEquals(gifOriginal))
   check(HchatStorage.prefs.getString(VoicePreviewSettings.KEY_FLOATING_ARTWORK,"")==gifRevision)
   fun gifBytes(width:Int=1,height:Int=1,frames:Int=1,frameWidth:Int=width):ByteArray {
    val out=java.io.ByteArrayOutputStream()
    fun word(value:Int){out.write(value and 255);out.write(value ushr 8)}
    out.write("GIF89a".toByteArray());word(width);word(height);out.write(byteArrayOf(0,0,0))
    repeat(frames){
     out.write(0x2c);word(0);word(0);word(frameWidth);word(height)
     out.write(byteArrayOf(0,2,2,0x44,1,0))
    }
    out.write(0x3b);return out.toByteArray()
   }
   val malformed=listOf(
    "frame-limit" to gifBytes(frames=257),
    "decoded-pixel-limit" to gifBytes(width=2048,height=2048,frames=5),
    "outside-canvas" to gifBytes(width=32,height=16,frameWidth=33),
    "no-frame" to gifBytes(frames=0),
    "unknown-block" to gifBytes().apply{this[13]=0x7f},
    "invalid-lzw" to gifBytes().apply{this[23]=1},
    "truncated-block" to gifBytes().copyOf(26),
    "missing-trailer" to gifOriginal.copyOf(gifOriginal.size-1))
   for((name,bytes) in malformed){
    val attempts=android.graphics.Movie.decodes
    val bad=File(root,"$name.gif").apply{writeBytes(bytes)}
    pick(source=bad);flush()
    check(results.last()==false&&android.graphics.Movie.decodes==attempts){"$name must reject before native decode"}
    check(target.readBytes().contentEquals(gifOriginal)&&HchatStorage.prefs.getString(VoicePreviewSettings.KEY_FLOATING_ARTWORK,"")==gifRevision)
    check(File(app.cacheDir,"hchat_voice_artwork").listFiles().orEmpty().isEmpty())
   }
   println("PASS GIF scanner rejects frame/pixel expansion, out-of-canvas descriptors, empty/unknown/LZW/truncated blocks and missing trailer before native decoding")
   VoiceFloatingArtwork.clear(app){};flush()
  java.util.zip.ZipInputStream(gifArchive.toByteArray().inputStream()).use{zip->check(zip.nextEntry!=null);target.outputStream().use{zip.copyTo(it)}}
  loaded=null;VoiceFloatingArtwork.load(app){loaded=it};flush();check(loaded!!.movie!=null&&target.readBytes().contentEquals(gifOriginal))
  pick(source=image);flush();loaded=null;VoiceFloatingArtwork.load(app){loaded=it};flush()
  check(results.last()==true&&loaded!!.bitmap!=null&&loaded!!.movie==null)
  println("PASS byte-preserving multi-frame GIF import/load/backup, corrupt and overlarge GIF retain prior image+revision, replace GIF with PNG")
 VoiceFloatingArtwork.clear(app){};flush();loaded=null;VoiceFloatingArtwork.load(app){loaded=it};flush();check(loaded==null)
 println("PASS managed-resource PNG/preference archive round trip, restore default deletes image and missing art returns null")
}
'''


def main():
    with tempfile.TemporaryDirectory(prefix='.voice-artwork-', dir=ROOT) as work:
        directory = Path(work)
        for name, content in {**STUBS, 'Test.kt': TEST}.items():
            (directory / name).write_text(content, encoding='utf-8')
        sources = [*directory.glob('*.kt'), *[SOURCE / name for name in (
            'VoicePreviewSettings.kt', 'VoiceFloatingArtwork.kt', 'VoiceFloatingArtworkPicker.kt')]]
        subprocess.run([JAVA, '-Xmx384m', '-cp', str(LIB / '*'),
                        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                        '-classpath', str(STDLIB), '-d', str(directory / 'classes'), *map(str, sources)],
                       check=True, timeout=90)
        subprocess.run([JAVA, '-Djava.awt.headless=true', '-Dartwork.root=' + str(directory), '-cp',
                        os.pathsep.join([str(directory / 'classes'), str(STDLIB)]),
                        't.mma.hooks.items.voicepreview.TestKt'], check=True, timeout=45)
    print('PASS production artwork/picker regressions; temporary files cleaned')


if __name__ == '__main__':
    main()
