"""Execute the production Java ImageSourceInfo API against message-bound ImgInfo2 rows.

Compiles the unchanged Java API, Kotlin native service, Message model, real
KavaReflector/KavaRef and HLog. Only Android/VFS/storage/database are JVM fixtures.
All raw records are synthetic, including deliberately different per-quality AES keys.
No Gradle/device, database export, model/image upload or live WeChat is required.
"""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

from test_wechat_image_download import ROOT, SOURCES, STUBS, compiler_tools, dependency, sdk_path
from test_quote_ai_original import CACHE_STUBS

# A column-aware database fixture is intentionally independent of the legacy LongArray
# download fixture. Unknown requested columns and unexpected SQL are test failures.
RECORD_STUBS = {
    "WeChatApis.kt": r'''package t.mma.hooks.api.core
import java.io.Closeable
object WeChatApis {
 var db:Database?=Database();val queue=Network();var hostVersion:Version?=null
 @JvmStatic fun database()=db
 @JvmStatic fun network()=queue
 @JvmStatic fun account():Account?=null
 @JvmStatic fun version():Version?=hostVersion
 fun reset(){db=Database();queue.requests.clear();queue.accepted=true;queue.error=null;hostVersion=null}
}
class Account {fun selfWxId()=""}
class Version(private val name:String,private val code:Long){fun versionName()=name;fun versionCode()=code}
class Network {val requests=mutableListOf<Any>();var accepted=true;var error:Throwable?=null
 fun sendRequest(scene:Any):Boolean {error?.let{throw it};requests+=scene;return accepted}
}
class Database {
 val images=mutableMapOf<String,Map<String,Any?>>()
 val sent=mutableMapOf<List<String>,Map<String,Any?>>()
 val sentRows=mutableMapOf<List<String>,List<Map<String,Any?>>>()
 val parents=mutableMapOf<String,Map<String,Any?>>()
 val queries=mutableListOf<Pair<String,List<String>>>()
 val requestedColumns=mutableListOf<String>()
 var created=0;var closed=0;var nullCursor=false
 var error:Throwable?=null;var parentError:Throwable?=null
 var cursorErrorStage="";var cursorErrorParent=false
 val known=setOf("id","reserved1","reserved3","msgSvrId","bigImgPath","midImgPath","thumbImgPath","cdnImgURL",
     "msglocalid","msgTalker","offset","totalLen")
 fun rawQuery(sql:String,args:Array<String>):Cursor? {
  queries+=sql to args.toList()
  val parent=sql=="SELECT * FROM ImgInfo2 WHERE id=?"
  error?.let{throw it};if(parent)parentError?.let{throw it}
   val rows=when(sql){
    "SELECT * FROM ImgInfo2 WHERE msgSvrId=?"->listOfNotNull(images[args.single()])
    "SELECT * FROM ImgInfo2 WHERE msglocalid=? AND msgTalker=?"->sentRows[args.toList()] ?: listOfNotNull(sent[args.toList()])
    "SELECT * FROM ImgInfo2 WHERE msglocalid=?"->sentRows[args.toList()] ?: listOfNotNull(sent[args.toList()])
    "SELECT * FROM ImgInfo2 WHERE id=?"->listOfNotNull(parents[args.single()])
    else->error("unexpected SQL: $sql")
   }
   if(nullCursor)return null
   created++
   return Cursor(rows,this,parent)
 }
 fun fail(stage:String,parent:Boolean){
  if(cursorErrorStage==stage && cursorErrorParent==parent)
   throw IllegalStateException("aeskey=fixture-secret CDN-XML <img cdnbigimgurl='secret-url'/>" )
 }
}
class Cursor(private val rows:List<Map<String,Any?>>,private val db:Database,private val parent:Boolean):Closeable {
  private var row:Map<String,Any?>?=null
  private var columns=emptyList<String>()
  private var isClosed=false
  private fun alive(){check(!isClosed){"read after close"}}
  private fun move(index:Int):Boolean {alive();db.fail("move",parent);row=rows.getOrNull(index);columns=row?.keys?.toList().orEmpty();return row!=null}
  fun moveToFirst():Boolean=move(0)
  fun moveToLast():Boolean=move(rows.lastIndex)
 fun getColumnIndex(name:String):Int {
  alive();db.fail("column",parent);check(name in db.known){"unverified column requested: $name"}
  db.requestedColumns+=name;return columns.indexOf(name)
 }
 fun getLong(index:Int):Long {
  alive();db.fail("long",parent);check(index>=0)
  return (row!![columns[index]] as? Number)?.toLong() ?: 0L
 }
 fun getString(index:Int):String? {
  alive();db.fail("string",parent);check(index>=0)
  return row!![columns[index]] as String?
 }
 override fun close(){check(!isClosed){"double close"};isClosed=true;db.closed++;db.fail("close",parent)}
}
''',
    "ImageMigration.kt": '''package yx0
class t {
 companion object {
  var migrated=true;var calls=0;var failure=false
  @JvmStatic fun B3(table:String):Boolean {
   check(table=="ImgInfo2");calls++;check(!failure){"synthetic migration lookup failure"};return migrated
  }
 }
}
''',
    "RecordStorage.kt": r'''package t.mma.hooks.api.media
class RecordStorage {
 val paths=mutableMapOf<String,String>()
 val calls=mutableListOf<List<Any>>()
 var bestPath=""
 var error:Throwable?=null
 fun full(path:String,prefix:String,suffix:String,mkdir:Boolean):String {
  calls+=listOf(path,prefix,suffix,mkdir);error?.let{throw it};return paths[path].orEmpty()
 }
 fun wrongShape(path:String)=path
 fun best(message:NativeImageMessage)=bestPath
 companion object {
  val shared=RecordStorage()
  @JvmStatic fun instance()=shared
  @JvmStatic fun staticFull(path:String,prefix:String,suffix:String,mkdir:Boolean)=shared.full(path,prefix,suffix,mkdir)
  @JvmStatic fun staticBest(message:NativeImageMessage)=shared.bestPath
 }
}
''',
    "ImageRecords.kt": r'''package t.mma.hooks.api.media
import android.content.Context
import com.tencent.mm.vfs.z6
import t.mma.dexkit.DexFinder
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.core.Database
import t.mma.hooks.api.model.WeChatMessage
import t.mma.utils.RuntimeLogStore
import java.io.File
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.lang.reflect.Modifier

interface RecordProgress { fun progress():Int }
class RecordScene(val imageId:Long,val msgId:Long,val talker:String,val mode:Int,
    val callback:RecordProgress,val source:Int)
private var cases=0
private var assertions=0
private val failures=mutableListOf<String>()
private lateinit var root:File
private lateinit var api:WeChatImageApi
private val logs=mutableListOf<String>()
private val db get()=WeChatApis.db!!
private const val NORMAL_XML="<msg><img aeskey='normal-aes' cdnmidimgurl='normal-url' length='12'/></msg>"
private const val NORMAL_RESERVED_XML="<msg><img aeskey='normal-reserved-aes' cdnmidimgurl='normal-reserved-url' length='12'/></msg>"
private const val HD_RESERVED_XML="<msg><img aeskey='hd-reserved-aes' cdnbigimgurl='HD-reserved-url' hdlength='100'/></msg>"
private const val HD_XML="<msg><img aeskey='hd-aes' cdnbigimgurl='HD-url' hdlength='100'/></msg>"
private fun msg(id:Long=123,svr:Long=987,type:Int=3,talker:String="room",send:Int=0)=
 WeChatMessage(id,svr,type,2,send,1,talker,"<msg><img aeskey='unrelated-message-aes'/></msg>",
  "THUMBNAIL://message-thumb","<img aeskey='unrelated-reserved-aes'/>","",0)
private fun received(parent:Long=29,svr:Long=987)=linkedMapOf<String,Any?>(
 "cdnImgURL" to NORMAL_XML,"thumbImgPath" to "THUMBNAIL_DIRPATH://normal-thumb",
 "msgSvrId" to svr,"reserved1" to parent,"id" to 17L,
 "midImgPath" to "normal-secondary.jpg","bigImgPath" to "normal-big.jpg")
private fun hd(id:Long=29,svr:Long=0)=linkedMapOf<String,Any?>(
 "midImgPath" to "parent-secondary-must-stay-private.jpg","id" to id,
 "thumbImgPath" to "THUMBNAIL://parent-thumb-must-stay-private","msgSvrId" to svr,
 "cdnImgURL" to HD_XML,"bigImgPath" to "HD-big.jpg")
private fun seed(){db.images["987"]=received();db.parents["29"]=hd()}
private fun info(message:WeChatMessage=msg())=api.imageSourceInfoForMessage(message)!!
private fun expect(value:Boolean,reason:String){assertions++;check(value){reason}}
private fun cursorClosed(){expect(db.closed==db.created,"all created cursors close exactly once")}
private fun storageApi(static:Boolean=false):WeChatImageApi {
 val finder=DexFinder().apply {
  imageStoragePathMethod=RecordStorage::class.java.getMethod(if(static)"staticFull" else "full",String::class.java,String::class.java,String::class.java,Boolean::class.javaPrimitiveType)
  imageStorageGetterMethod=RecordStorage::class.java.getMethod("instance")
 }
 return WeChatImageApi(Context(File(root,"storage-$cases").apply{mkdirs()}),finder,{logs+=it})
}
private fun test(name:String,action:()->Unit){
  cases++;WeChatApis.reset();logs.clear();RuntimeLogStore.messages.clear();RuntimeLogStore.errors.clear()
  yx0.t.migrated=true;yx0.t.calls=0;yx0.t.failure=false
 z6.files.clear();z6.opens=0;z6.closed=0;z6.interruptRead=false
 RecordStorage.shared.apply{paths.clear();calls.clear();bestPath="";error=null}
 api=WeChatImageApi(Context(File(root,"case-$cases").apply{mkdirs()}),DexFinder(),{logs+=it})
 try{action();cursorClosed();println("PASS $name")}
 catch(error:Throwable){failures+="$name: ${error.javaClass.simpleName}: ${error.message}";println("FAIL ${failures.last()}");error.printStackTrace()}
}
fun main(args:Array<String>){
 root=File(args[0]).apply{mkdirs()}
 test("public Java snapshot is immutable with six raw String fields"){
  val type=WeChatImageApi.ImageSourceInfo::class.java
  expect(Modifier.isPublic(type.modifiers)&&Modifier.isStatic(type.modifiers)&&Modifier.isFinal(type.modifiers),"public static final nested snapshot")
  val names=setOf("originalPath","normalPath","secondaryPath","thumbPath","originalMetadata","normalMetadata")
  expect(type.fields.map{it.name}.toSet()==names,"frozen public field names")
  for(field in type.fields)expect(field.type==String::class.java && Modifier.isFinal(field.modifiers),"immutable String field ${field.name}")
  expect(type.constructors.isEmpty(),"only API creates validated snapshots")
 }
 test("complete parent preserves original and received source separation"){
  seed();val value=info()
  expect(value.originalPath=="HD-big.jpg" && value.normalPath=="normal-big.jpg","big paths separated by parent provenance")
  expect(value.secondaryPath=="normal-secondary.jpg" && value.thumbPath=="THUMBNAIL_DIRPATH://normal-thumb","secondary/thumb are received fields")
  expect(value.originalMetadata==HD_XML && value.normalMetadata==NORMAL_XML,"different per-quality AES/XML preserved")
  expect(db.queries==listOf("SELECT * FROM ImgInfo2 WHERE msgSvrId=?" to listOf("987"),"SELECT * FROM ImgInfo2 WHERE id=?" to listOf("29")),"bound positional identity parameters")
  expect(WeChatApis.queue.requests.isEmpty() && !api.canDownloadForMessage(),"read works before native installer and never submits network")
  expect(z6.opens==0 && logs.isEmpty() && RuntimeLogStore.messages.isEmpty(),"snapshot has no VFS materialization or raw logging")
 }
 test("partial parent is raw source metadata rather than completion certification"){
  seed();db.parents["29"]=hd().apply{put("offset",99L);put("totalLen",100L)}
  val partial=info()
  expect(partial.originalPath=="HD-big.jpg" && partial.originalMetadata==HD_XML,"partial HD remains discoverable for later validation/download")
  db.parents["29"]=hd().apply{put("offset",100L);put("totalLen",100L)}
  expect(info().originalMetadata==partial.originalMetadata,"completion status is deliberately separate API")
 }
 test("received normal row never becomes original when no parent exists"){
  db.images["987"]=received(parent=0)
  val value=info()
  expect(value.originalPath.isEmpty() && value.originalMetadata.isEmpty(),"normal XML/path never promoted to original")
  expect(value.normalPath=="normal-big.jpg" && value.normalMetadata==NORMAL_XML,"normal raw fields retained")
  expect(db.queries.size==1,"no parent guess query")
 }
 test("missing parent preserves received data without cross-quality fallback"){
  db.images["987"]=received()
  val value=info()
  expect(value.originalPath.isEmpty() && value.originalMetadata.isEmpty(),"missing parent has empty HD fields")
  expect(value.normalMetadata==NORMAL_XML && value.normalPath=="normal-big.jpg","received row survives absent parent")
 }
 test("self-link and nonpositive parent ids never certify another quality"){
  for(parent in listOf(17L,0L,-29L)){
   db.images["987"]=received(parent);val value=info()
   expect(value.originalPath.isEmpty() && value.originalMetadata.isEmpty(),"invalid parent=$parent excluded")
  }
  expect(db.queries.size==3,"self/negative links issue no id queries")
 }
 test("missing optional columns are empty and no unknown columns are guessed"){
  db.images["987"]=linkedMapOf("id" to 17L)
  val value=info()
  expect(value.originalPath.isEmpty() && value.normalPath.isEmpty() && value.secondaryPath.isEmpty() && value.thumbPath.isEmpty(),"missing paths empty")
  expect(value.originalMetadata.isEmpty() && value.normalMetadata.isEmpty(),"missing metadata empty")
  expect(db.requestedColumns.all{it in db.known},"only documented known columns requested")
 }
 test("NULL optional strings and absent parent columns remain empty"){
  db.images["987"]=received().apply{put("bigImgPath",null);put("midImgPath",null);put("thumbImgPath",null);put("cdnImgURL",null)}
  db.parents["29"]=mapOf("id" to 29L)
  val value=info()
  expect(value.originalPath.isEmpty() && value.normalPath.isEmpty() && value.secondaryPath.isEmpty() && value.thumbPath.isEmpty(),"NULL paths normalized")
  expect(value.originalMetadata.isEmpty() && value.normalMetadata.isEmpty(),"NULL XML normalized without filling from message/reserved")
 }
 test("independent missing metadata never borrows the opposite quality"){
  seed();db.parents["29"]=hd().apply{remove("cdnImgURL")}
  expect(info().originalMetadata.isEmpty() && info().normalMetadata==NORMAL_XML,"missing HD XML does not borrow normal AES")
  db.parents["29"]=hd();db.images["987"]=received().apply{remove("cdnImgURL")}
  expect(info().normalMetadata.isEmpty() && info().originalMetadata==HD_XML,"missing normal XML does not borrow HD AES")
 }
 test("raw values retain whitespace and token/absolute/VFS representations"){
  db.images["987"]=received().apply{put("bigImgPath","vfs://image2/normal");put("midImgPath","  secondary raw  ");put("cdnImgURL","  $NORMAL_XML\n")}
  db.parents["29"]=hd().apply{put("bigImgPath",File(root,"not-downloaded-HD.jpg").absolutePath);put("cdnImgURL","\n$HD_XML  ")}
  val value=info()
  expect(value.normalPath=="vfs://image2/normal" && value.secondaryPath=="  secondary raw  ","no implicit token or VFS resolution")
  expect(value.originalPath==File(root,"not-downloaded-HD.jpg").absolutePath,"not-yet-existing explicit HD path preserved")
  expect(value.normalMetadata=="  $NORMAL_XML\n" && value.originalMetadata=="\n$HD_XML  ","XML remains exact raw data")
  expect(z6.opens==0,"snapshot never opens paths")
 }
 test("invalid message identity skips all database access"){
  val invalid=listOf(msg(id=0),msg(id=-1),msg(svr=0),msg(svr=-1),msg(type=1),msg(talker=""),msg(talker=" \n\t"))
  expect(api.imageSourceInfoForMessage(null)==null,"null message excluded")
  for(message in invalid)expect(api.imageSourceInfoForMessage(message)==null,"invalid message excluded")
  expect(db.queries.isEmpty(),"invalid identities never query")
 }
 test("database absent empty and null cursors are transient misses"){
  WeChatApis.db=null;expect(api.imageSourceInfoForMessage(msg())==null,"unavailable DB")
  WeChatApis.db=Database();expect(api.imageSourceInfoForMessage(msg())==null,"empty result")
  db.nullCursor=true;expect(api.imageSourceInfoForMessage(msg())==null,"null cursor")
 }
 test("missing or invalid received id fails before parent query"){
  for(row in listOf(mapOf("msgSvrId" to 987L),received().apply{put("id",0L)},received().apply{put("id",-17L)})){
   db.images["987"]=row;expect(api.imageSourceInfoForMessage(msg())==null,"valid received id required")
  }
  expect(db.queries.size==3,"invalid row never follows parent")
 }
 test("server identity matches exactly and historical local-id/talker columns are not queried"){
  db.images["987"]=received(svr=988)
  expect(api.imageSourceInfoForMessage(msg())==null,"received server mismatch rejected")
  db.images["987"]=received(svr=0)
  expect(api.imageSourceInfoForMessage(msg())==null,"received zero server mismatch rejected")
  db.images["987"]=received().apply{put("msglocalid",999L);put("talker","historical-unused")};db.parents["29"]=hd()
  expect(info(msg(id=777,talker="room-with-'?-syntax")).normalMetadata==NORMAL_XML,"actual identity validates without unreliable local columns")
   expect(db.queries.all{it.second.single() in setOf("987","29")},"actual server/id parameter values only")
   expect(db.requestedColumns.none{it=="msglocalid" || it=="msgTalker"},"incoming does not rely on sent local columns")
  }
  test("sent group image uses real local id and conversation before server link is published"){
   val room="group-'?@chatroom";val message=msg(talker=room,send=1);val key=listOf("123",room)
   db.sent[key]=received(svr=0).apply{put("msglocalid",123L);put("msgTalker",room);put("totalLen",12L);put("offset",12L)}
   db.parents["29"]=hd().apply{put("totalLen",100L);put("offset",99L)}
   db.images["987"]=received(parent=0).apply{put("bigImgPath","secondary-selector.jpg")}
   val source=info(message);val status=api.imageDownloadInfoForMessage(message)!!
   expect(source.normalPath=="normal-big.jpg" && source.originalMetadata==HD_XML,"real local row and parent win")
   expect(status.completeLength(false)==12L && status.completeLength(true)==0L,"normal complete and partial parent remain distinct")
   expect(db.queries.map{it.second}==listOf(key,listOf("29"),key,listOf("29")),"same parameterized identity for progress and paths")
    db.parents["29"]=hd(svr=987).apply{put("totalLen",100L);put("offset",100L)}
    expect(api.originalLengthForMessage(message)==100L,"fresh completed linked original")
   }
   test("8.0.80/3220 sent quote follows native latest local ImgInfo2 row"){
    val room="profile-8080@chatroom";val message=msg(talker=room,send=1);val key=listOf("123",room)
    WeChatApis.hostVersion=t.mma.hooks.api.core.Version("8.0.80",3220L)
    db.sentRows[key]=listOf(
     received(parent=0,svr=0).apply{put("id",11L);put("msglocalid",123L);put("msgTalker",room);put("bigImgPath","stale-normal.jpg")},
     received(parent=29,svr=0).apply{put("id",17L);put("msglocalid",123L);put("msgTalker",room);put("bigImgPath","latest-normal.jpg")})
    db.parents["29"]=hd(svr=0).apply{put("id",29L);put("bigImgPath","latest-HD.jpg")}
    val source=api.imageSourceInfoForMessage(message)!!
     expect(source.normalPath=="latest-normal.jpg" && source.originalPath=="latest-HD.jpg",
       "8.0.80 local lookup selects the latest row and its linked HD parent")
   }
   test("8.0.80 unmigrated ImgInfo2 uses native local-only selector and accepts empty talker"){
     val room="old-layout@chatroom";val message=msg(talker=room,send=1)
     WeChatApis.hostVersion=t.mma.hooks.api.core.Version("8.0.80",3220L);yx0.t.migrated=false
     db.sentRows[listOf("123")]=listOf(
       received(parent=0,svr=0).apply{put("id",11L);put("msglocalid",123L);put("msgTalker","")},
       received(parent=29,svr=0).apply{put("msglocalid",123L);put("msgTalker","");put("offset",12L);put("totalLen",12L)})
     db.parents["29"]=hd(svr=0).apply{put("msglocalid",123L);put("msgTalker","");put("offset",100L);put("totalLen",100L)}
     val source=info(message);val status=api.imageDownloadInfoForMessage(message)!!
     expect(source.normalPath=="normal-big.jpg" && source.originalPath=="HD-big.jpg","normal and HD use native unmigrated row identity")
     expect(status.completeLength(true)==100L && status.completeLength(false)==12L,"completion sees the same source rows")
     expect(db.queries.filter{ "msglocalid" in it.first }.all{it.first=="SELECT * FROM ImgInfo2 WHERE msglocalid=?" && it.second==listOf("123")},"no msgTalker predicate on unmigrated rows")
     expect(yx0.t.calls>=2,"migration state is checked fresh rather than cached across account/layout changes")
   }
   test("8.0.80 unmigrated local-only selector preserves serverless ownership and native original admission"){
     val room="serverless-old@chatroom";val message=msg(svr=0,talker=room,send=1)
     WeChatApis.hostVersion=t.mma.hooks.api.core.Version("8.0.80",3220L);yx0.t.migrated=false
     db.sent[listOf("123")]=received(svr=987).apply{put("msglocalid",123L);put("msgTalker","")}
     db.parents["29"]=hd(svr=987).apply{put("msglocalid",123L);put("msgTalker","");put("offset",100L);put("totalLen",100L)}
     expect(api.imageDownloadInfoForMessage(message)!!.completeLength(true)==100L,"matching account-local id binds parent even before server id is published")
     for((column,value) in listOf("msglocalid" to 456L,"msgTalker" to "other@chatroom","msgSvrId" to -1L)){
       db.parents["29"]=hd(svr=0).apply{put("msglocalid",123L);put("msgTalker","");put(column,value)}
       expect(!api.imageDownloadInfoForMessage(message)!!.originalRecordAvailable,"unmigrated parent rejects conflicting $column")
     }
   }
   test("8.0.80 unmigrated local-only results reject conflicting message room and server identity"){
     val message=msg(send=1)
     WeChatApis.hostVersion=t.mma.hooks.api.core.Version("8.0.80",3220L);yx0.t.migrated=false
     for((column,value) in listOf("msglocalid" to 456L,"msgTalker" to "foreign-room","msgSvrId" to 988L)){
       db.sent[listOf("123")]=received().apply{put("msglocalid",123L);put("msgTalker","");put(column,value)}
       expect(api.imageSourceInfoForMessage(message)==null,"conflicting $column is never tolerated")
     }
   }
   test("8.0.80 migrated table remains conversation-bound and never probes local-only fallback"){
     val message=msg(send=1)
     WeChatApis.hostVersion=t.mma.hooks.api.core.Version("8.0.80",3220L)
     db.sent[listOf("123")]=received().apply{put("msglocalid",123L);put("msgTalker","")}
     expect(api.imageSourceInfoForMessage(message)==null,"migrated local-only fixture is never visible")
     expect(db.queries.none{it.first=="SELECT * FROM ImgInfo2 WHERE msglocalid=?"},"no guessed fallback after migrated empty result")
     db.sent[listOf("123","room")]=received().apply{put("msglocalid",123L);put("msgTalker","")}
     expect(api.imageSourceInfoForMessage(message)==null,"migrated empty talker row is rejected")
   }
   test("8.0.80 migration metadata lookup failure keeps strict selector and other versions skip it"){
     val message=msg(send=1);yx0.t.failure=true
     WeChatApis.hostVersion=t.mma.hooks.api.core.Version("8.0.80",3220L)
     db.sent[listOf("123")]=received().apply{put("msglocalid",123L);put("msgTalker","")}
     expect(api.imageSourceInfoForMessage(message)==null,"metadata failure never weakens identity")
     expect(db.queries.none{it.first=="SELECT * FROM ImgInfo2 WHERE msglocalid=?"},"metadata failure keeps conversation predicate")
     yx0.t.calls=0
     WeChatApis.hostVersion=t.mma.hooks.api.core.Version("8.0.80",3221L)
     db.sent[listOf("123","room")]=received(parent=0).apply{put("msglocalid",123L);put("msgTalker","room")}
     expect(info(message).normalPath=="normal-big.jpg" && yx0.t.calls==0,"other builds preserve previous behavior without touching 8080 metadata")
   }
   test("8.0.80 native downloader shares migration-aware lookup with source and completion APIs"){
     val message=msg(svr=0,send=1)
     WeChatApis.hostVersion=t.mma.hooks.api.core.Version("8.0.80",3220L);yx0.t.migrated=false
     db.sent[listOf("123")]=received(svr=0).apply{put("msglocalid",123L);put("msgTalker","")}
     db.parents["29"]=hd(svr=0).apply{put("msglocalid",123L);put("msgTalker","");put("offset",100L);put("totalLen",100L)}
     val context=t.mma.hooks.core.FeatureContext()
     context.manager.constructors=listOf(RecordScene::class.java.declaredConstructors.single())
     t.mma.dexkit.DexMethodCache.reset()
     expect(api.installNativeDownload(context),"native constructor installed independently")
     expect(api.downloadForMessage(message),"unmigrated row is admitted through the production Kotlin service")
     val scene=WeChatApis.queue.requests.single() as RecordScene
     expect(scene.imageId==17L && scene.msgId==123L && scene.talker=="room" && scene.mode==1,"six-argument original request keeps real selected identity")
     expect(api.isDownloadedForMessage(message),"production native status uses the same migration-aware lookup")
   }
   test("8.0.80 migration flag is refreshed and missing host ABI never enables local-only lookup"){
     val message=msg(send=1)
     WeChatApis.hostVersion=t.mma.hooks.api.core.Version("8.0.80",3220L);yx0.t.migrated=false
     db.sent[listOf("123")]=received(parent=0).apply{put("msglocalid",123L);put("msgTalker","");put("bigImgPath","old-layout.jpg")}
     db.sent[listOf("123","room")]=received(parent=0).apply{put("msglocalid",123L);put("msgTalker","room");put("bigImgPath","new-layout.jpg");put("totalLen",12L);put("offset",12L)}
     expect(info(message).normalPath=="old-layout.jpg","unmigrated native flag selects account-global local id")
     yx0.t.migrated=true
     expect(info(message).normalPath=="new-layout.jpg","updated native flag immediately selects conversation-bound layout")
     val withoutHost=object:ClassLoader(RecordScene::class.java.classLoader){
       override fun loadClass(name:String,resolve:Boolean):Class<*> {
         if(name=="yx0.t")throw ClassNotFoundException(name)
         return super.loadClass(name,resolve)
       }
     }
     db.queries.clear()
     expect(WeChatImageApi.readImageDownloadInfo(message,withoutHost)!!.completeLength(false)==12L,"unknown ABI keeps the stricter preexisting identity")
     expect(db.queries.none{it.first=="SELECT * FROM ImgInfo2 WHERE msglocalid=?"},"missing migration member cannot loosen the selector")
   }
   test("8.0.78/3180 keeps the legacy first-row local lookup"){
    val room="profile-8078@chatroom";val message=msg(talker=room,send=1);val key=listOf("123",room)
    WeChatApis.hostVersion=t.mma.hooks.api.core.Version("8.0.78",3180L)
    db.sentRows[key]=listOf(
     received(parent=0,svr=0).apply{put("id",11L);put("msglocalid",123L);put("msgTalker",room);put("bigImgPath","legacy-normal.jpg")},
     received(parent=29,svr=0).apply{put("id",17L);put("msglocalid",123L);put("msgTalker",room);put("bigImgPath","newer-normal.jpg")})
    db.parents["29"]=hd(svr=0).apply{put("id",29L);put("bigImgPath","newer-HD.jpg")}
    val source=api.imageSourceInfoForMessage(message)!!
    expect(source.normalPath=="legacy-normal.jpg" && source.originalPath.isEmpty(),
      "other versions retain the pre-existing first-row policy")
  }
   test("sent local id remains authoritative when the message has no server id"){
    val room="local-only-'?@chatroom";val message=msg(svr=0,send=1,talker=room);val key=listOf("123",room)
    db.sent[key]=received(svr=987).apply{put("msglocalid",123L);put("msgTalker",room);put("totalLen",12L);put("offset",12L)}
    db.parents["29"]=hd(svr=0).apply{put("msglocalid",123L);put("msgTalker",room);put("totalLen",100L);put("offset",0L)}
    val source=api.imageSourceInfoForMessage(message)!!;val status=api.imageDownloadInfoForMessage(message)!!
    expect(source.normalPath=="normal-big.jpg" && source.originalPath=="HD-big.jpg","local row and linked HD parent survive delayed server id")
    expect(status.completeLength(false)==12L && status.originalRecordAvailable && status.completeLength(true)==0L,
      "validated parent permits native HD while partial bytes remain pending")
    expect(db.queries.map{it.second}==listOf(key,listOf("29"),key,listOf("29")),"no server-id zero query or fallback")
   }
   test("serverless sent local match still rejects a foreign linked parent"){
    val room="room";val message=msg(svr=0,send=1,talker=room);val key=listOf("123",room)
    db.sent[key]=received(svr=987).apply{put("msglocalid",123L);put("msgTalker",room)}
    db.parents["29"]=hd(svr=987)
    val source=api.imageSourceInfoForMessage(message)!!;val status=api.imageDownloadInfoForMessage(message)!!
    expect(source.originalPath.isEmpty() && source.originalMetadata.isEmpty(),"positive parent server id requires matching local ownership")
    expect(!status.originalRecordAvailable,"do not admit native original from an unbound parent")
   }
   test("sent server fallback only on missing local row rejects conflicting identities"){
   val message=msg(send=1);val key=listOf("123","room")
   db.images["987"]=received(parent=0).apply{put("totalLen",12L);put("offset",12L)}
   expect(info(message).normalPath=="normal-big.jpg" && api.imageDownloadInfoForMessage(message)!!.completeLength(false)==12L,"exact server fallback")
   expect(db.queries.map{it.second}==listOf(key,listOf("987"),key,listOf("987")),"server selected only after empty local result")
   for((name,value) in listOf("msglocalid" to 456L,"msgTalker" to "another","msgSvrId" to 988L)){
    db.sent[key]=received().apply{put("msglocalid",123L);put("msgTalker","room");put(name,value)}
    expect(api.imageSourceInfoForMessage(message)==null && api.imageDownloadInfoForMessage(message)==null,"conflicting local $name never falls through")
    db.sent.clear();db.images["987"]=received().apply{put(name,value)}
    expect(api.imageSourceInfoForMessage(message)==null && api.imageDownloadInfoForMessage(message)==null,"conflicting server $name rejected")
    db.images["987"]=received()
   }
  }
  test("sent parent never borrows another local message, group or server's original"){
   val message=msg(send=1);seed()
   for((name,value) in listOf("msglocalid" to 456L,"msgTalker" to "another","msgSvrId" to 988L,"id" to 30L)){
    db.parents["29"]=hd().apply{put(name,value);put("totalLen",100L);put("offset",100L)}
    val source=info(message);val status=api.imageDownloadInfoForMessage(message)!!
    expect(source.originalPath.isEmpty() && source.originalMetadata.isEmpty(),"discard mismatched HD $name")
    expect(!status.originalRecordAvailable && status.originalId==29L && status.completeLength(true)==0L,"keep HD requirement without foreign completion")
   }
  }
  test("transient sent reference cannot select any records"){
   seed();val message=msg(id=0,send=1)
   expect(api.imageSourceInfoForMessage(message)==null && api.imageDownloadInfoForMessage(message)==null,"no transient image row")
   expect(db.queries.isEmpty(),"transient reference issues no database query")
  }
 test("HD parent accepts server zero or same identity and rejects foreign identity/id"){
  seed()
  for(svr in listOf(0L,987L)){db.parents["29"]=hd(svr=svr);expect(info().originalMetadata==HD_XML,"HD parent server=$svr accepted")}
  for(row in listOf(hd(svr=988),hd(svr=-1),hd(id=30))){
   db.parents["29"]=row;val value=info()
   expect(value.originalPath.isEmpty() && value.originalMetadata.isEmpty(),"foreign parent discarded as one quality")
   expect(value.normalMetadata==NORMAL_XML,"validated received XML survives")
  }
 }
 test("fresh reads see late received row parent and replacement metadata"){
  expect(api.imageSourceInfoForMessage(msg())==null,"initial row absent")
  db.images["987"]=received(parent=0);val normal=info()
  expect(normal.originalPath.isEmpty(),"normal row appears")
  db.images["987"]=received();expect(info().originalPath.isEmpty(),"parent link appears before parent")
  db.parents["29"]=hd();val first=info()
  expect(first.originalMetadata==HD_XML,"late HD row observed")
  db.images["987"]=received(parent=31).apply{put("cdnImgURL","new normal XML")}
  db.parents["31"]=hd(id=31).apply{put("bigImgPath","new-HD.jpg");put("cdnImgURL","new HD XML")}
  val latest=info()
  expect(latest.originalPath=="new-HD.jpg" && latest.originalMetadata=="new HD XML" && latest.normalMetadata=="new normal XML","fresh pointer/path/XML observed")
  expect(first.originalMetadata==HD_XML && normal.normalMetadata==NORMAL_XML,"prior snapshots remain immutable")
 }
 test("distinct actual messages never reuse another message's records"){
  seed();db.images["654"]=received(parent=0,svr=654).apply{put("bigImgPath","other-normal.jpg");put("cdnImgURL","other AES XML")}
  expect(info(msg(id=9,svr=654,talker="other-room")).normalMetadata=="other AES XML","second actual message selects own row")
  expect(info().originalMetadata==HD_XML && info().normalMetadata==NORMAL_XML,"first message remains isolated")
  expect(db.queries.any{it.second==listOf("654")},"actual second server id bound")
 }
 test("parent database failure preserves received fields with rate-limited redacted logs"){
  seed();db.parentError=IllegalStateException("aeskey=fixture-secret CDN-XML")
  repeat(3){val value=info();expect(value.originalPath.isEmpty() && value.originalMetadata.isEmpty() && value.normalMetadata==NORMAL_XML,"parent failure retains normal only")}
  expect(RuntimeLogStore.messages.size==1,"parent polling failure logged once")
  expect(RuntimeLogStore.messages.single().contains("stage=parent") && RuntimeLogStore.messages.single().contains("IllegalStateException"),"fixed diagnostic stage and type")
  expect(RuntimeLogStore.errors.all{it==null} && RuntimeLogStore.messages.none{it.contains("fixture-secret")||it.contains("CDN-XML")},"no throwable cause or XML retained")
  db.parentError=null;expect(info().originalMetadata==HD_XML,"later read recovers after transient exception")
 }
 test("received query failure redacts message cause and raw records"){
  db.error=IllegalStateException("aeskey=fixture-secret CDN-XML",RuntimeException("secret cause XML"))
  repeat(3){expect(api.imageSourceInfoForMessage(msg())==null,"query failure is a miss")}
  expect(RuntimeLogStore.messages.size==1 && RuntimeLogStore.messages.single().contains("stage=received"),"received failure logged once")
  expect(RuntimeLogStore.errors.all{it==null},"raw throwable never attached")
  expect((RuntimeLogStore.messages+logs).none{it.contains("fixture-secret")||it.contains("CDN-XML")||it.contains("secret cause")},"messages/causes/records excluded from logs")
 }
 for(parent in listOf(false,true))for(stage in listOf("move","column","long","string","close")){
  test("${if(parent)"parent" else "received"} cursor $stage failure closes and redacts"){
   seed();db.cursorErrorParent=parent;db.cursorErrorStage=stage
   val value=api.imageSourceInfoForMessage(msg())
   if(parent)expect(value!=null && value.originalPath.isEmpty() && value.originalMetadata.isEmpty() && value.normalMetadata==NORMAL_XML,"failed parent remains isolated")
   else expect(value==null,"received cursor failure rejects entire received record")
   expect(RuntimeLogStore.messages.size==1 && RuntimeLogStore.errors.all{it==null},"one sanitized diagnostic without raw throwable")
   expect(RuntimeLogStore.messages.none{it.contains("fixture-secret")||it.contains("secret-url")||it.contains("<img")},"sensitive exception details excluded")
  }
 }
 test("DB full filename expands with empty prefix suffix mkdir false and fresh VFS"){
  api=storageApi();val storage=RecordStorage.shared
  storage.paths["HD-big.jpg"]="vfs://image2/HD-big.jpg";z6.files["vfs://image2/HD-big.jpg"]=byteArrayOf(1,2)
  val first=api.resolveImageStoragePath("HD-big.jpg")
  expect(File(first).readBytes().contentEquals(byteArrayOf(1,2)),"bare filename expands to readable image2 VFS")
  z6.files["vfs://image2/HD-big.jpg"]=byteArrayOf(1,2,3,4)
  val second=api.resolveImageStoragePath("HD-big.jpg")
  expect(second==first && File(second).readBytes().contentEquals(byteArrayOf(1,2,3,4)),"latest bytes replace prior partial copy")
  expect(storage.calls==listOf(listOf("HD-big.jpg","","",false),listOf("HD-big.jpg","","",false)),"verified exact 4-arg no-create invocation")
 }
 test("storage resolver direct absolute and VFS work before discovery"){
  val file=File(root,"direct-db-HD.jpg").apply{writeBytes(byteArrayOf(4,5))}
  expect(api.resolveImageStoragePath(file.absolutePath)==file.absolutePath,"absolute path uses direct reader without discovery")
  z6.files["vfs://direct-db-HD"]=byteArrayOf(6,7)
  expect(File(api.resolveImageStoragePath("vfs://direct-db-HD")).readBytes().contentEquals(byteArrayOf(6,7)),"VFS uses direct reader without discovery")
  expect(RecordStorage.shared.calls.isEmpty(),"direct candidates skip native storage resolver")
 }
 test("storage resolver rejects thumbnail schemes before native or VFS access"){
  api=storageApi()
  for(path in listOf("THUMBNAIL://x","thumbnail://x","THUMBNAIL_DIRPATH://x","thumbnail_dirpath://x")){
   z6.files[path]=byteArrayOf(1)
   expect(api.resolveImageStoragePath(path).isEmpty(),"thumb token never becomes DB big path")
  }
  expect(z6.opens==0 && RecordStorage.shared.calls.isEmpty(),"no thumbnail materialization or native call")
 }
 test("storage resolver handles late file and rejects unknown unexpanded paths"){
  api=storageApi();val storage=RecordStorage.shared
  storage.paths["late-HD.jpg"]="vfs://image2/late-HD"
  expect(api.resolveImageStoragePath("late-HD.jpg").isEmpty(),"missing VFS pending")
  z6.files["vfs://image2/late-HD"]=byteArrayOf(7,8,9)
  expect(File(api.resolveImageStoragePath("late-HD.jpg")).readBytes().contentEquals(byteArrayOf(7,8,9)),"new download appears on later read")
  storage.paths["relative.jpg"]="relative-result.jpg"
  expect(api.resolveImageStoragePath("relative.jpg").isEmpty(),"unexpanded relative path rejected")
  expect(api.resolveImageStoragePath("").isEmpty(),"empty path rejected")
 }
 test("storage resolver validates discovered shape and rejects oversized output"){
  val finder=DexFinder().apply{imageStoragePathMethod=RecordStorage::class.java.getMethod("wrongShape",String::class.java)}
  api=WeChatImageApi(Context(File(root,"bad-shape").apply{mkdirs()}),finder,null)
  expect(api.resolveImageStoragePath("HD-big.jpg").isEmpty(),"wrong discovered signature never invoked")
  expect(RecordStorage.shared.calls.isEmpty(),"no guessed invocation")
  api=storageApi();RecordStorage.shared.paths["huge.jpg"]="vfs://image2/huge"
  z6.files["vfs://image2/huge"]=ByteArray(20*1024*1024+1)
  expect(api.resolveImageStoragePath("huge.jpg").isEmpty(),"20MiB storage materialization cap")
 }
 test("storage resolver failure and cancellation retain no raw path exception"){
  api=storageApi();RecordStorage.shared.error=IllegalStateException("aeskey=fixture-secret DB raw XML")
  repeat(3){expect(api.resolveImageStoragePath("HD-big.jpg").isEmpty(),"storage exception becomes pending miss")}
  expect(RuntimeLogStore.messages.size==1 && RuntimeLogStore.errors.all{it==null},"one sanitized native path failure")
  expect(RuntimeLogStore.messages.none{it.contains("fixture-secret")||it.contains("DB raw XML")},"path exception details excluded")
  val calls=RecordStorage.shared.calls.size
  Thread.currentThread().interrupt()
  try{expect(api.resolveImageStoragePath("HD-big.jpg").isEmpty() && RecordStorage.shared.calls.size==calls,"pre-interrupted resolver has no native side effects")}
  finally{Thread.interrupted()}
 }
 test("getBigPicPath relative token expands through image2 with instance or static method"){
  for(static in listOf(false,true)){
   val storage=RecordStorage.shared
   storage.bestPath="HD-from-best.jpg";storage.paths["HD-from-best.jpg"]="vfs://image2/best-HD"
   z6.files["vfs://image2/best-HD"]=byteArrayOf(8,9,10)
   val finder=DexFinder().apply {
    imageBestPathMethod=RecordStorage::class.java.getMethod(if(static)"staticBest" else "best",NativeImageMessage::class.java)
    imageStoragePathMethod=RecordStorage::class.java.getMethod("full",String::class.java,String::class.java,String::class.java,Boolean::class.javaPrimitiveType)
    imageStorageGetterMethod=RecordStorage::class.java.getMethod("instance")
   }
   api=WeChatImageApi(Context(File(root,"best-$static").apply{mkdirs()}),finder,null)
   expect(File(api.resolveBestAvailablePath(NativeImageMessage())).readBytes().contentEquals(byteArrayOf(8,9,10)),"best raw DB filename expanded with static=$static")
  }
  expect(RecordStorage.shared.calls.all{it==listOf("HD-from-best.jpg","","",false)},"best path never enters thumbnail token resolver")
 }
 test("existing download info contract and compatibility methods remain available"){
  val type=WeChatImageApi::class.java
  expect(type.getMethod("imageDownloadInfoForMessage",WeChatMessage::class.java).returnType==WeChatImageApi.ImageDownloadInfo::class.java,"old snapshot ABI")
  for(name in listOf("resolveOriginalPathToken","resolveReadableImagePath","resolvePathToken"))expect(type.getMethod(name,String::class.java).returnType==String::class.java,"existing $name ABI")
  expect(type.getMethod("resolveImagePathToken",String::class.java,Boolean::class.javaPrimitiveType).returnType==String::class.java,"existing native bool bridge ABI")
 }
  test("reserved3 restores received and HD metadata independently"){
   seed()
   db.images["987"]=received().apply{remove("cdnImgURL");put("reserved3",NORMAL_RESERVED_XML)}
   db.parents["29"]=hd().apply{remove("cdnImgURL");put("reserved3",HD_RESERVED_XML)}
   val value=info()
   expect(value.normalMetadata==NORMAL_RESERVED_XML,"received fallback preserves original XML")
   expect(value.originalMetadata==HD_RESERVED_XML,"HD fallback preserves original XML")
   expect(!value.normalMetadata.contains("hd-reserved-aes") && !value.originalMetadata.contains("normal-reserved-aes"),"per quality AES stays isolated")
  }
  test("cdnImgURL takes precedence over reserved3 for both qualities"){
   seed()
   db.images["987"]=received().apply{put("reserved3",NORMAL_RESERVED_XML)}
   db.parents["29"]=hd().apply{put("reserved3",HD_RESERVED_XML)}
   val value=info()
   expect(value.normalMetadata==NORMAL_XML && value.originalMetadata==HD_XML,"explicit CDN metadata wins")
   expect("reserved3" !in db.requestedColumns,"unused fallback column is not read")
  }
  test("NULL empty and whitespace CDN fields fall back within same row"){
   for(blank in listOf<String?>(null,""," \n\t")){
    db.images["987"]=received().apply{put("cdnImgURL",blank);put("reserved3",NORMAL_RESERVED_XML)}
    db.parents["29"]=hd().apply{put("cdnImgURL",blank);put("reserved3",HD_RESERVED_XML)}
    val value=info()
    expect(value.normalMetadata==NORMAL_RESERVED_XML && value.originalMetadata==HD_RESERVED_XML,"blank CDN metadata recovers exact same row XML")
   }
  }
  test("reserved3 root img retains surrounding whitespace"){
   val raw=" \n<img aeskey='root-aes' cdnbigimgurl='root-HD' hdlength='100'/> \n"
   db.images["987"]=received(parent=0).apply{remove("cdnImgURL");put("reserved3",raw)}
   expect(info().normalMetadata==raw,"root img preserves byte representation")
  }
  test("reserved3 invalid structures never merge URL and AES across nodes"){
   seed()
   for(raw in listOf(
    "arbitrary cdnbigimgurl='secret' aeskey='secret'",
    "<msg><img cdnbigimgurl='x'/></msg>",
    "<msg><img aeskey='x'/></msg>",
    "<msg><img aeskey=' ' cdnbigimgurl='x'/></msg>",
    "<msg><img aeskey='x' cdnbigimgurl=' '/></msg>",
    "<msg><box><img aeskey='x' cdnbigimgurl='x'/></box></msg>",
    "<msg><img aeskey='x'/><img cdnbigimgurl='x'/></msg>",
    "<msg><img aeskey='x' cdnbigimgurl='x'/><img aeskey='y' cdnbigimgurl='y'/></msg>",
    "<other><img aeskey='x' cdnbigimgurl='x'/></other>"
   )){
    db.images["987"]=received().apply{remove("cdnImgURL");put("reserved3",raw)}
    val value=info()
    expect(value.normalMetadata.isEmpty(),"unverified XML ignored")
    expect(value.originalMetadata==HD_XML,"parent credentials never borrowed by base")
   }
  }
  test("reserved3 DTD entities malformed and oversized XML are rejected without stderr"){
   val old=System.err;val captured=ByteArrayOutputStream()
   try{
    System.setErr(PrintStream(captured,true,"UTF-8"))
    for(raw in listOf(
     "<!DOCTYPE msg [<!ENTITY secret SYSTEM 'file:///synthetic-secret'>]><msg><img aeskey='x' cdnbigimgurl='x'/></msg>",
     "<!ENTITY secret 'value'><img aeskey='x' cdnbigimgurl='x'/>",
     "<img aeskey='fixture-secret' cdnbigimgurl='x'",
     "<img aeskey='fixture-secret' cdnbigimgurl='&unknown;'/>",
     "x".repeat(2*1024*1024+1)
    )){
     db.images["987"]=received(parent=0).apply{remove("cdnImgURL");put("reserved3",raw)}
     expect(info().normalMetadata.isEmpty(),"unsafe XML ignored")
    }
   }finally{System.setErr(old)}
   expect(captured.size()==0,"parser emits no raw credentials")
   expect(RuntimeLogStore.messages.isEmpty(),"optional invalid XML produces no secret diagnostics")
  }
  test("reserved3 parent miss never inherits base XML"){
   db.images["987"]=received().apply{remove("cdnImgURL");put("reserved3",NORMAL_RESERVED_XML)}
   db.parents["29"]=hd().apply{remove("cdnImgURL");put("reserved3","unrelated")}
   val value=info()
   expect(value.normalMetadata==NORMAL_RESERVED_XML && value.originalMetadata.isEmpty(),"missing parent metadata remains isolated")
  }
 println("RESULT image source records Java API: $cases cases, $assertions assertions, ${failures.size} failures")
 if(failures.isNotEmpty())throw AssertionError(failures.joinToString("\n"))
}
''',
}


