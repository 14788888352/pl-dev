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

from test_quote_ai_client import FIXTURES, toolchain

ROOT = Path(__file__).resolve().parents[1]
SOURCES = [
    ROOT / "app/src/main/java/t/mma/hooks/items/quoteai/QuoteAiImageSource.kt",
    ROOT / "app/src/main/java/t/mma/hooks/api/model/WeChatMessage.kt",
    ROOT / "app/src/main/java/t/mma/hooks/api/model/WeChatMessageTypes.kt",
]
FIXTURE = ROOT / "scripts/quote_ai_image_source_fixture.kt"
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
    fun nativeMessageById(id:Long):Any? { requests+=id;return native }
    fun reset() { native=Any();requests.clear() }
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
    return {str(path): hashlib.sha256(path.read_bytes()).hexdigest() for path in [*SOURCES, FIXTURE, Path(__file__)]}


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--case", default="", help="Run case names containing this text")
    parser.add_argument("--temp-root", type=Path, help="Short writable directory for generated fixtures")
    args = parser.parse_args()
    java, libraries, dependencies = toolchain()
    # Only Kotlin stdlib and annotations are needed; no HTTP or downloaded JSON.
    dependencies = [path for path in dependencies if path.name.startswith(("kotlin-stdlib-", "annotations-"))]
    temp_root = args.temp_root or os.environ.get("HCHAT_TEST_TMP") or (ROOT.parent if os.name == "nt" else None)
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


if __name__ == "__main__":
    main()
