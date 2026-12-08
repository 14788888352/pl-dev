"""Execute the exact album helper with deterministic MediaStore/Handler doubles.

Verifies complete byte copies, MIME/name policy, modern/legacy publication and
rollback, background IO, duplicate admission and feedback after panel disposal.
The panel suite separately typechecks this helper against the real Android SDK.
"""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import runpy
import subprocess
import tempfile

_HELPERS = runpy.run_path(str(Path(__file__).with_name("test_quote_ai_panel.py")))
REPO, BASE = _HELPERS["REPO"], _HELPERS["BASE"]
compiler_tools, compile_kotlin, sdk_path = (_HELPERS[name] for name in ("compiler_tools", "compile_kotlin", "sdk_path"))

STUBS = {
    "Manifest.kt": '''package android
object Manifest {object permission {const val WRITE_EXTERNAL_STORAGE="android.permission.WRITE_EXTERNAL_STORAGE"}}
''',
    "PackageManager.kt": '''package android.content.pm
object PackageManager {const val PERMISSION_GRANTED=0;const val PERMISSION_DENIED=-1}
''',
    "Uri.kt": '''package android.net
data class Uri(val value:String)
''',
    "ContentValues.kt": r'''package android.content
class ContentValues {
 val values=LinkedHashMap<String,Any>()
 fun put(key:String,value:String){values[key]=value}
 fun put(key:String,value:Int){values[key]=value}
 fun string(key:String)=values[key] as? String
 fun int(key:String)=values[key] as? Int
}
''',
    "Context.kt": r'''package android.content
open class Context(val contentResolver:ContentResolver=ContentResolver()) {
 open val applicationContext:Context get()=this
 var permission=android.content.pm.PackageManager.PERMISSION_GRANTED
 var permissionChecks=0
 fun checkSelfPermission(name:String):Int {ContentResolver.offMain();permissionChecks++;return permission}
}
''',
    "ContentResolver.kt": r'''package android.content
import android.net.Uri
import android.provider.MediaStore.Images.Media
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
open class ContentResolver {
 data class Entry(val uri:Uri,val values:ContentValues,var bytes:ByteArray=byteArrayOf(),var published:Boolean=false)
 val entries=LinkedHashMap<Uri,Entry>()
 val inserts=mutableListOf<Entry>()
 val deleted=mutableListOf<Uri>()
 var failure=""
 var updates=0
 var entered:CountDownLatch?=null
 var release:CountDownLatch?=null
 fun insert(collection:Uri,values:ContentValues):Uri? {
  offMain();check(collection==Media.EXTERNAL_CONTENT_URI)
  if(failure=="insert-throw")throw IOException("fixture insert")
  if(failure=="insert-null")return null
  val uri=Uri("image-${inserts.size}")
  val entry=Entry(uri,values)
  entries[uri]=entry;inserts+=entry
  return uri
 }
 fun openOutputStream(uri:Uri,mode:String):OutputStream? {
  offMain();check(mode=="w")
  entered?.countDown();check(release?.await(5,TimeUnit.SECONDS)!=false){"copy never released"}
  if(failure=="open-throw")throw IOException("fixture open")
  if(failure=="open-null")return null
  val entry=entries.getValue(uri)
  val legacy=entry.values.string(Media.DATA)?.let(::File)
  val sink=legacy?.outputStream()
  val bytes=ByteArrayOutputStream()
  return object:OutputStream(){
   override fun write(value:Int){write(byteArrayOf(value.toByte()),0,1)}
   override fun write(buffer:ByteArray,offset:Int,count:Int){
    offMain()
    if(failure=="write"){
     val partial=minOf(count,7);bytes.write(buffer,offset,partial);sink?.write(buffer,offset,partial)
     throw IOException("fixture partial write")
    }
    bytes.write(buffer,offset,count);sink?.write(buffer,offset,count)
   }
   override fun close(){
    offMain();sink?.close();entry.bytes=bytes.toByteArray()
    if(failure=="close")throw IOException("fixture close")
   }
  }
 }
 fun update(uri:Uri,values:ContentValues,selection:String?,args:Array<String>?):Int {
  offMain();updates++;check(values.int(Media.IS_PENDING)==0)
  if(failure=="update-throw")throw IOException("fixture publish")
  if(failure=="update-zero")return 0
  val entry=entries.getValue(uri)
  check(entry.bytes.isNotEmpty());check(entry.values.int(Media.IS_PENDING)==1)
  entry.published=true;return 1
 }
 fun delete(uri:Uri,selection:String?,args:Array<String>?):Int {
  offMain();deleted+=uri
  // Legacy file cleanup must also work when the provider leaves its DATA file behind.
  return if(entries.remove(uri)!=null)1 else 0
 }
 companion object {
  lateinit var uiThread:Thread
  val ioThreads=java.util.concurrent.CopyOnWriteArrayList<String>()
  fun offMain(){check(Thread.currentThread()!==uiThread){"storage IO on UI thread"};ioThreads+=Thread.currentThread().name}
 }
}
''',
    "MediaStore.kt": '''package android.provider
import android.net.Uri
object MediaStore {object Images {object Media {
 const val DISPLAY_NAME="display_name";const val MIME_TYPE="mime_type";const val RELATIVE_PATH="relative_path"
 const val IS_PENDING="is_pending";const val DATA="_data"
 val EXTERNAL_CONTENT_URI=Uri("external-images")
}}}
''',
    "Build.kt": '''package android.os
object Build {object VERSION {@JvmField var SDK_INT=36};object VERSION_CODES {const val Q=29}}
''',
    "Environment.kt": r'''package android.os
import java.io.File
object Environment {
 const val DIRECTORY_PICTURES="Pictures"
 lateinit var root:File
 var publicDirectoryCalls=0
 fun getExternalStoragePublicDirectory(type:String):File {
  android.content.ContentResolver.offMain();publicDirectoryCalls++;check(type==DIRECTORY_PICTURES)
  return File(root,type)
 }
}
''',
    "BitmapFactory.kt": r'''package android.graphics
import java.io.File
object BitmapFactory {
 class Options {var inJustDecodeBounds=false;var outWidth=0;var outHeight=0;var outMimeType:String?=null}
 fun decodeFile(path:String,options:Options):Any? {
  android.content.ContentResolver.offMain();check(options.inJustDecodeBounds){"full bitmap decoded by album"}
  val type=File(path).inputStream().bufferedReader().use{it.readLine()}
  if(type=="invalid")return null
  options.outWidth=6000;options.outHeight=4000
  options.outMimeType=type.takeUnless{it=="no-mime"}
  return null
 }
}
''',
    "MimeTypeMap.kt": '''package android.webkit
class MimeTypeMap {fun getExtensionFromMimeType(mime:String):String?=when(mime){"image/tiff"->"tiff";"image/bad"->"../bad";else->null}
 companion object {fun getSingleton()=MimeTypeMap()}}
''',
    "Looper.kt": '''package android.os
class Looper {companion object {fun getMainLooper()=Looper()}}
''',
    "Handler.kt": r'''package android.os
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
class Handler(looper:Looper) {
 fun post(runnable:Runnable):Boolean {queue.put(runnable);return true}
 companion object {
  val queue=LinkedBlockingQueue<Runnable>()
  fun take(){check(Thread.currentThread()===android.content.ContentResolver.uiThread);checkNotNull(queue.poll(5,TimeUnit.SECONDS)){"missing album callback"}.run()}
 }
}
''',
    "Toast.kt": r'''package android.widget
import android.content.Context
class Toast(private val context:Context,private val message:String) {
 fun show(){check(Thread.currentThread()===android.content.ContentResolver.uiThread);shown+=context to message}
 companion object {
  const val LENGTH_SHORT=0
  val shown=mutableListOf<Pair<Context,String>>()
  fun makeText(context:Context,text:CharSequence,duration:Int)=Toast(context,text.toString())
 }
}
''',
}

