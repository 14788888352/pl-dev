"""Exercise the real Java ImageApi cache metadata, original-only tokens and VFS refresh.

Reuses the native-service JVM harness and real KavaReflector/KavaRef. Host Android
Context/TextUtils, VFS/storage and database are fixtures; production ImageApi,
native service and WeChatMessage compile unchanged. No Gradle/device is required.
"""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

from test_wechat_image_download import ROOT, SOURCES, STUBS, compiler_tools, dependency, sdk_path

CACHE_STUBS = {
    "Context.java": '''package android.content;
import java.io.File;
import android.content.pm.PackageManager;
public class Context {
 private final File cache;
 public Context(File cache){this.cache=cache;}
 public File getCacheDir(){return cache;}
 public String getPackageName(){return "fixture";}
 public ClassLoader getClassLoader(){return getClass().getClassLoader();}
 public PackageManager getPackageManager(){return null;}
}
''',
    "TextUtils.java": '''package android.text;
public class TextUtils {public static boolean isEmpty(CharSequence s){return s==null || s.length()==0;}}
''',
    "Vfs.kt": '''package com.tencent.mm.vfs
import java.io.ByteArrayInputStream
import java.io.InputStream
class z6 {
 companion object {
  val files=mutableMapOf<String,ByteArray>()
  var opens=0
  var interruptRead=false
   var closed=0
  @JvmStatic fun E(path:String):InputStream? {
   opens++
   val bytes=files[path] ?: return null
   return object:ByteArrayInputStream(bytes) {
     override fun close() {closed++;super.close()}
    override fun read(buffer:ByteArray,offset:Int,length:Int):Int {
     val read=super.read(buffer,offset,length)
     if(interruptRead) Thread.currentThread().interrupt()
     return read
    }
   }
  }
 }
}
''',
    "Storage.kt": '''package t.mma.hooks.api.media
class NativeImageMessage
class ImageStorage {
 var bestPath=""
 var originalPath=""
 var mediumPath=""
 val originalFlags=mutableListOf<Boolean>()
 fun best(message:NativeImageMessage)=bestPath
 fun token(token:String,original:Boolean):String {
  originalFlags+=original
  return if(original) originalPath else mediumPath
 }
 companion object {
  val shared=ImageStorage()
  @JvmStatic fun instance()=shared
 }
}
''',
    "OriginalCache.kt": r'''package t.mma.hooks.api.media
import android.content.Context
import com.tencent.mm.vfs.z6
import t.mma.dexkit.DexFinder
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.model.WeChatMessage
import java.io.File

private var cases=0
private var assertions=0
private var failures=mutableListOf<String>()
private lateinit var root:File
private lateinit var api:WeChatImageApi
private val storage get()=ImageStorage.shared
private val db get()=WeChatApis.db!!
private fun msg(id:Long=123,svr:Long=987,type:Int=3,talker:String="room")=
 WeChatMessage(id,svr,type,2,0,1,talker,"<msg><img /></msg>","", "", "",0)
private fun expect(value:Boolean,reason:String){assertions++;check(value){reason}}
private fun test(name:String,action:()->Unit){
 cases++;WeChatApis.reset();z6.files.clear();z6.opens=0;z6.interruptRead=false;z6.closed=0
 storage.bestPath="";storage.originalPath="";storage.mediumPath="";storage.originalFlags.clear()
 val finder=DexFinder().apply{
  imageBestPathMethod=ImageStorage::class.java.getMethod("best",NativeImageMessage::class.java)
  imageTokenPathMethod=ImageStorage::class.java.getMethod("token",String::class.java,Boolean::class.javaPrimitiveType)
  imageStorageGetterMethod=ImageStorage::class.java.getMethod("instance")
 }
 api=WeChatImageApi(Context(File(root,"case-$cases").apply{mkdirs()}),finder,null)
 try{action();println("PASS $name")}
 catch(error:Throwable){failures+="$name: ${error.javaClass.simpleName}: ${error.message}";println("FAIL ${failures.last()}");error.printStackTrace()}
 finally{Thread.interrupted()}
}
fun main(args:Array<String>){
 root=File(args[0]).apply{mkdirs()}
 test("complete HD metadata is available before native installer"){
  db.images["987"]=longArrayOf(17,29,12,12);db.parents["29"]=longArrayOf(100,100)
  expect(!api.canDownloadForMessage(),"native service remains uninstalled")
  expect(api.originalLengthForMessage(msg())==100L,"read complete HD parent without native install")
  expect(db.closed==db.queries.size && db.closed==2,"both metadata cursors close")
  expect(WeChatApis.queue.requests.isEmpty(),"cache read never submits network")
 }
 test("parent availability state distinguishes missing rows from legacy DTO construction"){
  db.images["987"]=longArrayOf(17,29,12,12);db.parents["29"]=longArrayOf(100,100)
  val present=api.imageDownloadInfoForMessage(msg())!!
  expect(present.originalRecordAvailable,"real parent cursor marks the original row available")
  db.parents.clear()
  val missing=api.imageDownloadInfoForMessage(msg())!!
  expect(!missing.originalRecordAvailable && missing.completeLength(true)==0L,"missing parent is not an original completion")
  val legacy=WeChatImageApi.ImageDownloadInfo(17,29,12,12,100,100)
  expect(legacy.originalRecordAvailable && legacy.completeLength(true)==100L,"six-argument constructor keeps legacy positive-parent semantics")
  val explicitMissing=WeChatImageApi.ImageDownloadInfo(17,29,12,12,100,100,false)
  expect(!explicitMissing.originalRecordAvailable && explicitMissing.completeLength(true)==0L,"seven-argument constructor can represent a missing parent")
 }
 test("normal or partial original metadata never certifies HD"){
  db.images["987"]=longArrayOf(17,0,12,12)
  expect(api.originalLengthForMessage(msg())==0L,"complete normal record excluded")
  db.images["987"]=longArrayOf(17,29,12,12);db.parents["29"]=longArrayOf(99,100)
  expect(api.originalLengthForMessage(msg())==0L,"partial HD excluded")
  db.parents["29"]=longArrayOf(101,100)
  expect(api.originalLengthForMessage(msg())==0L,"overlong HD excluded")
  expect(db.closed==db.queries.size,"partial metadata cursors close")
 }
 test("invalid identity skips cache database"){
  for(message in listOf(msg(id=0),msg(svr=0),msg(type=1),msg(talker="")))
   expect(api.originalLengthForMessage(message)==0L,"invalid identity fails closed")
  expect(db.queries.isEmpty(),"no invalid database query")
 }
 test("original token invokes true branch without medium fallback"){
  val original=File(root,"original.bin").apply{writeBytes(byteArrayOf(1,2,3,4))}
  val medium=File(root,"medium.bin").apply{writeBytes(ByteArray(100))}
  storage.originalPath=original.absolutePath;storage.mediumPath=medium.absolutePath
  expect(api.resolveOriginalPathToken("THUMBNAIL://token")==original.absolutePath,"original branch selected")
  expect(storage.originalFlags==listOf(true),"only true branch called despite larger medium")
  storage.originalPath=""
  expect(api.resolveOriginalPathToken("THUMBNAIL://missing").isEmpty(),"missing original never returns medium")
  expect(storage.originalFlags==listOf(true,true),"no false branch on missing original")
 }
 test("direct readable resolver works without discovered token method and refreshes VFS"){
   val path="vfs://direct/receive-image"
   api=WeChatImageApi(Context(File(root,"no-token-method").apply{mkdirs()}),DexFinder(),null)
   z6.files[path]=byteArrayOf(1,2)
   val first=api.resolveReadableImagePath(path)
   expect(File(first).readBytes().contentEquals(byteArrayOf(1,2)),"direct VFS source is materialized without token API")
   z6.files[path]=byteArrayOf(1,2,3,4)
   val second=api.resolveReadableImagePath(path)
   expect(first==second && File(second).readBytes().contentEquals(byteArrayOf(1,2,3,4)),"same source refreshes newly received bytes")
   expect(z6.opens==2,"VFS source reopened for each direct-path refresh")
   val readable=File(root,"already-readable.jpg").apply{writeBytes(byteArrayOf(5,6))}
   expect(api.resolveReadableImagePath(readable.absolutePath)==readable.absolutePath,"absolute readable file passes through")
   expect(api.resolveReadableImagePath("THUMBNAIL://not-a-path").isEmpty(),"thumbnail token rejected as direct path")
   expect(storage.originalFlags.isEmpty(),"direct resolver does not require token-path discovery")
  }
  test("direct VFS materialization enforces 20 MiB bound"){
   val path="vfs://direct/oversized-image"
   api=WeChatImageApi(Context(File(root,"bounded-direct").apply{mkdirs()}),DexFinder(),null)
   z6.files[path]=ByteArray(20*1024*1024+1)
   expect(api.resolveReadableImagePath(path).isEmpty(),"oversized source is rejected")
   val dir=File(root,"bounded-direct/Hchat_message_image")
   expect(!dir.exists() || dir.listFiles()!!.none{it.name.startsWith("image-copy-")},"oversized intermediate copy is removed")
   expect(!dir.exists() || dir.listFiles()!!.none{it.name.startsWith("image_")},"oversized source is not published")
  }
  test("direct resolver rejects thumbnail tokens before VFS lookup"){
   for(path in listOf("THUMBNAIL://x", "thumbnail://x", "THUMBNAIL_DIRPATH://x", "thumbnail_dirpath://x")) {
    z6.files[path]=byteArrayOf(9)
    expect(api.resolveReadableImagePath(path).isEmpty(),"thumbnail scheme is a token")
   }
   expect(api.resolveReadableImagePath("relative-token").isEmpty(),"relative token is not a direct path")
   expect(api.resolveReadableImagePath("").isEmpty(),"empty path rejected")
   expect(z6.opens==0 && storage.originalFlags.isEmpty(),"token rejected without VFS or token calls")
  }
  test("direct resolver uses known finder loader when host loader is unavailable"){
   val finder=DexFinder().apply {
    imageBestPathMethod=ImageStorage::class.java.getMethod("best",NativeImageMessage::class.java)
   }
   val context=object:Context(File(root,"finder-loader").apply{mkdirs()}) {
    override fun getClassLoader():ClassLoader=error("host loader must not be consulted")
   }
   api=WeChatImageApi(context,finder,null)
   z6.files["vfs://direct/finder-loader"]=byteArrayOf(6,7)
   val resolved=api.resolveReadableImagePath("vfs://direct/finder-loader")
   expect(File(resolved).readBytes().contentEquals(byteArrayOf(6,7)),"known best-path owner supplies VFS classloader")
  }
  test("direct resolver uses own loader with null finder and null host loader"){
   val context=object:Context(File(root,"own-loader").apply{mkdirs()}) {
    override fun getClassLoader():ClassLoader?=null
   }
   api=WeChatImageApi(context,null,null)
   z6.files["vfs://direct/own-loader"]=byteArrayOf(8,9)
   val resolved=api.resolveReadableImagePath("vfs://direct/own-loader")
   expect(File(resolved).readBytes().contentEquals(byteArrayOf(8,9)),"service loader remains a usable fallback")
  }
  test("direct resolver handles delayed absolute and VFS files"){
   val file=File(root,"late-direct.jpg")
   expect(api.resolveReadableImagePath(file.absolutePath).isEmpty(),"missing direct file stays pending")
   file.writeBytes(byteArrayOf(1,2))
   expect(api.resolveReadableImagePath(file.absolutePath)==file.absolutePath,"late direct file becomes readable")
   file.writeBytes(byteArrayOf(3,4,5))
   expect(File(api.resolveReadableImagePath(file.absolutePath)).readBytes().contentEquals(byteArrayOf(3,4,5)),"direct source change is observed")
   val path="vfs://direct/late-image"
   expect(api.resolveReadableImagePath(path).isEmpty(),"missing VFS source stays pending")
   z6.files[path]=byteArrayOf(5,6)
   val previous=api.resolveReadableImagePath(path)
   expect(File(previous).readBytes().contentEquals(byteArrayOf(5,6)),"late VFS source becomes readable")
   z6.files.remove(path)
   expect(api.resolveReadableImagePath(path).isEmpty(),"missing source does not return stale materialization")
   expect(File(previous).readBytes().contentEquals(byteArrayOf(5,6)),"last good cache remains intact")
  }
  test("direct resolver cancellation preserves previous copy and allows late retry"){
   val path="vfs://direct/cancel-image"
   z6.files[path]=byteArrayOf(1,2,3)
   val previous=api.resolveReadableImagePath(path)
   z6.files[path]=byteArrayOf(4,5,6,7);z6.interruptRead=true
   expect(api.resolveReadableImagePath(path).isEmpty(),"mid-read interruption returns empty")
   expect(Thread.currentThread().isInterrupted,"cancellation flag retained")
   expect(File(previous).readBytes().contentEquals(byteArrayOf(1,2,3)),"interruption never replaces previous copy")
   expect(z6.closed==2,"successful and interrupted VFS streams close")
   val opens=z6.opens
   expect(api.resolveReadableImagePath(path).isEmpty() && z6.opens==opens,"pre-interrupted retry opens no source")
   expect(File(previous).parentFile.listFiles()!!.none{it.name.startsWith("image-copy-")},"cancelled pending copy removed")
   Thread.interrupted();z6.interruptRead=false
   val late=api.resolveReadableImagePath(path)
   expect(late==previous && File(late).readBytes().contentEquals(byteArrayOf(4,5,6,7)),"explicit later retry publishes current source")
  }
  test("direct resolver accepts exactly 20 MiB and preserves it on oversize refresh"){
   val path="vfs://direct/boundary-image"
   z6.files[path]=ByteArray(20*1024*1024){1}
   val previous=api.resolveReadableImagePath(path)
   expect(File(previous).length()==20L*1024*1024,"exact limit accepted")
   z6.files[path]=ByteArray(20*1024*1024+1){2}
   expect(api.resolveReadableImagePath(path).isEmpty(),"one byte over limit rejected")
   expect(File(previous).length()==20L*1024*1024 && File(previous).inputStream().use{it.read()}==1,"oversize refresh preserves old complete copy")
   expect(z6.closed==2,"bounded source streams close")
   expect(File(previous).parentFile.listFiles()!!.none{it.name.startsWith("image-copy-")},"oversize refresh pending copy removed")
  }
  test("same VFS path refreshes partial materialization after original completes"){
  storage.bestPath="vfs://original/image-a"
  val partial=byteArrayOf(1,2);val complete=byteArrayOf(1,2,3,4,5)
  z6.files[storage.bestPath]=partial
  val first=api.resolveBestAvailablePath(NativeImageMessage())
  expect(File(first).readBytes().contentEquals(partial),"first partial VFS read represented honestly")
  z6.files[storage.bestPath]=complete
  val second=api.resolveBestAvailablePath(NativeImageMessage())
  expect(first==second && File(second).readBytes().contentEquals(complete),"same path gets newly complete bytes")
  expect(z6.opens>=2,"VFS reopened instead of stale cached copy")
 }
 test("original token VFS also refreshes and cleans intermediate copies"){
  storage.originalPath="vfs://original/image-b"
  z6.files[storage.originalPath]=byteArrayOf(7)
  val first=api.resolveOriginalPathToken("THUMBNAIL://b")
  z6.files[storage.originalPath]=byteArrayOf(7,8,9)
  val second=api.resolveOriginalPathToken("THUMBNAIL://b")
  expect(File(second).readBytes().contentEquals(byteArrayOf(7,8,9)),"token refresh reads current original")
  expect(first==second,"stable materialized cache location")
  expect(File(second).parentFile.listFiles()!!.none{it.name.startsWith("image-copy-")},"no intermediate copy remains")
 }
 test("interrupted VFS refresh preserves previous cache and removes partial copy"){
  storage.bestPath="vfs://original/image-c"
  val complete=byteArrayOf(5,6,7)
  z6.files[storage.bestPath]=complete
  val previous=api.resolveBestAvailablePath(NativeImageMessage())
  z6.files[storage.bestPath]=byteArrayOf(9,9);z6.interruptRead=true
  expect(api.resolveBestAvailablePath(NativeImageMessage()).isEmpty(),"interrupted refresh has no result")
  expect(Thread.currentThread().isInterrupted,"interrupt remains visible to caller")
  expect(File(previous).readBytes().contentEquals(complete),"previous materialization survives interrupted refresh")
  expect(File(previous).parentFile.listFiles()!!.none{it.name.startsWith("image-copy-")},"interrupted intermediate copy removed")
 }
 test("normal snapshot is complete before native installer without certifying HD"){
   db.images["987"]=longArrayOf(17,0,100,100)
   val info=api.imageDownloadInfoForMessage(msg())!!
   expect(info.imageId==17L && info.originalId==0L,"normal-only row retained")
   expect(info.completeLength(false)==100L && info.completeLength(true)==0L,"normal completion and absent HD stay separate")
   expect(db.closed==db.queries.size && db.closed==1,"one query/cursor for normal-only snapshot")
  }
  test("normal-only token explicitly refreshes false VFS branch"){
   storage.mediumPath="vfs://normal/image-d";storage.originalPath="vfs://HD/absent"
   z6.files[storage.mediumPath]=byteArrayOf(1,2)
   val first=api.resolveImagePathToken("THUMBNAIL://normal",false)
   z6.files[storage.mediumPath]=byteArrayOf(1,2,3,4)
   val second=api.resolveImagePathToken("THUMBNAIL://normal",false)
   expect(first==second && File(second).readBytes().contentEquals(byteArrayOf(1,2,3,4)),"normal VFS copy refreshes after completion")
   expect(storage.originalFlags==listOf(false,false),"normal branch has no HD or size-selection fallback")
   expect(File(second).parentFile.listFiles()!!.none{it.name.startsWith("image-copy-")},"normal copy intermediates cleaned")
  }
  test("self-referential HD metadata is treated as absent HD"){
   db.images["987"]=longArrayOf(17,17,100,100)
   val info=api.imageDownloadInfoForMessage(msg())!!
   expect(info.originalId==0L && info.completeLength(true)==0L,"self row never certifies HD")
   expect(info.completeLength(false)==100L,"valid normal completion preserved")
  }
  println("RESULT original cache Java API: $cases cases, $assertions assertions, ${failures.size} failures")
 if(failures.isNotEmpty())throw AssertionError(failures.joinToString("\n"))
}
''',
}