def main() -> None:
    java, lib, std = compiler_tools()
    android = sdk_path()
    owned = [p for p in SOURCES if p.name in ("WeChatImageApi.java", "WeChatImageDownloadApi.kt")]
    before = {str(p): hashlib.sha256(p.read_bytes()).hexdigest() for p in owned}
    with tempfile.TemporaryDirectory(prefix="q-image-records-", dir=os.environ.get("HCHAT_TEST_TMP", str(ROOT.parent.parent))) as td:
        temp = Path(td)
        deps = [std, android, dependency("kavaref-core", "1.1.0", temp, lib),
                dependency("kavaref-extension", "1.1.0", temp, lib), dependency("kotlin-reflect", "2.4.0", temp, lib)]
        cache = {name: text for name, text in CACHE_STUBS.items() if name != "OriginalCache.kt"}
        fixtures = []
        for name, text in {**STUBS, **cache, **RECORD_STUBS}.items():
            path = temp / name
            path.write_text(text, encoding="utf-8", newline="\n")
            fixtures.append(path)
        output = temp / "classes"
        output.mkdir()
        args = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn", "-classpath",
                os.pathsep.join(map(str, deps)), "-d", str(output), *map(str, SOURCES + fixtures)]
        argfile = temp / "compile.args"
        argfile.write_text("\n".join('"' + a.replace('\\', '/') + '"' for a in args), encoding="utf-8", newline="\n")
        print("Compiling production Java ImageSourceInfo with real KavaReflector/KavaRef and Message model", flush=True)
        subprocess.run([java, "-Xmx512m", "-cp", str(lib / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True, timeout=90)
        javac = str(Path(java).with_name("javac.exe" if os.name == "nt" else "javac"))
        if not Path(javac).is_file():
            javac = shutil.which("javac") or javac
        java_sources = [p for p in SOURCES + fixtures if p.suffix == ".java"]
        jargs = ["-encoding", "UTF-8", "-proc:none", "-source", "17", "-target", "17", "-classpath",
                 os.pathsep.join(map(str, [output, *deps])), "-d", str(output), *map(str, java_sources)]
        jfile = temp / "javac.args"
        jfile.write_text("\n".join('"' + a.replace('\\', '/') + '"' for a in jargs), encoding="utf-8", newline="\n")
        subprocess.run([javac, "@" + str(jfile)], check=True, timeout=90)
        assert (output / "t/mma/hooks/api/media/WeChatImageApi$ImageSourceInfo.class").is_file()
        subprocess.run([java, "-cp", os.pathsep.join(map(str, [output, *deps])),
                        "t.mma.hooks.api.media.ImageRecordsKt", str(temp / "run")], check=True, timeout=30)
    assert {str(p): hashlib.sha256(p.read_bytes()).hexdigest() for p in owned} == before, "Production image APIs changed during records regression"
    print("PASS production Java ImageSourceInfo: fresh message-bound rows; independent HD/normal XML/path provenance; optional columns; resource closure; redacted polling failures", flush=True)


if __name__ == "__main__":
    main()