MAIN = r'''package t.mma.hooks.items.quoteai
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.provider.MediaStore.Images.Media
import android.widget.Toast
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
private var checks=0
private fun expect(value:Boolean,label:String){check(value){label};checks++}
private fun fixture(directory:File,name:String,mime:String):File=File(directory,name).apply{
 parentFile.mkdirs();writeBytes((mime+"\n").toByteArray()+ByteArray(180_137){(it*31%251).toByte()})
}
private fun finish(album:QuoteAiAlbum){Handler.take();expect(!album.saving,"save flag reset on main")}
fun main(args:Array<String>){
 ContentResolver.uiThread=Thread.currentThread()
 val root=File(args[0]).apply{mkdirs()};Environment.root=File(root,"public")
 val first=fixture(root,"generated-wrong.jpg","image/png")
 val second=fixture(root,"generated-wrong.png","image/jpeg")
 val original=fixture(root,"quoted-original.png","image/webp")
 // Production selection chooses the complete second result, independent of the quoted original.
 val panel=QuoteAiPanelState(QuoteAiTaskSnapshot("images",description="quote",imageTask=true,
  originalImage=original,phase=QuoteAiTaskPhase.READY,resultImages=listOf(first,second)))
 expect(panel.select(1) && panel.canSave(true),"select the second result")
 val resolver=ContentResolver();val application=Context(resolver)
 val activity=object:Context(){override val applicationContext:Context get()=application}
 var callbacks=0
 val album=QuoteAiAlbum(activity){callbacks++}
 resolver.entered=CountDownLatch(1);resolver.release=CountDownLatch(1)
 expect(album.save(panel.selectedImage!!),"save selected result admitted")
 expect(resolver.entered!!.await(5,TimeUnit.SECONDS),"worker reached output open")
 expect(album.saving && !album.save(second) && !album.save(first),"repeated clicks cannot enqueue copies")
 resolver.release!!.countDown();finish(album)
 expect(callbacks==1 && album.isSaved(second) && !album.isSaved(first),"one callback and selected path recorded")
 val saved=resolver.inserts.single()
 expect(saved.bytes.contentEquals(second.readBytes()) && !saved.bytes.contentEquals(original.readBytes()),"entire selected result bytes, never original or sampled comparison")
 expect(saved.values.string(Media.MIME_TYPE)=="image/jpeg" && saved.values.string(Media.DISPLAY_NAME)!!.endsWith(".jpg"),"actual JPEG MIME and extension override .png source name")
 expect(saved.values.string(Media.RELATIVE_PATH)=="Pictures/Hchat" && saved.published && resolver.updates==1,"Q+ pending row published in Pictures/Hchat after copy")
 expect(Media.DATA !in saved.values.values && application.permissionChecks==0 && Environment.publicDirectoryCalls==0,"modern saves use scoped MediaStore without legacy path or permission")
 expect(!album.save(second) && resolver.inserts.size==1,"already saved result duplicate suppressed")
 expect(Toast.shown.last()==application to "已保存到相册","feedback uses application context")
 expect(album.save(first),"another result can be saved after previous copy")
 finish(album);expect(album.isSaved(first) && resolver.inserts.size==2,"both generated results independently tracked")
 expect(resolver.inserts.last().bytes.contentEquals(first.readBytes()),"PNG full byte copy")
 album.close();expect(!album.save(fixture(root,"after-close","image/png")),"closed helper denies further admission")
 // File extension is never trusted; Android's bounds MIME controls saved type and suffix.
 for((reported,mime,extension) in listOf(Triple("image/png","image/png","png"),Triple("image/webp","image/webp","webp"),
  Triple("image/gif","image/gif","gif"),Triple("image/heic","image/heic","heic"),Triple("image/avif","image/avif","avif"),
  Triple("IMAGE/JPG","image/jpeg","jpg"),Triple("image/tiff","image/tiff","tiff"))){
  val r=ContentResolver();val a=QuoteAiAlbum(Context(r)){}
  val file=fixture(root,"type-$extension-${checks}.dat",reported)
  expect(a.save(file),"format admitted: $reported");finish(a)
  val entry=r.inserts.single()
  expect(entry.values.string(Media.MIME_TYPE)==mime && entry.values.string(Media.DISPLAY_NAME)!!.endsWith(".$extension"),"format detected: $reported")
  expect(entry.bytes.contentEquals(file.readBytes()) && entry.published,"format copied without re-encoding: $reported")
  a.close()
 }
 for(version in listOf(29,30,33,36)){
  Build.VERSION.SDK_INT=version
  val r=ContentResolver();val context=Context(r).apply{permission=PackageManager.PERMISSION_DENIED};val a=QuoteAiAlbum(context){}
  expect(a.save(first),"modern API boundary admitted: $version");finish(a)
  expect(r.entries.values.single().published && context.permissionChecks==0,"API $version uses scoped pending publication without old permission");a.close()
 }
 // Every failed modern transaction rolls back its pending row; failed saves remain retryable.
 for(failure in listOf("insert-null","insert-throw","open-null","open-throw","write","close","update-zero","update-throw")){
  val r=ContentResolver().apply{this.failure=failure};val context=Context(r);val a=QuoteAiAlbum(context){}
  expect(a.save(first),"failure admitted: $failure");finish(a)
  expect(!a.isSaved(first) && r.entries.isEmpty(),"failure leaves no visible/pending row: $failure")
  expect(r.inserts.all{it.uri in r.deleted},"all failed rows deleted: $failure")
  expect(Toast.shown.last().second.startsWith("保存失败"),"failure feedback: $failure")
  r.failure="";expect(a.save(first),"failure retry admitted: $failure");finish(a)
  expect(a.isSaved(first) && r.entries.size==1 && r.entries.values.single().published,"retry publishes cleanly: $failure")
  a.close()
 }
 for(mime in listOf("invalid","no-mime","text/html","image/unknown","image/bad")){
  val r=ContentResolver();val a=QuoteAiAlbum(Context(r)){}
  val file=fixture(root,"invalid-${checks}.png",mime)
  expect(a.save(file),"validation runs off main: $mime");finish(a)
  expect(!a.isSaved(file) && r.inserts.isEmpty(),"invalid/unsupported formats never insert: $mime");a.close()
 }
 for(file in listOf(File(root,"missing.png"),File(root,"empty.png").apply{writeBytes(byteArrayOf())})){
  val r=ContentResolver();val a=QuoteAiAlbum(Context(r)){}
  expect(a.save(file),"source check runs off main");finish(a)
  expect(r.inserts.isEmpty() && !a.isSaved(file),"missing/empty source produces no row");a.close()
 }
 // minSdk 27 and Android 28 both require host storage permission and use DATA, not Q-only columns.
 for(version in listOf(27,28)){
  Build.VERSION.SDK_INT=version
  val deniedResolver=ContentResolver();val denied=Context(deniedResolver).apply{permission=PackageManager.PERMISSION_DENIED}
  val blocked=QuoteAiAlbum(denied){}
  expect(blocked.save(first),"legacy permission checked off main");finish(blocked)
  expect(deniedResolver.inserts.isEmpty() && !blocked.isSaved(first),"legacy denied permission leaves no row")
  expect(Toast.shown.last().second.contains("权限"),"legacy denied permission explains retry");blocked.close()
  val r=ContentResolver();val context=Context(r);val a=QuoteAiAlbum(context){}
  expect(a.save(second),"legacy admitted: $version");finish(a)
  val entry=r.inserts.single();val target=File(entry.values.string(Media.DATA)!!)
  expect(context.permissionChecks==1 && target.isFile && target.readBytes().contentEquals(second.readBytes()),"legacy full bytes and host permission: $version")
  expect(entry.values.string(Media.MIME_TYPE)=="image/jpeg" && target.name.endsWith(".jpg"),"legacy actual MIME/suffix: $version")
  expect(Media.RELATIVE_PATH !in entry.values.values && Media.IS_PENDING !in entry.values.values && r.updates==0,"legacy avoids Q-only columns: $version");a.close()
  for(failure in listOf("open-null","write","close")){
   val failed=ContentResolver().apply{this.failure=failure};val f=QuoteAiAlbum(Context(failed)){}
   expect(f.save(first),"legacy failing copy admitted: $failure");finish(f)
   expect(failed.entries.isEmpty() && failed.inserts.all{!File(it.values.string(Media.DATA)!!).exists()},"legacy failure removes row and partial DATA file: $failure");f.close()
  }
 }
 // A completed user save survives close and shows feedback, while the detached panel callback stays silent.
 Build.VERSION.SDK_INT=36
 val lateResolver=ContentResolver().apply{entered=CountDownLatch(1);release=CountDownLatch(1)}
 val lateApp=Context(lateResolver);var afterClose=0
 val late=QuoteAiAlbum(lateApp){afterClose++}
 expect(late.save(second),"late save admitted");expect(lateResolver.entered!!.await(5,TimeUnit.SECONDS),"late copy entered")
 late.close();lateResolver.release!!.countDown();finish(late)
 expect(afterClose==0 && lateResolver.entries.values.single().published,"dismiss preserves admitted save without touching disposed panel")
 expect(Toast.shown.last()==lateApp to "已保存到相册","success feedback after panel close")
 val failedResolver=ContentResolver().apply{failure="write";entered=CountDownLatch(1);release=CountDownLatch(1)}
 val failedApp=Context(failedResolver);val failedLate=QuoteAiAlbum(failedApp){error("disposed callback")}
 expect(failedLate.save(first),"late failure admitted");expect(failedResolver.entered!!.await(5,TimeUnit.SECONDS),"late failing copy entered")
 failedLate.close();failedResolver.release!!.countDown();finish(failedLate)
 expect(failedResolver.entries.isEmpty() && Toast.shown.last().first===failedApp && Toast.shown.last().second.startsWith("保存失败"),"failure cleanup and feedback after close")
 expect(ContentResolver.ioThreads.isNotEmpty() && ContentResolver.ioThreads.all{it=="Hchat-QuoteAi-Album"},"all resolver/file metadata work uses background album worker")
 println("PASS production album helper: $checks assertions; selected complete bytes; PNG/JPEG/WebP/GIF/HEIC/AVIF/fallback MIME; Q+ pending publish/rollback; API27/28 permission/DATA/partial cleanup; retries; duplicate gate; app feedback after close; worker IO")
}
'''