def main() -> None:
    java, lib, std = compiler_tools()
    android = sdk_path()
    owned = [p for p in SOURCES if p.name in ("WeChatImageApi.java", "WeChatImageDownloadApi.kt")]
    before = {str(p): hashlib.sha256(p.read_bytes()).hexdigest() for p in owned}
    with tempfile.TemporaryDirectory(prefix="q-original-api-", dir=os.environ.get("HCHAT_TEST_TMP", str(ROOT.parent.parent))) as td:
        temp = Path(td)
        deps = [std, android, dependency("kavaref-core", "1.1.0", temp, lib),
                dependency("kavaref-extension", "1.1.0", temp, lib), dependency("kotlin-reflect", "2.4.0", temp, lib)]
        fixtures = []
        for name, text in {**STUBS, **CACHE_STUBS}.items():
            path = temp / name
            path.write_text(text, encoding="utf-8")
            fixtures.append(path)
        output = temp / "classes"
        args = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn", "-classpath",
                os.pathsep.join(map(str, deps)), "-d", str(output), *map(str, SOURCES + fixtures)]
        argfile = temp / "compile.args"
        argfile.write_text("\n".join('"' + a.replace('\\', '/') + '"' for a in args), encoding="utf-8")
        print("Compiling production Java ImageApi cache paths with real KavaReflector/KavaRef", flush=True)
        subprocess.run([java, "-Xmx512m", "-cp", str(lib / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True, timeout=90)
        javac = str(Path(java).with_name("javac.exe" if os.name == "nt" else "javac"))
        if not Path(javac).is_file():
            javac = shutil.which("javac") or javac
        java_sources = [p for p in SOURCES + fixtures if p.suffix == ".java"]
        jargs = ["-encoding", "UTF-8", "-proc:none", "-source", "17", "-target", "17", "-classpath",
                 os.pathsep.join(map(str, [output, *deps])), "-d", str(output), *map(str, java_sources)]
        jfile = temp / "javac.args"
        jfile.write_text("\n".join('"' + a.replace('\\', '/') + '"' for a in jargs), encoding="utf-8")
        subprocess.run([javac, "@" + str(jfile)], check=True, timeout=90)
        subprocess.run([java, "-cp", os.pathsep.join(map(str, [output, *deps])),
                        "t.mma.hooks.api.media.OriginalCacheKt", str(temp / "run")], check=True, timeout=30)
    assert {str(p): hashlib.sha256(p.read_bytes()).hexdigest() for p in owned} == before, "Owned production APIs changed during original cache regression"
    print("PASS production ImageApi cache metadata/original token/VFS refresh sources unchanged", flush=True)


if __name__ == "__main__":
    main()
