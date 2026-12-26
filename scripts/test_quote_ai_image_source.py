"""Run production incoming-cache and strict outgoing image policies without Gradle.

The real WeChat message/XML model and QuoteAiImageSource execute unchanged.
Only native WeChat API calls and Android BitmapFactory are doubled; BitmapFactory
uses ImageIO header inspection and real sampled decode, never canned dimensions.
All generated source/classes and source-image fixtures stay in HCHAT_TEST_TMP (or
--temp-root / a short workspace ancestor on Windows). No external service is used.
"""
from __future__ import annotations

import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile
import shutil

from test_quote_ai_client import FIXTURES, toolchain

ROOT = Path(__file__).resolve().parents[1]
SOURCES = [
    ROOT / "app/src/main/java/t/mma/hooks/items/quoteai/QuoteAiImageSource.kt",
    ROOT / "app/src/main/java/t/mma/hooks/api/model/WeChatMessage.kt",
    ROOT / "app/src/main/java/t/mma/hooks/api/model/WeChatMessageTypes.kt",
]
FIXTURE = ROOT / "scripts/quote_ai_image_source_fixture.kt"
API_FIXTURE = ROOT / "scripts/quote_ai_image_source_api_fixture.kt"
# Verified host ABI doubles, not another implementation of the production resolver.
# The service has separate original/normal resources so generic M2 fallback cannot
# accidentally make the missing explicit-ORIGIN integration pass.
ORIGINAL_PATH_STUBS = {
    "NativeOriginalMessage.kt": """package com.tencent.mm.storage
open class f9
""",
    "OriginalResourceType.kt": """package jv5
enum class e0 {
 UNKNOWN, ORIGIN_IMAGE, MID_IMAGE, THUMB_IMAGE, HD_THUMB_IMAGE;
 companion object {
  @JvmField val f=UNKNOWN
  @JvmField val g=ORIGIN_IMAGE
  @JvmField val h=MID_IMAGE
  @JvmField val i=THUMB_IMAGE
  @JvmField val m=HD_THUMB_IMAGE
 }
}
""",
    "OriginalPathInterface.kt": """package ep3
interface u0 : fi5.m
""",
    "OriginalPathServices.kt": """package fi5
interface m
abstract class w : m
class n0 { companion object {
 var calls=0
 @JvmStatic fun c(type:Class<*>):m? {
  check(type==ep3.u0::class.java);calls++;return mc0.b.shared
 }
} }
""",
    "OriginalPathStorage.kt": """package mc0
import com.tencent.mm.storage.f9
import jv5.e0
data class OriginalCall(val message:f9,val type:e0,val name:String,val prefix:String,val suffix:String,val mkdir:Boolean,val forWrite:Boolean)
class b : fi5.w(),ep3.u0 {
 val originals=mutableMapOf<Pair<f9,String>,String>()
 val calls=mutableListOf<OriginalCall>()
 var beforeResolve:(()->Unit)?=null
 fun Nj(message:f9,type:e0,name:String,prefix:String,suffix:String,mkdir:Boolean,forWrite:Boolean):String {
  check(type==e0.g && type.name=="ORIGIN_IMAGE" && prefix.isEmpty() && suffix.isEmpty() && !mkdir && !forWrite)
  calls+=OriginalCall(message,type,name,prefix,suffix,mkdir,forWrite)
  beforeResolve?.invoke()
  return originals[message to name].orEmpty()
 }
 fun reset(){originals.clear();calls.clear();beforeResolve=null;fi5.n0.calls=0}
 companion object {val shared=b()}
}
""",
}
STUBS = {
    "BitmapFactory.kt": FIXTURES["BitmapFactory.kt"],
    "Apis.kt": '''package t.mma.hooks.api.core
import t.mma.hooks.api.media.WeChatImageApi
object WeChatApis {
    val imageApi=WeChatImageApi()
    val db=Database()
    val messages=Messages()
    private val mediaApi=Media()
    var mediaReady=true
    var databaseReady=true
    fun media():Media?=if(mediaReady) mediaApi else null
    fun database():Database?=if(databaseReady) db else null
    fun message()=messages
    fun reset() { mediaReady=true;databaseReady=true;imageApi.reset();db.reset();messages.storeApi.reset() }
}
class Messages { val storeApi=Store();fun store():Store?=storeApi }
class Store {
    var current:t.mma.hooks.api.model.WeChatMessage?=null
    var beforeRead:((Int)->Unit)?=null
    var reads=0
    fun getMessageById(id:Long):t.mma.hooks.api.model.WeChatMessage? { beforeRead?.invoke(++reads);return current?.takeIf { it.msgId==id } }
    fun getMessageBySvrId(talker:String,id:Long):t.mma.hooks.api.model.WeChatMessage? { beforeRead?.invoke(++reads);return current }
    fun reset() { current=null;beforeRead=null;reads=0 }
}
class Media { fun images():WeChatImageApi?=WeChatApis.imageApi }
class Database {
    var native:Any?=Any()
    val requests=java.util.concurrent.CopyOnWriteArrayList<Long>()
    val boundRequests=java.util.concurrent.CopyOnWriteArrayList<Pair<String,Long>>()
    fun nativeMessageById(id:Long):Any? { requests+=id;return native }
    fun nativeMessageById(talker:String,id:Long):Any? { boundRequests+=talker to id;return nativeMessageById(id) }
    fun reset() { native=Any();requests.clear();boundRequests.clear() }
}
''',
    "WeChatImageApi.kt": '''package t.mma.hooks.api.media
import java.io.File
import t.mma.hooks.api.model.WeChatMessage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
class WeChatImageApi {
    interface DownloadCallback { fun onSuccess(file:File);fun onError(message:String) }
    data class Request(val md5:String,val url:String,val key:String,val path:String,val type:Int,val length:Int)
    @Volatile var bestPath=""
    var nativeReady=false
    var nativeSubmit=true
    var nativeParentGuard=false
    val nativeAcceptedRequests=CopyOnWriteArrayList<WeChatMessage>()
    @Volatile var nativeLength=0L
    @Volatile var nativeInfo:ImageDownloadInfo?=null
    class ImageSourceInfo(val originalPath:String,val normalPath:String,val secondaryPath:String,
        val thumbPath:String,val originalMetadata:String,val normalMetadata:String)
    @Volatile var sourceInfo:ImageSourceInfo?=null
    val sourceInfoCalls=java.util.concurrent.atomic.AtomicInteger()
    val sourceInfoMessages=CopyOnWriteArrayList<WeChatMessage>()
    var beforeSourceInfo:((Int)->Unit)?=null
    fun imageSourceInfoForMessage(message:WeChatMessage):ImageSourceInfo? {
        sourceInfoMessages+=message
        val call=sourceInfoCalls.incrementAndGet();beforeSourceInfo?.invoke(call)
        return sourceInfo
    }
    class ImageDownloadInfo(val imageId:Long,val originalId:Long,val normalOffset:Long,val normalLength:Long,
        val originalOffset:Long,val originalLength:Long,
        val originalRecordAvailable:Boolean=originalId>0 && originalId!=imageId) {
        fun completeLength(original:Boolean):Long {
            if(imageId<=0 || (original && (!originalRecordAvailable || originalId<=0 || originalId==imageId))) return 0L
            val length=if(original) originalLength else normalLength
            val offset=if(original) originalOffset else normalOffset
            return if(length>0 && offset==length) length else 0L
        }
    }
    val nativeStatusCalls=java.util.concurrent.atomic.AtomicInteger()
    var beforeNativeStatus:((Int)->Unit)?=null
    var nativeOriginalSubmit:Boolean?=null
    var nativeNormalSubmit:Boolean?=null
    var nativeBeforeDownload:(()->Unit)?=null
    var nativeOriginalBeforeDownload:(()->Unit)?=null
    var nativeNormalBeforeDownload:(()->Unit)?=null
    var nativeOriginalError:Throwable?=null
    var nativeNormalError:Throwable?=null
    var nativeSubmitted=CountDownLatch(1)
    var nativeNormalSubmitted=CountDownLatch(1)
    val nativeRequests=CopyOnWriteArrayList<WeChatMessage>()
    val nativeAttemptParentIds=CopyOnWriteArrayList<Long>()
    fun canDownloadForMessage():Boolean=nativeReady
    fun imageDownloadInfoForMessage(message:WeChatMessage):ImageDownloadInfo? {
        beforeNativeStatus?.invoke(nativeStatusCalls.incrementAndGet())
        return nativeInfo ?: nativeLength.takeIf { it>0 }?.let { ImageDownloadInfo(17,29,0,0,it,it) }
    }
    fun originalLengthForMessage(message:WeChatMessage):Long=imageDownloadInfoForMessage(message)?.completeLength(true) ?: 0L
    val nativeModes=CopyOnWriteArrayList<Boolean>()
    fun downloadForMessage(message:WeChatMessage,requireOriginal:Boolean=true):Boolean {
        nativeRequests+=message;nativeModes+=requireOriginal;nativeAttemptParentIds+=nativeInfo?.originalId ?: 0L;nativeSubmitted.countDown()
        nativeOriginalError?.let { throw it }
        if(nativeParentGuard && requireOriginal && ((nativeInfo?.originalId ?: 0L)<=0 || nativeInfo?.originalRecordAvailable==false)) return false
        val accepted=nativeOriginalSubmit ?: nativeSubmit
        if(accepted) { nativeAcceptedRequests+=message;nativeBeforeDownload?.invoke();nativeOriginalBeforeDownload?.invoke() }
        return accepted
    }
    fun downloadNormalForMessage(message:WeChatMessage):Boolean {
        nativeRequests+=message;nativeModes+=false;nativeNormalSubmitted.countDown()
        nativeNormalError?.let { throw it }
        nativeBeforeDownload?.invoke();nativeNormalBeforeDownload?.invoke();return nativeNormalSubmit ?: nativeSubmit
    }
    var tokenPath=""
    @Volatile var originalTokenPath=""
    var originalTokenCalls=0
    @Volatile var normalTokenPath=""
    val imageTokenModes=CopyOnWriteArrayList<Boolean>()
    var beforeNormalToken:(()->Unit)?=null
    var beforeOriginalToken:(()->Unit)?=null
    var bestCalls=0
    var tokenCalls=0
    var canDownload=true
    var downloadReadyCalls=0
    var submit=true
    var payload:ByteArray?=null
    val payloads=mutableMapOf<String,ByteArray>()
    val payloadsByType=mutableMapOf<Pair<String,Int>,ByteArray>()
    val failingRequestTypes=mutableSetOf<Pair<String,Int>>()
    val rejectedRequestTypes=mutableSetOf<Pair<String,Int>>()
    val pendingRequestTypes=mutableSetOf<Pair<String,Int>>()
    val failingUrls=mutableSetOf<String>()
    var downloadError=false
    var downloadErrorMessage="fixture error"
    var pending=false
    val pendingUrls=mutableSetOf<String>()
    val rejectedUrls=mutableSetOf<String>()
    var beforeDownload:(()->Unit)?=null
    var beforeRequest:((Request)->Unit)?=null
    val callbacks=CopyOnWriteArrayList<DownloadCallback>()
    var submitted=CountDownLatch(1)
    val requests=CopyOnWriteArrayList<Request>()
    val readablePaths=CopyOnWriteArrayList<String>()
    val tokenRequests=CopyOnWriteArrayList<String>()
    val tokenPaths=mutableMapOf<String,String>()
    val originalTokenPaths=mutableMapOf<String,String>()
    val normalTokenPaths=mutableMapOf<String,String>()
    val vfsPaths=mutableMapOf<String,String>()
    val storagePaths=mutableMapOf<String,String>()
    val storageRequests=CopyOnWriteArrayList<String>()
    fun resolveImageStoragePath(path:String):String {
        storageRequests+=path
        return storagePaths[path] ?: if(File(path).isAbsolute || path.startsWith("vfs://")) path else ""
    }
    fun resolveOriginalImageStoragePath(native:Any,parentPath:String):String=""
    fun resolveReadableImagePath(path:String):String {
        readablePaths+=path
        return when {
            File(path).isAbsolute -> path
            path.startsWith("vfs://") -> vfsPaths[path].orEmpty()
            else -> ""
        }
    }
    fun resolveBestAvailablePath(native:Any):String { bestCalls++;return bestPath }
    fun resolvePathToken(token:String):String { tokenCalls++;tokenRequests+=token;return tokenPaths[token] ?: tokenPath }
    fun resolveOriginalPathToken(token:String):String {
        originalTokenCalls++;tokenRequests+=token;beforeOriginalToken?.invoke();return originalTokenPaths[token] ?: originalTokenPath
    }
    fun resolveImagePathToken(token:String,original:Boolean):String {
        imageTokenModes+=original;tokenRequests+=token
        return if(original) resolveOriginalPathToken(token) else { beforeNormalToken?.invoke();normalTokenPaths[token] ?: normalTokenPath }
    }
    fun canDownloadCdn():Boolean { downloadReadyCalls++;return canDownload }
    @Synchronized fun downloadCdn(md5:String,url:String,key:String,path:String,type:Int,length:Int,cb:DownloadCallback):Boolean {
        val request=Request(md5,url,key,path,type,length)
        requests+=request;callbacks+=cb;submitted.countDown();beforeDownload?.invoke();beforeRequest?.invoke(request)
        val identity=Pair(url,type)
        if(!submit || url in rejectedUrls || identity in rejectedRequestTypes) return false
        if(pending || url in pendingUrls || identity in pendingRequestTypes) return true
        if(downloadError || url in failingUrls || identity in failingRequestTypes) cb.onError(downloadErrorMessage)
        else { File(path).writeBytes(payloadsByType[identity] ?: payloads[url] ?: payload ?: byteArrayOf());cb.onSuccess(File(path)) }
        return true
    }
    fun completeLate(bytes:ByteArray,index:Int=0) {
        val path=File(requests[index].path)
        path.writeBytes(bytes);callbacks[index].onSuccess(path)
    }
    fun errorLate(message:String,index:Int=0) { callbacks[index].onError(message) }
    fun completeWithFile(file:File,index:Int=0) { callbacks[index].onSuccess(file) }
    fun reset() {
        bestPath="";tokenPath="";originalTokenPath="";originalTokenCalls=0;beforeOriginalToken=null;bestCalls=0;tokenCalls=0;canDownload=true;downloadReadyCalls=0
        nativeReady=false;nativeSubmit=true;nativeParentGuard=false;nativeAcceptedRequests.clear();nativeLength=0L;nativeInfo=null;nativeBeforeDownload=null
        sourceInfo=null;sourceInfoCalls.set(0);sourceInfoMessages.clear();beforeSourceInfo=null
        beforeNativeStatus=null;nativeOriginalSubmit=null;nativeNormalSubmit=null
        nativeOriginalBeforeDownload=null;nativeNormalBeforeDownload=null;nativeOriginalError=null;nativeNormalError=null
        normalTokenPath="";imageTokenModes.clear();beforeNormalToken=null
        nativeSubmitted=CountDownLatch(1);nativeNormalSubmitted=CountDownLatch(1);nativeRequests.clear();nativeModes.clear();nativeAttemptParentIds.clear();nativeStatusCalls.set(0)
        submit=true;payload=null;payloads.clear();failingUrls.clear();downloadError=false;downloadErrorMessage="fixture error";pending=false
        pendingUrls.clear();rejectedUrls.clear();beforeDownload=null;beforeRequest=null;callbacks.clear();readablePaths.clear();vfsPaths.clear()
        tokenRequests.clear();tokenPaths.clear();originalTokenPaths.clear();normalTokenPaths.clear()
        storagePaths.clear();storageRequests.clear();payloadsByType.clear();failingRequestTypes.clear();rejectedRequestTypes.clear();pendingRequestTypes.clear()
        submitted=CountDownLatch(1);requests.clear()
    }
}
''',
}