def main() -> None:
    checked = [BASE / name for name in ("QuoteAiAlbum.kt", "QuoteAiPanelLogic.kt", "QuoteAiTaskState.kt", "QuoteAiTaskPanel.kt")]
    hashes = lambda: {str(path.relative_to(REPO)): hashlib.sha256(path.read_bytes()).hexdigest() for path in checked}
    before = hashes()
    try:
        java, lib, std = compiler_tools()
        temp_root = Path(os.environ.get("HCHAT_TEST_TMP", str(REPO.parent.parent)))
        with tempfile.TemporaryDirectory(prefix="qalbum-", dir=temp_root) as td:
            temp = Path(td)
            sources = [BASE / name for name in ("QuoteAiAlbum.kt", "QuoteAiPanelLogic.kt", "QuoteAiTaskState.kt")]
            fixtures = STUBS | {"Result.kt": _HELPERS["RESULT"], "Log.kt": _HELPERS["LOG"], "Main.kt": MAIN}
            output = compile_kotlin(java, lib, std, temp / "logic", sources, fixtures)
            subprocess.run([java, "-cp", os.pathsep.join(map(str, [output, std])),
                            "t.mma.hooks.items.quoteai.MainKt", str(temp / "data")], check=True, timeout=40)
            sdk = compile_kotlin(java, lib, std, temp / "sdk", [BASE / "QuoteAiAlbum.kt"], {"Log.kt": _HELPERS["LOG"]}, sdk_path())
            assert (sdk / "t/mma/hooks/items/quoteai/QuoteAiAlbum.class").is_file()
        print("PASS album real Android SDK typecheck: MediaStore, pending publication, ContentResolver streams, BitmapFactory bounds MIME, API-gated legacy storage, Toast, Handler and executor")
        print("Boundary: exact production helper executes with deterministic Android doubles and real JVM file streams; real Android SDK signatures compile; no Android device/MediaProvider/APK execution")
    finally:
        after = hashes()
        changed = [name for name in before if before[name] != after[name]]
        if changed:
            raise RuntimeError("Production sources changed during album regression; rerun required: " + ", ".join(changed))
        digest = hashlib.sha256("\n".join(f"{name}:{value}" for name, value in sorted(after.items())).encode()).hexdigest()
        print(f"PASS album production SHA256 unchanged: {digest} ({len(after)} sources)")


if __name__ == "__main__":
    main()
