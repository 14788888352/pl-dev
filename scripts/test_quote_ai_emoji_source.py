"""Compile real EmojiSource + message/XML models; exercise explicit media doubles.

No Gradle, network, device, download, or production-file writes. BitmapFactory
uses real ImageIO header inspection and sampled image decoding. All compiler
fixtures, generated images/classes and task caches stay in one temporary folder.
"""
from __future__ import annotations

import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile

from test_quote_ai_runtime import compiler_tools
from test_quote_ai_client import FIXTURES as CLIENT_FIXTURES

ROOT = Path(__file__).resolve().parents[1]
SOURCES = [
    ROOT / "app/src/main/java/t/mma/hooks/items/quoteai/QuoteAiEmojiSource.kt",
    ROOT / "app/src/main/java/t/mma/hooks/api/model/WeChatMessage.kt",
    ROOT / "app/src/main/java/t/mma/hooks/api/model/WeChatMessageTypes.kt",
]
STUBS = {
    "BitmapFactory.kt": CLIENT_FIXTURES["BitmapFactory.kt"],
    "Log.kt": r'''package t.mma.utils
object HLog {
 val errors=mutableListOf<String>()
 fun e(message:String,error:Throwable?=null) { errors+=message }
}
''',
    "Apis.kt": r'''package t.mma.hooks.api.core
import java.io.File
object WeChatApis {
 val emoji=Emoji();val image=Images();private val mediaApi=Media()
 var mediaReady=true;var emojiReady=true;var imageReady=true
 fun media():Media?=if(mediaReady) mediaApi else null
 fun reset() {mediaReady=true;emojiReady=true;imageReady=true;emoji.reset();image.reset()}
}
// No sending readiness, image2 lookup, token, database, or CDN APIs exist in
// these doubles; requestDownload is only a strict MD5 admission double.
// Compilation proves EmojiSource does not depend on unrelated image/download APIs.
class Media {
 fun emojis():Emoji?=if(WeChatApis.emojiReady) WeChatApis.emoji else null
 fun images():Images?=if(WeChatApis.imageReady) WeChatApis.image else null
}
class Emoji {
  val resolveRequests=mutableListOf<String>();val decodeRequests=mutableListOf<String>()
  val paths=mutableMapOf<String,String>();val payloads=mutableMapOf<String,ByteArray>()
  val downloadRequests=mutableListOf<String>();var downloadAccepted=false
  var beforeDecode:((String)->Unit)?=null;var error:Exception?=null
  fun resolvePath(identity:String):String {resolveRequests+=identity;return paths[identity].orEmpty()}
  fun requestDownload(identity:String):Boolean {
   downloadRequests+=identity
   return downloadAccepted && identity == "0123456789abcdef0123456789abcdef"
  }
  fun decodeData(identity:String):ByteArray? {
   decodeRequests+=identity;beforeDecode?.invoke(identity);error?.let {throw it}
   return payloads[identity]
  }
  fun reset() {resolveRequests.clear();decodeRequests.clear();downloadRequests.clear();downloadAccepted=false;paths.clear();payloads.clear();beforeDecode=null;error=null}
 }
class Images {
 val requests=mutableListOf<String>();val paths=mutableMapOf<String,String>()
 var beforeRead:((String)->Unit)?=null
 fun resolveReadableImagePath(path:String):String {
  requests+=path;beforeRead?.invoke(path)
  return paths[path] ?: if(File(path).isAbsolute) path else ""
 }
 fun reset() {requests.clear();paths.clear();beforeRead=null}
}
''',
    "EmojiSourceRegression.kt": r'''package t.mma.hooks.items.quoteai
import android.graphics.BitmapFactory
import t.mma.hooks.api.core.WeChatApis as W
import t.mma.hooks.api.model.WeChatMessage
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import javax.imageio.ImageIO
import java.util.zip.CRC32

private const val A="0123456789abcdef0123456789abcdef"
private const val B="fedcba9876543210fedcba9876543210"
private const val LIMIT=20*1024*1024
private lateinit var root:File
private lateinit var dir:File
private lateinit var png:ByteArray
private lateinit var gif:ByteArray
private var cases=0
private var assertions=0
private val failures=mutableListOf<String>()
private fun expect(value:Boolean,label:String) {assertions++;check(value){label}}
private fun encoded(format:String,width:Int=23,height:Int=17):ByteArray {
 val image=BufferedImage(width,height,BufferedImage.TYPE_INT_RGB)
 for(y in 0 until height)for(x in 0 until width)image.setRGB(x,y,(x*0x10203+y*0x30102) and 0xffffff)
 return ByteArrayOutputStream().use {output -> check(ImageIO.write(image,format,output));image.flush();output.toByteArray()}
}
private fun file(name:String,bytes:ByteArray):File=File(root,name).apply {parentFile.mkdirs();writeBytes(bytes)}
private fun msg(path:String=A,body:String="<msg><emoji md5=\"$A\"/></msg>",type:Int=47,localId:Long=99)=
 WeChatMessage(localId,88,type,1,0,100,"room@chatroom","member:\n$body",path,"","",0,"","account-a")
private fun prepare(message:WeChatMessage=msg(),progress:(String)->Unit={}):File=QuoteAiEmojiSource.prepare(message,dir,progress)
private fun outputCount()=dir.listFiles()?.size ?: 0
private fun failure(message:WeChatMessage=msg(),label:String="expected failure",progress:(String)->Unit={}):Throwable {
 val result=runCatching {prepare(message,progress)}
 expect(result.isFailure,label)
 return result.exceptionOrNull()!!
}
private fun exact(result:File,bytes:ByteArray) {
 expect(result.parentFile==dir && result.name.startsWith("quoted-emoji-"),"task owns returned snapshot")
 expect(result.readBytes().contentEquals(bytes),"complete encoded bytes preserved")
 expect(BitmapFactory.bitmaps.all {it.isRecycled},"validation bitmap recycled")
}
private fun test(name:String,filter:String,block:()->Unit) {
 if(!name.contains(filter,true))return
 cases++
 W.reset();BitmapFactory.reset();Thread.interrupted()
 dir=File(root,"task-$cases").apply {mkdirs()}
 try {block();println("PASS $name")}
 catch(error:Throwable){failures+="$name: ${error.javaClass.simpleName}: ${error.message}";println("FAIL ${failures.last()}")}
 finally {Thread.interrupted()}
}
private fun declaredPng(width:Int,height:Int):ByteArray {
 val result=png.clone()
 fun put(offset:Int,value:Int) {for(i in 0..3) result[offset+i]=(value ushr (24-i*8)).toByte()}
 put(16,width);put(20,height)
 val crc=CRC32().apply {update(result,12,17)}.value.toInt();put(29,crc)
 return result
}
fun main(args:Array<String>) {
 ImageIO.setUseCache(false)
 root=File(args[0]);val filter=args.getOrElse(1){""};png=encoded("png");gif=encoded("gif")
 test("GIF and PNG originals preserve exact bytes and skip image fallback",filter) {
  for(bytes in listOf(gif,png)) {
   W.emoji.payloads[A]=bytes
   val notices=mutableListOf<String>();exact(prepare(progress=notices::add),bytes)
   expect(notices.any {it.startsWith("源图：原表情")},"original label")
  }
  expect(W.emoji.decodeRequests==listOf(A,A),"same MD5 passed to existing emoji decoder")
  expect(W.image.requests.isEmpty(),"native success performs no image fallback")
 }
  test("uncached emoji requests native download and polls the same MD5",filter) {
   W.emoji.downloadAccepted=true
   var decodes=0
   W.emoji.beforeDecode={ if(++decodes>=2) W.emoji.payloads[A]=gif }
   val notices=mutableListOf<String>();exact(prepare(progress=notices::add),gif)
   expect(W.emoji.downloadRequests==listOf(A),"one native download request owns selected MD5")
   expect(notices.contains("正在下载原表情"),"download stage is visible")
   expect(W.image.requests.isEmpty(),"native download never falls through to a foreign image")
  }
  test("uncached extension path normalizes to the selected MD5",filter) {
   val missing=File(root,"missing/$A.gif").apply {delete();parentFile.mkdirs()}
   W.emoji.downloadAccepted=true
   var decodes=0
   W.emoji.beforeDecode={ if(++decodes>=2) W.emoji.payloads[A]=gif }
   exact(QuoteAiEmojiSource.prepare(msg(missing.absolutePath,"<msg/>"),dir),gif)
   expect(W.emoji.downloadRequests==listOf(A),"extension path submits only the selected MD5")
   expect(W.image.requests.isEmpty(),"extension path never falls through to image download")
  }
  test("zero-byte extension placeholder normalizes to the selected MD5",filter) {
   val placeholder=file("placeholder/$A.gif",byteArrayOf())
   W.emoji.downloadAccepted=true
   var decodes=0
   W.emoji.beforeDecode={ if(++decodes>=2) W.emoji.payloads[A]=gif }
   exact(QuoteAiEmojiSource.prepare(msg(placeholder.absolutePath,"<msg/>"),dir),gif)
   expect(W.emoji.downloadRequests==listOf(A),"zero-byte placeholder submits only the selected MD5")
   expect(W.image.requests.isEmpty(),"zero-byte placeholder never falls through to image download")
  }
  test("nonempty broken extension cache retries the native original by MD5",filter) {
   val broken=file("broken/$A.gif",byteArrayOf(1,2,3))
   W.emoji.downloadAccepted=true
   var decodes=0
   W.emoji.beforeDecode={ if(++decodes>=2) W.emoji.payloads[A]=gif }
   exact(prepare(msg(broken.absolutePath,"<msg/>")),gif)
   expect(W.emoji.downloadRequests==listOf(A),"broken local cache submits only the selected MD5")
   expect(W.emoji.decodeRequests==listOf(A,A),"decoder retries the EmojiInfo identity after download")
   expect(W.image.requests.isEmpty(),"broken sticker never enters the picture downloader")
  }
  test("same-MD5 valid local extension remains a safe fallback",filter) {
   val local=file("local/$A.gif",gif)
   exact(prepare(msg(local.absolutePath,"<msg/>")),gif)
   expect(W.emoji.decodeRequests==listOf(A),"native EmojiInfo lookup remains the first source")
   expect(W.image.requests==listOf(local.absolutePath),"only the exact same-MD5 local file is materialized")
   expect(W.emoji.downloadRequests==listOf(A),"missing native EmojiInfo does not change source identity")
  }
 test("WXAM decoded GIF from existing API is accepted without MD5 rehash",filter) {
  val wxam=file("encrypted-wxam",byteArrayOf(0x57,0x58,0x41,0x4d,9))
  W.emoji.paths[A]=wxam.absolutePath;W.emoji.payloads[A]=gif
  exact(prepare(),gif)
  expect(W.emoji.decodeRequests==listOf(A) && W.image.requests.isEmpty(),"native decoded result owns original identity")
 }
 test("native MD5 path wins over contradictory XML and never switches identity",filter) {
  W.emoji.payloads[B]=png
  failure(msg(A,"<emoji md5=\"$B\"/>"))
  expect(W.emoji.decodeRequests==listOf(A),"contradictory content MD5 never decoded")
  expect(W.image.requests.isEmpty() && outputCount()==0,"missing selected asset creates no source")
 }
 test("native trusted local MD5 remains usable without an emoji node",filter) {
  W.emoji.payloads[A]=gif;W.emoji.payloads[B]=png
  exact(prepare(msg(A,"<msg><img md5=\"$B\"/></msg>")),gif)
  expect(W.emoji.resolveRequests==listOf(A) && W.emoji.decodeRequests==listOf(A),"native row path owns identity")
  expect(W.image.requests.isEmpty(),"native success never reads foreign image metadata")
 }
 test("transient emoji XML MD5 wins over conflicting MD5 path",filter) {
  W.emoji.payloads[A]=gif;W.emoji.payloads[B]=png
  exact(prepare(msg(B,"<msg><emoji md5=\"$A\"/></msg>",localId=0)),gif)
  expect(W.emoji.resolveRequests==listOf(A) && W.emoji.decodeRequests==listOf(A),"transient requires selected emoji identity")
  expect(W.image.requests.isEmpty(),"conflicting path never selected")
 }
 test("transient paths and image covers without valid emoji node fail before API access",filter) {
  val cover=file("transient-cover.png",png)
  val bodies=listOf("<msg/>","<msg><img md5=\"$B\"/></msg>","<msg><emoji md5='short'/></msg>")
  for(path in listOf(A,cover.absolutePath,"vfs://selected/$A")) for(body in bodies) {
   W.emoji.payloads[path]=png;W.image.paths[path]=cover.absolutePath
   failure(msg(path,body,localId=0),"path or image cover cannot establish transient emoji identity")
  }
  expect(W.emoji.resolveRequests.isEmpty() && W.emoji.decodeRequests.isEmpty() && W.image.requests.isEmpty(),"untrusted metadata never reaches media APIs")
  expect(outputCount()==0,"no task snapshots for missing transient emoji node")
 }
 test("transient unreadable emoji A never switches to path B",filter) {
  W.emoji.payloads[B]=png
  failure(msg(B,"<msg><emoji md5=\"$A\"/></msg>",localId=0))
  expect(W.emoji.resolveRequests==listOf(A) && W.emoji.decodeRequests==listOf(A),"only selected A native cache checked")
  expect(W.image.requests.isEmpty() && outputCount()==0,"foreign MD5 path never retried")
 }
 test("transient unreadable emoji A rejects unrelated absolute and VFS cover paths",filter) {
  val cover=file("foreign-cover/$B",png)
  for(path in listOf(cover.absolutePath,"vfs://foreign/$B")) {
   W.image.paths[path]=cover.absolutePath
   failure(msg(path,"<msg><emoji md5=\"$A\"/></msg>",localId=0))
  }
  expect(W.emoji.resolveRequests==listOf(A,A) && W.emoji.decodeRequests==listOf(A,A),"both cases lock emoji A")
  expect(W.image.requests.isEmpty() && outputCount()==0,"no foreign absolute or VFS fallback")
 }
 test("native and transient ignore comment and nested refermsg emoji identities",filter) {
  val bodies=listOf(
   "<msg><!-- <emoji md5=\"$B\"/> --></msg>",
   "<msg><refermsg><content><emoji md5=\"$B\"/></content></refermsg></msg>",
   "<msg><!-- <emoji md5=\"$B\"/> --><refermsg><content><emoji md5=\"$B\"/></content></refermsg></msg>"
  )
  W.emoji.payloads[B]=png
  for(localId in listOf(99L,0L)) for(body in bodies) failure(msg("",body,localId=localId))
  expect(W.emoji.resolveRequests.isEmpty() && W.emoji.decodeRequests.isEmpty() && W.image.requests.isEmpty(),"comment and nested reference never establish identity")
  expect(outputCount()==0,"nested/comment-only sources create no file")
 }
 test("native trusted MD5 survives foreign nested and comment emoji payload",filter) {
  val body="<msg><!-- <emoji md5=\"$B\"/> --><refermsg><content><emoji md5=\"$B\"/></content></refermsg></msg>"
  W.emoji.payloads[A]=gif;W.emoji.payloads[B]=png
  exact(prepare(msg(A,body)),gif)
  expect(W.emoji.decodeRequests==listOf(A) && W.image.requests.isEmpty(),"native trusted path not replaced by nested/comment B")
 }
 test("native and transient select current emoji after comment and nested decoys",filter) {
  val body="<msg><!-- <emoji md5=\"$B\"/> --><refermsg><content><emoji md5=\"$B\"/></content></refermsg><emoji md5=\"$A\"/></msg>"
  W.emoji.payloads[A]=gif;W.emoji.payloads[B]=png
  for(localId in listOf(99L,0L))exact(prepare(msg("",body,localId=localId)),gif)
  expect(W.emoji.decodeRequests==listOf(A,A),"current emoji owns both identities")
  expect(W.image.requests.isEmpty(),"decoys never reach image materializer")
 }
 test("native and XML MD5 share a normalized menu and decode identity",filter) {
  val upper=A.uppercase();W.emoji.payloads[A]=png
  val rows=listOf(msg(" $upper ","<emoji md5='$B'/>"),msg("", "<msg><emoji md5='$upper'/></msg>"),
   msg(B,"<emoji md5='$upper'/>",type=0x1002f,localId=0))
  for(row in rows)expect(QuoteAiEmojiSource.identity(row)==A,"menu identifies selected sticker")
  expect(W.emoji.resolveRequests.isEmpty() && W.emoji.decodeRequests.isEmpty() && W.image.requests.isEmpty(),"menu check performs no media IO")
  for(row in rows)exact(prepare(row),png)
  expect(W.emoji.resolveRequests==List(3){A} && W.emoji.decodeRequests==List(3){A},"one lowercase identity per row")
 }
 test("non-emoji owners and lookalike attributes do not grant a sticker identity",filter) {
  val decoys=listOf("<emoji-cover md5='$B'/>","<emoji thumb-md5='$B'/>","<emoji info='ignored md5=\"$B\"'/>",
   "<img><emoji md5='$B'/></img>","<cover><emoji md5='$B'/></cover>","<appmsg><emoji md5='$B'/></appmsg>",
   "<msgsource><emoji md5='$B'/></msgsource>","<title><![CDATA[<emoji md5='$B'/>]]></title>")
  W.emoji.payloads[B]=gif
  for(localId in listOf(99L,0L)) for(decoy in decoys) {
   val row=msg("","<msg>$decoy</msg>",localId=localId)
   expect(QuoteAiEmojiSource.identity(row).isEmpty(),"not a sticker: $decoy")
   failure(row)
  }
  expect(W.emoji.resolveRequests.isEmpty() && W.emoji.decodeRequests.isEmpty() && W.image.requests.isEmpty(),"foreign metadata stops at admission")
 }
 test("only exact emoji md5 beats a decoy attribute",filter) {
  val xml="<msg><emoji thumb-md5='$B' description='other md5=\"$B\"' md5=\"$A\"/></msg>"
  W.emoji.payloads[A]=png;W.emoji.payloads[B]=gif
  for(localId in listOf(99L,0L))exact(prepare(msg("",xml,localId=localId)),png)
  expect(W.emoji.decodeRequests==listOf(A,A),"only the standalone md5 attribute supplies the identity")
 }
 test("raw escaped and CDATA quote metadata retain selected identity only",filter) {
  fun escape(x:String)=x.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;")
  for(content in listOf("<msg><emoji md5=\"$A\"/></msg>",escape("<msg><emoji md5=\"$A\"/></msg>"),"<![CDATA[<msg><emoji md5=\"$A\"/></msg>]]>")) {
   val outer=msg("outer-cover-path","<msg><appmsg><type>57</type><title>edit</title><emoji md5=\"$B\"/><refermsg><type>47</type><svrid>0</svrid><fromusr>member</fromusr><chatusr>room@chatroom</chatusr><content>$content</content></refermsg><img imgpath='outer-cover'/></appmsg></msg>",49)
   val q=checkNotNull(outer.getQuoteMsg())
   expect(q.svrId==0L && !q.imageMetadata.contains(B),"quote metadata owns source and incomplete server ID")
   W.emoji.payloads[A]=gif
   val transient=WeChatMessage.fromTransient(q.talker,q.sendTalker,q.imageMetadata,100,false,q.type,q.svrId,q.msgSource,"account-a",q.imagePath)
   exact(prepare(transient),gif)
   expect(transient.msgId==0L && transient.isEmoji(),"transient carries type but no invented local ID")
  }
  expect(W.emoji.decodeRequests==listOf(A,A,A),"outer MD5 never selected")
 }
 test("non-image empty and null native decode use same resolved image path",filter) {
  val original=file("same-origin.png",png)
  for(bytes in listOf(byteArrayOf(1,2,3),byteArrayOf(),null)) {
   W.emoji.paths[A]=original.absolutePath
   if(bytes==null)W.emoji.payloads.remove(A) else W.emoji.payloads[A]=bytes
   val notices=mutableListOf<String>();exact(prepare(progress=notices::add),png)
   expect(notices.any {it.startsWith("源图：表情同源图片")},"honest fallback label")
  }
  expect(W.image.requests==List(3){original.absolutePath},"same selected asset passed to image materializer")
 }
 test("native decode exception falls back to selected source",filter) {
  val original=file("native-error.png",png)
  W.emoji.paths[A]=original.absolutePath;W.emoji.error=java.io.IOException("fixture decoder failure")
  exact(prepare(),png)
  expect(W.image.requests==listOf(original.absolutePath),"decode exception still uses only same asset")
 }
 test("direct absolute original uses decoder without any sending-readiness API",filter) {
  val original=file("local.gif",gif)
  W.emoji.payloads[original.absolutePath]=gif
  exact(prepare(msg(original.absolutePath,"<msg/>")),gif)
  expect(W.emoji.decodeRequests==listOf(original.absolutePath),"absolute source accepted")
 }
 test("direct absolute source works when media services are unavailable",filter) {
  val original=file("media-unavailable.png",png);W.mediaReady=false
  exact(prepare(msg(original.absolutePath,"<msg/>")),png)
  expect(W.emoji.decodeRequests.isEmpty() && W.image.requests.isEmpty(),"local copy has no API readiness dependency")
 }
 test("same-origin VFS original uses image materializer without image2 or CDN",filter) {
  val vfs="vfs://selected/original"
  val materialized=file("vfs-materialized.jpg",gif)
  W.image.paths[vfs]=materialized.absolutePath
  exact(prepare(msg(vfs,"<msg/>")),gif)
  expect(W.emoji.decodeRequests==listOf(vfs) && W.image.requests==listOf(vfs),"only selected VFS original read")
 }
 test("native stored paths with an MD5 basename can use the emoji cache without XML",filter) {
  val source=file("stored-md5/${A.uppercase()}",png)
  W.emoji.payloads[A]=gif
  for(path in listOf(source.absolutePath,"vfs://selected/${A.uppercase()}"))exact(prepare(msg(path,"<msg/>")),gif)
  expect(W.emoji.decodeRequests==listOf(A,A) && W.image.requests.isEmpty(),"original MD5 is tried before path fallback")
 }
 test("materialized WXAM and same-name local WXAM use the native file decoder",filter) {
  val bytes=byteArrayOf(0x57,0x58,0x41,0x4d,9)
  val local=file("stored-wxam/$A",bytes);val vfs="vfs://selected/$A";val copy=file("image_vfs_cache.jpg",bytes)
  W.emoji.payloads[local.absolutePath]=gif;W.emoji.payloads[copy.absolutePath]=png;W.image.paths[vfs]=copy.absolutePath
  exact(prepare(msg(local.absolutePath)),gif)
  W.emoji.paths[A]=vfs
  exact(prepare(msg("",localId=0)),png)
  expect(W.emoji.decodeRequests==listOf(A,local.absolutePath,A,copy.absolutePath),"only materialized originals passed to file decoder")
  expect(W.image.requests==listOf(local.absolutePath,vfs),"no image2 or unrelated paths")
  expect(local.readBytes().contentEquals(bytes) && copy.readBytes().contentEquals(bytes),"host files retained unchanged")
 }
 test("MD5 identity allows same-name absolute and VFS fallback",filter) {
  val source=file("same-md5/$A",png)
  exact(prepare(msg(source.absolutePath)),png)
  expect(W.image.requests==listOf(source.absolutePath),"absolute basename matches locked identity")
  W.image.requests.clear();val vfs="vfs://selected/$A";W.image.paths[vfs]=source.absolutePath
  exact(prepare(msg(vfs)),png)
  expect(W.image.requests==listOf(vfs),"VFS basename matches locked identity")
 }
 test("MD5 identity rejects unrelated absolute cover despite valid image bytes",filter) {
  val cover=file("unrelated-cover.png",png)
  failure(msg(cover.absolutePath))
  expect(W.emoji.decodeRequests==listOf(A) && W.image.requests.isEmpty(),"unmatched path does not override MD5 identity")
  expect(outputCount()==0,"failed identity leaves no task file")
 }
 test("outer image URL thumbnail and invalid MD5 never become emoji identity",filter) {
  val bodies=listOf("<img md5=\"$B\" href='outer-cover'/>","<emoji md5='short' thumburl='https://invalid/preview'/>","<emoji md5='gggggggggggggggggggggggggggggggg'/>")
  for(body in bodies)failure(msg("",body))
  for(token in listOf("THUMBNAIL://x","thumbnail_dirpath://x","relative-token","https://invalid/emoji.gif"))failure(msg(token,"<msg/>"))
  expect(W.emoji.decodeRequests.isEmpty() && W.image.requests.isEmpty(),"foreign/unusable identifiers never reach APIs")
  expect(outputCount()==0,"no files from foreign metadata")
 }
 test("thumbnail path from native resolver is rejected for fallback",filter) {
  val preview=file("thumb-cache/preview.png",png)
  W.emoji.paths[A]=preview.absolutePath
  failure()
  expect(W.image.requests.isEmpty() && outputCount()==0,"native thumbnail never gains fallback authority")
 }
 test("known thumbnail basenames and directory segments reject native and transient fallback",filter) {
  val names=listOf("thumb.png","thumbnail.gif","original-thumb.png","thumb/asset.png","thumbnail/asset.png","THUMB/asset.png","thumb-cache/asset.png","thumbnail-cache/asset.png")
  for(name in names) for(localId in listOf(99L,0L)) {
   val preview=file("path-rules/$name",png)
   W.emoji.paths[A]=preview.absolutePath
   failure(msg(localId=localId))
  }
  expect(W.image.requests.isEmpty() && outputCount()==0,"known thumbnail sources excluded before fallback API")
 }
 test("legitimate ThumbArt parent directory remains a readable original",filter) {
  val source=file("ThumbArt/album/original.png",png)
  for(localId in listOf(99L,0L)) {
   W.emoji.paths[A]=source.absolutePath
   exact(prepare(msg(localId=localId)),png)
  }
  expect(W.image.requests==listOf(source.absolutePath,source.absolutePath),"substring in parent is not thumbnail provenance")
  W.image.requests.clear();W.emoji.paths.clear()
  exact(prepare(msg(source.absolutePath,"<msg/>")),png)
  expect(W.image.requests==listOf(source.absolutePath),"native absolute source inside ThumbArt accepted")
 }
 test("transient imagePath never grants a file read even with the selected MD5 basename",filter) {
  val source=file("ThumbArt/matching/$A",gif)
  val vfs="vfs://selected/$A";W.image.paths[vfs]=source.absolutePath
  for(path in listOf(source.absolutePath,vfs)) {
   val body="<msg><emoji md5='$A'/><img imgpath='$path'/></msg>"
   val row=WeChatMessage.fromTransient("room@chatroom","member",body,100,false,47,88,"","account-a",path)
   failure(row,"same name is not proof of provenance")
  }
  expect(W.emoji.decodeRequests==listOf(A,A) && W.image.requests.isEmpty() && outputCount()==0,"only the selected MD5 reaches media APIs")
  W.emoji.paths[A]=source.absolutePath
  exact(prepare(msg(vfs,localId=0)),gif)
  expect(W.image.requests==listOf(source.absolutePath),"the native emoji resolver may supply that same original")
 }
 test("preview files and other MD5s never reach native file decoding or image fallback",filter) {
  val previews=listOf("thumb_cache/$A","thumbnail_cache/$A","cover/$A","preview/$A","preview.png","emoji-cover.gif")
  for(name in previews) {
   val source=file("foreign/$name",gif)
   failure(msg(source.absolutePath,"<msg/>"))
   failure(msg("vfs://foreign/$name","<msg/>"))
  }
  expect(W.emoji.resolveRequests.isEmpty() && W.emoji.decodeRequests.isEmpty() && W.image.requests.isEmpty(),"non-original stored path is not a sticker")
  for(name in previews+listOf(B,"${B.uppercase()}.gif")) {
   W.emoji.paths[A]=file("foreign/$name",gif).absolutePath
   W.emoji.payloads[A]=gif
   failure(msg("",localId=0))
  }
  expect(W.emoji.decodeRequests.isEmpty() && W.image.requests.isEmpty() && outputCount()==0,"decodeData may read resolved files itself; reject invalid paths first")
 }
 test("materialized file with another emoji MD5 is never selected",filter) {
  val vfs="vfs://chosen/$A";W.emoji.paths[A]=vfs
  for(name in listOf(B,"$B.png")) {
   W.image.paths[vfs]=file("foreign-cache/$name",gif).absolutePath
   failure(msg("",localId=0))
  }
  expect(W.emoji.decodeRequests==listOf(A,A) && W.image.requests==listOf(vfs,vfs) && outputCount()==0,"materialization cannot switch the source")
  val matching=file("own-cache/${A.uppercase()}.gif",gif)
  W.image.paths[vfs]=matching.absolutePath
  exact(prepare(msg("",localId=0)),gif)
  exact(prepare(msg(matching.absolutePath,"<msg/>")),gif)
 }
 test("missing selected source fails without guessed URL or metadata download",filter) {
  failure(msg(A,"<emoji md5=\"$A\" cdnurl='opaque' aeskey='secret' thumburl='preview'/>"))
  expect(W.emoji.decodeRequests==listOf(A) && W.image.requests.isEmpty(),"only local native decode attempted")
 }
 test("non-emoji type is rejected before any native media access",filter) {
  failure(msg(type=3))
  expect(W.emoji.resolveRequests.isEmpty() && W.emoji.decodeRequests.isEmpty() && W.image.requests.isEmpty(),"ordinary images keep their own source")
 }
 test("native decoded data above 20 MiB is rejected before decode or fallback",filter) {
  W.emoji.payloads[A]=ByteArray(LIMIT+1)
  expect(failure().message?.contains("20MB")==true,"byte size failure")
  expect(BitmapFactory.decodes.isEmpty() && W.image.requests.isEmpty() && outputCount()==0,"oversize rejected early")
 }
 test("resolved original above 20 MiB is rejected before native allocation",filter) {
  val source=File(root,"oversized-cache")
  RandomAccessFile(source,"rw").use {it.setLength(LIMIT.toLong()+1)}
  W.emoji.paths[A]=source.absolutePath
  expect(failure().message?.contains("20MB")==true,"cache size failure")
  expect(W.emoji.decodeRequests.isEmpty() && outputCount()==0,"oversize cache avoids decoder allocation")
 }
 test("exactly 20 MiB valid encoded payload preserves all bytes",filter) {
  val bytes=png.copyOf(LIMIT);W.emoji.payloads[A]=bytes
  exact(prepare(),bytes)
  expect(outputCount()==1,"single full-size task snapshot")
 }
 test("fallback above 20 MiB is rejected and no partial task file remains",filter) {
  val source=File(root,"oversized-fallback")
  RandomAccessFile(source,"rw").use {it.setLength(LIMIT.toLong()+1)}
  expect(failure(msg(source.absolutePath,"<msg/>")).message?.contains("20MB")==true,"fallback size failure")
  expect(W.emoji.decodeRequests.isEmpty() && outputCount()==0,"direct path size checked even if resolver returns nothing")
  val vfs="vfs://selected/$A";W.emoji.paths[A]=vfs;W.image.paths[vfs]=source.absolutePath
  expect(failure(msg("",localId=0)).message?.contains("20MB")==true,"materialized file size failure")
  expect(W.emoji.decodeRequests==listOf(A) && outputCount()==0,"never pass oversize materialization to native decoder")
 }
 test("declared excessive dimensions and pixels are rejected before bitmap allocation",filter) {
  for((width,height) in listOf(16385 to 1,10000 to 9000)) {
   W.emoji.payloads[A]=declaredPng(width,height)
   failure()
   expect(BitmapFactory.bitmaps.isEmpty(),"excessive dimensions rejected before bitmap")
  }
  expect(outputCount()==0,"invalid dimensions produce no task file")
 }
 test("sampled decoding validates large image without resampling original output",filter) {
  val bytes=encoded("png",1800,900);W.emoji.payloads[A]=bytes
  exact(prepare(),bytes)
  expect(BitmapFactory.decodes.any {!it.boundsOnly && it.sample>=4},"validation uses bounded sampled decode")
 }
 test("valid header with corrupt image body is rejected",filter) {
  W.emoji.payloads[A]=png.copyOf(40)
  failure()
  expect(outputCount()==0,"header alone cannot certify source")
 }
 test("pre-cancelled thread touches no API and creates no task files",filter) {
  Thread.currentThread().interrupt()
  expect(failure() is InterruptedIOException,"pre-cancel preserved")
  expect(W.emoji.resolveRequests.isEmpty() && W.emoji.decodeRequests.isEmpty() && outputCount()==0,"no work after cancel")
 }
 test("cancellation during native decode never starts fallback",filter) {
  W.emoji.payloads[A]=png;W.emoji.beforeDecode={Thread.currentThread().interrupt()}
  expect(failure() is InterruptedIOException,"native cancel preserved")
  expect(W.image.requests.isEmpty() && outputCount()==0,"native cancel halts before fallback")
 }
 test("cancellation during VFS fallback creates no task snapshot",filter) {
  val vfs="vfs://cancelled/source";W.image.beforeRead={Thread.currentThread().interrupt()}
  expect(failure(msg(vfs,"<msg/>")) is InterruptedIOException,"VFS cancel preserved")
  expect(outputCount()==0,"VFS cancellation leaves no task files")
 }
 test("interrupted native conversion of a materialized file stops before stored path fallback",filter) {
  val vfs="vfs://selected/$A";val stored=file("cancel-retry/$A",png)
  val copy=file("image_vfs_cancel.jpg",byteArrayOf(0x57,0x58,0x41,0x4d,1))
  W.emoji.paths[A]=vfs;W.image.paths[vfs]=copy.absolutePath
  W.emoji.beforeDecode={if(it==copy.absolutePath)throw InterruptedException("fixture interruption")}
  expect(failure(msg(stored.absolutePath)) is InterruptedIOException,"native interruption is cancellation, not a fallback signal")
  expect(Thread.currentThread().isInterrupted,"decoder interrupt restored")
  expect(W.emoji.decodeRequests==listOf(A,copy.absolutePath) && W.image.requests==listOf(vfs),"skip remaining candidates")
  expect(outputCount()==0 && copy.isFile && stored.isFile,"no output or host cache changes")
 }
 test("cancel after validation recycles bitmap and leaves no output",filter) {
  W.emoji.payloads[A]=png
  BitmapFactory.beforeDecodeByteArray={options -> if(options?.inJustDecodeBounds==false)Thread.currentThread().interrupt()}
  expect(failure() is InterruptedIOException,"sampled decode cancel preserved")
  expect(BitmapFactory.bitmaps.all {it.isRecycled} && outputCount()==0,"cancelled validation resources released")
 }
 test("cancel after snapshot writing deletes incomplete task output",filter) {
  W.emoji.payloads[A]=png
  expect(failure(progress={if(it.startsWith("源图："))Thread.currentThread().interrupt()}) is InterruptedIOException,"save cancel preserved")
  expect(outputCount()==0,"cancellation removes written but unaccepted snapshot")
 }
 test("progress callback failure deletes incomplete snapshot and preserves host cache",filter) {
  val source=file("progress-source",png);W.emoji.paths[A]=source.absolutePath
  failure(progress={if(it.startsWith("源图："))error("fixture observer failure")})
  expect(outputCount()==0 && source.readBytes().contentEquals(png),"owned file removed, host source retained")
 }
 test("missing native and image services with MD5 report useful local failure",filter) {
  W.emojiReady=false;W.imageReady=false
  expect(failure().message?.contains("原表情下载未完成")==true,"honest local-cache failure")
  expect(outputCount()==0,"no fabricated fallback")
 }
 println("RESULT $cases cases / $assertions assertions / ${failures.size} failures")
 check(failures.isEmpty()){failures.joinToString("\n")}
}
''',
}