def hashes() -> dict[str, str]:
    return {str(path): hashlib.sha256(path.read_bytes()).hexdigest() for path in [*SOURCES, FIXTURE, API_FIXTURE, Path(__file__)]}


def run_api_integration(temp_root: str | Path | None) -> None:
    """Run ImageSource with the actual public ImageApi instead of the policy double."""
    from test_wechat_image_download import SOURCES as API_SOURCES, STUBS as API_STUBS, compiler_tools, dependency, sdk_path
    from test_quote_ai_original import CACHE_STUBS
    from test_quote_ai_image_records import RECORD_STUBS

    sources = [*API_SOURCES, SOURCES[0]]
    owned = [*sources, API_FIXTURE]
    before = {str(path): hashlib.sha256(path.read_bytes()).hexdigest() for path in owned}
    java, libraries, stdlib = compiler_tools()
    with tempfile.TemporaryDirectory(prefix="q-source-api-", dir=temp_root) as temporary:
        temp = Path(temporary)
        dependencies = [stdlib, sdk_path(), dependency("kavaref-core", "1.1.0", temp, libraries),
                        dependency("kavaref-extension", "1.1.0", temp, libraries), dependency("kotlin-reflect", "2.4.0", temp, libraries)]
        api_stub = RECORD_STUBS["WeChatApis.kt"].replace(
            " var db:Database?=Database();val queue=Network();var hostVersion:Version?=null",
            """ var db:Database?=Database();val queue=Network();var hostVersion:Version?=null
 var imageApi:t.mma.hooks.api.media.WeChatImageApi?=null
 val storeApi=Store();private val messages=Messages();private val mediaApi=Media()
 @JvmStatic fun message()=messages
 @JvmStatic fun media()=mediaApi"""
        ).replace("class Database {", """class Store {
 var current:t.mma.hooks.api.model.WeChatMessage?=null
 fun getMessageById(id:Long)=current?.takeIf{it.msgId==id}
 fun getMessageBySvrId(talker:String,id:Long)=current?.takeIf{it.talker==talker && it.msgSvrId==id}
}
class Messages { fun store()=WeChatApis.storeApi }
class Media { fun images()=WeChatApis.imageApi }
class Database {
 var native:Any?=null
 val nativeRequests=mutableListOf<Long>()
 val boundNativeRequests=mutableListOf<Pair<String,Long>>()
 fun nativeMessageById(id:Long):Any? {nativeRequests+=id;return native}
 fun nativeMessageById(talker:String,id:Long):Any? {boundNativeRequests+=talker to id;return nativeMessageById(id)}""")
        api_stub = api_stub.replace("class Database {\n", "class Database {\n var beforeQuery:((Int)->Unit)?=null\n")
        api_stub = api_stub.replace("  val parent=sql==", "  beforeQuery?.invoke(queries.size)\n  val parent=sql==")
        stubs = {**API_STUBS, **{name: text for name, text in CACHE_STUBS.items() if name != "OriginalCache.kt"},
                 "WeChatApis.kt": api_stub, "ImageMigration.kt": RECORD_STUBS["ImageMigration.kt"],
                 "BitmapFactory.kt": FIXTURES["BitmapFactory.kt"], **ORIGINAL_PATH_STUBS}
        stubs["Storage.kt"] = stubs["Storage.kt"].replace(
            "class NativeImageMessage", "class NativeImageMessage : com.tencent.mm.storage.f9()")
        fixtures = [API_FIXTURE]
        for name, text in stubs.items():
            path = temp / name
            path.write_text(text, encoding="utf-8", newline="\n")
            fixtures.append(path)
        output = temp / "classes"
        output.mkdir()
        args = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn", "-classpath",
                os.pathsep.join(map(str, dependencies)), "-d", str(output), *map(str, sources + fixtures)]
        argfile = temp / "compiler.args"
        argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"' for arg in args), encoding="utf-8")
        encoding = ["-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8"]
        print("Compiling production QuoteAiImageSource + public Java ImageApi + native service + KavaReflector", flush=True)
        subprocess.run([java, *encoding, "-Xmx512m", "-cp", str(libraries / "*"),
                        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True, timeout=90)
        javac = str(Path(java).with_name("javac.exe" if os.name == "nt" else "javac"))
        if not Path(javac).is_file():
            javac = shutil.which("javac") or javac
        args = ["-encoding", "UTF-8", "-proc:none", "-source", "17", "-target", "17", "-classpath",
                os.pathsep.join(map(str, [output, *dependencies])), "-d", str(output),
                *map(str, [path for path in sources + fixtures if path.suffix == ".java"])]
        argfile = temp / "javac.args"
        argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"' for arg in args), encoding="utf-8")
        subprocess.run([javac, "@" + str(argfile)], check=True, timeout=90)
        assert (output / "t/mma/hooks/api/media/WeChatImageApi.class").is_file()
        subprocess.run([java, *encoding, "-Xmx512m", "-Djava.awt.headless=true", "-cp",
                        os.pathsep.join(map(str, [output, *dependencies])),
                        "t.mma.hooks.items.quoteai.Quote_ai_image_source_api_fixtureKt", str(temp / "run")], check=True, timeout=30)
    if {str(path): hashlib.sha256(path.read_bytes()).hexdigest() for path in owned} != before:
        raise RuntimeError("Production image API/source changed during integration; rerun stable sources")
    print("PASS public ImageApi + ImageSource integration used unchanged production sources", flush=True)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--case", default="", help="Run case names containing this text")
    parser.add_argument("--api-integration-only", action="store_true", help="Execute only the production public ImageApi integration")
    parser.add_argument("--temp-root", type=Path, help="Short writable directory for generated fixtures")
    args = parser.parse_args()
    java, libraries, dependencies = toolchain()
    # Only Kotlin stdlib and annotations are needed; no HTTP or downloaded JSON.
    dependencies = [path for path in dependencies if path.name.startswith(("kotlin-stdlib-", "annotations-"))]
    temp_root = args.temp_root or os.environ.get("HCHAT_TEST_TMP") or (ROOT.parent if os.name == "nt" else None)
    if args.api_integration_only:
        run_api_integration(temp_root)
        return
    before = hashes()
    with tempfile.TemporaryDirectory(prefix="quote-original-", dir=temp_root) as temporary:
        temp = Path(temporary)
        fixtures = [FIXTURE]
        for name, text in STUBS.items():
            path = temp / name
            path.write_text(text, encoding="utf-8")
            fixtures.append(path)
        arguments = ["-no-stdlib", "-no-reflect", "-nowarn", "-jvm-target", "17", "-classpath",
                     os.pathsep.join(map(str, dependencies)), "-d", str(temp / "classes"), *map(str, SOURCES + fixtures)]
        argfile = temp / "compiler.args"
        argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"' for arg in arguments), encoding="utf-8")
        print("Compiling production QuoteAiImageSource and WeChatMessage with real ImageIO validation", flush=True)
        encoding = ["-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8"]
        subprocess.run([java, *encoding, "-cp", str(libraries / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True)
        subprocess.run([java, *encoding, "-Xmx512m", "-Djava.awt.headless=true", "-Djava.io.tmpdir=" + str(temp), "-cp",
                        os.pathsep.join([str(temp / "classes"), *map(str, dependencies)]),
                        "t.mma.hooks.items.quoteai.Quote_ai_image_source_fixtureKt", str(temp / "run"), args.case], check=True)
    if hashes() != before:
        raise RuntimeError("Production source or fixture changed during regression; rerun the stable revision")
    print("PASS original-image production sources and fixture remained unchanged", flush=True)
    if not args.case:
        run_api_integration(temp_root)


if __name__ == "__main__":
    main()
