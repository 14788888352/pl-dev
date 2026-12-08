"""Run the production original-image resolver on the JVM without Gradle.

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
    private val mediaApi=Media()
    var mediaReady=true
    var databaseReady=true
    fun media():Media?=if(mediaReady) mediaApi else null
    fun database():Database?=if(databaseReady) db else null
    fun reset() { mediaReady=true;databaseReady=true;imageApi.reset();db.reset() }
}
class Media { fun images():WeChatImageApi?=WeChatApis.imageApi }
class Database {
    var native:Any?=Any()
    val requests=mutableListOf<Long>()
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
    @Volatile var nativeLength=0L
    val nativeStatusCalls=java.util.concurrent.atomic.AtomicInteger()
    var nativeBeforeDownload:(()->Unit)?=null
    var nativeSubmitted=CountDownLatch(1)
    val nativeRequests=CopyOnWriteArrayList<WeChatMessage>()
    fun canDownloadForMessage():Boolean=nativeReady
    fun originalLengthForMessage(message:WeChatMessage):Long { nativeStatusCalls.incrementAndGet();return nativeLength }
    fun downloadForMessage(message:WeChatMessage):Boolean {
        nativeRequests+=message;nativeSubmitted.countDown();nativeBeforeDownload?.invoke();return nativeSubmit
    }
    var tokenPath=""
    @Volatile var originalTokenPath=""
    var originalTokenCalls=0
    var beforeOriginalToken:(()->Unit)?=null
    var bestCalls=0
    var tokenCalls=0
    var canDownload=true
    var downloadReadyCalls=0
    var submit=true
    var payload:ByteArray?=null
    var downloadError=false
    var pending=false
    var beforeDownload:(()->Unit)?=null
    var callback:DownloadCallback?=null
    var submitted=CountDownLatch(1)
    val requests=CopyOnWriteArrayList<Request>()
    fun resolveBestAvailablePath(native:Any):String { bestCalls++;return bestPath }
    fun resolvePathToken(token:String):String { tokenCalls++;return tokenPath }
    fun resolveOriginalPathToken(token:String):String { originalTokenCalls++;beforeOriginalToken?.invoke();return originalTokenPath }
    fun canDownloadCdn():Boolean { downloadReadyCalls++;return canDownload }
    fun downloadCdn(md5:String,url:String,key:String,path:String,type:Int,length:Int,cb:DownloadCallback):Boolean {
        val request=Request(md5,url,key,path,type,length)
        requests+=request;callback=cb;submitted.countDown();beforeDownload?.invoke()
        if(!submit) return false
        if(pending) return true
        if(downloadError) cb.onError("fixture error")
        else { File(path).writeBytes(payload?:byteArrayOf());cb.onSuccess(File(path)) }
        return true
    }
    fun completeLate(bytes:ByteArray) {
        val path=File(requests.single().path)
        path.writeBytes(bytes);callback!!.onSuccess(path)
    }
    fun reset() {
        bestPath="";tokenPath="";originalTokenPath="";originalTokenCalls=0;beforeOriginalToken=null;bestCalls=0;tokenCalls=0;canDownload=true;downloadReadyCalls=0
        nativeReady=false;nativeSubmit=true;nativeLength=0L;nativeBeforeDownload=null
        nativeSubmitted=CountDownLatch(1);nativeRequests.clear();nativeStatusCalls.set(0)
        submit=true;payload=null;downloadError=false;pending=false;beforeDownload=null;callback=null
        submitted=CountDownLatch(1);requests.clear()
    }
}
''',
}


def hashes() -> dict[str, str]:
    return {str(path): hashlib.sha256(path.read_bytes()).hexdigest() for path in [*SOURCES, FIXTURE]}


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
        subprocess.run([java, "-cp", str(libraries / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True)
        subprocess.run([java, "-Xmx512m", "-Djava.awt.headless=true", "-Djava.io.tmpdir=" + str(temp), "-cp",
                        os.pathsep.join([str(temp / "classes"), *map(str, dependencies)]),
                        "t.mma.hooks.items.quoteai.Quote_ai_image_source_fixtureKt", str(temp / "run"), args.case], check=True)
    if hashes() != before:
        raise RuntimeError("Production source or fixture changed during regression; rerun the stable revision")
    print("PASS original-image production sources and fixture remained unchanged", flush=True)


if __name__ == "__main__":
    main()