def main() -> None:
    sys.stdout.reconfigure(encoding="utf-8")
    sys.stderr.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--case", default="")
    parser.add_argument("--temp-root", type=Path)
    args = parser.parse_args()
    java, libraries, std = compiler_tools()
    checked = [*SOURCES, Path(__file__)]
    before = {str(p): hashlib.sha256(p.read_bytes()).hexdigest() for p in checked}
    parent = args.temp_root or Path(os.environ.get("HCHAT_TEST_TMP", str(ROOT.parents[1])))
    parent.mkdir(parents=True, exist_ok=True)
    utf8 = ["-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8"]
    with tempfile.TemporaryDirectory(prefix=".emoji-source-", dir=parent) as td:
        temp = Path(td)
        fixtures = []
        for name, content in STUBS.items():
            path = temp / name
            path.write_text(content, encoding="utf-8")
            fixtures.append(path)
        output = temp / "classes"
        compile_args = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn", "-classpath", str(std), "-d", str(output), *map(str, [*SOURCES, *fixtures])]
        argfile = temp / "compile.args"
        argfile.write_text("\n".join('"' + a.replace('\\', '/') + '"' for a in compile_args), encoding="utf-8")
        subprocess.run([java, *utf8, "-Xmx384m", "-cp", str(libraries / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True, timeout=120)
        cp = os.pathsep.join(map(str, [output, std]))
        images = temp / "images"
        images.mkdir()
        subprocess.run([java, *utf8, "-Djava.awt.headless=true", "-Xmx384m", "-cp", cp,
                        "t.mma.hooks.items.quoteai.EmojiSourceRegressionKt", str(images), args.case], check=True, timeout=120)
    after = {str(p): hashlib.sha256(p.read_bytes()).hexdigest() for p in checked}
    assert before == after, "Production/test sources changed during regression; rerun against a stable snapshot"
    print("PASS production EmojiSource/models and test source SHA256 unchanged")


if __name__ == "__main__":
    main()
