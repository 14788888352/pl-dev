"""Run real quote trigger/runtime Kotlin with fake host services; no Gradle or live chat."""
from pathlib import Path
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / "app/src/main/java/t/mma/hooks/items/quoteai"
STUBS = {
    "Context.kt": '''package android.content
open class Context(val cacheDir: java.io.File)
''',
    "Apis.kt": '''package t.mma.hooks.api.core
import t.mma.hooks.api.model.WeChatMessage
object WeChatApis {
    val accountApi = Account(); val messages = Messages(); val mediaApi = Media()
    fun account() = accountApi
    fun message() = messages
    fun media() = mediaApi
}
class Account { @Volatile var id = "account-a"; fun selfWxId() = "account-a"; fun getSelfProfileField(field:Int) = id }
class Messages { val senderApi = Sender(); val storeApi = Store(); fun sender() = senderApi; fun store() = storeApi }
class Sender {
    val sent = java.util.concurrent.CopyOnWriteArrayList<Pair<String,String>>()
    @Volatile var accepted = true
    fun sendText(talker: String, text: String): Boolean { sent += talker to text; return accepted }
}
class Store { @Volatile var original: WeChatMessage? = null; fun getMessageBySvrId(talker:String,id:Long) = original }
class Media { val api = Images(); fun images() = api }
class Images {
    val sent = java.util.concurrent.CopyOnWriteArrayList<Pair<String,String>>()
    @Volatile var accepted = true
    fun sendOriginal(talker:String,path:String):Boolean { sent += talker to path; return accepted }
}
''',
    "Account.kt": '''package t.mma.hooks.api.contact
object WeChatAccountApi { const val FIELD_WXID = 2 }
''',
    "Log.kt": '''package t.mma.utils
object HLog { fun e(message:String, error:Throwable?=null) {} }
''',
    "QuoteAiFakes.kt": '''package t.mma.hooks.items.quoteai
import android.content.Context
import java.io.File
import t.mma.hooks.api.model.WeChatMessage
class QuoteAiException(message:String): java.io.IOException(message)
data class QuoteAiConfig(val apiKey:String="secret-key")
data class QuoteAiInput(val question:String,val quotedText:String,val imageFile:File?=null,val editImage:Boolean=false)
data class QuoteAiResult(val text:String="",val images:List<File> = emptyList())
object QuoteAiSettings {
    @Volatile var enabled = true
    fun isEnabled(c:Context)=enabled
    fun keyword(c:Context)="#豆包"
    fun load(c:Context)=QuoteAiConfig()
}
class QuoteAiClient {
    companion object {
        fun failureReason(error:Throwable,config:QuoteAiConfig) = error.message.orEmpty()
        val inputs = java.util.concurrent.CopyOnWriteArrayList<QuoteAiInput>()
        @Volatile var response = QuoteAiResult("AI answer")
        @Volatile var error:Exception? = null
        @Volatile var gate:java.util.concurrent.CountDownLatch? = null
    }
    fun execute(config:QuoteAiConfig,input:QuoteAiInput,dir:File):QuoteAiResult {
        inputs += input
        gate?.await()
        error?.let { throw it }
        return response
    }
}
object QuoteAiImageSource { fun prepare(message:WeChatMessage,dir:File):File = File(dir,"quoted").also { it.writeText("image") } }
''',
    "Main.kt": r'''package t.mma.hooks.items.quoteai
import android.content.Context
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.model.WeChatMessage
import java.io.File
import java.util.concurrent.CountDownLatch

private var assertions = 0
fun expect(value:Boolean,label:String) { check(value) { label }; assertions++ }
fun until(label:String, condition:()->Boolean) {
    val end = System.nanoTime() + 3_000_000_000L
    while (!condition() && System.nanoTime() < end) Thread.sleep(5)
    expect(condition(),label)
}
fun quote(id:Long,title:String="#豆包 问题",out:Int=1,type:Int=1,time:Long=System.currentTimeMillis()) = WeChatMessage(
    id,0,49,1,out,time,"source-chat",
    "<msg><appmsg><title><![CDATA[$title]]></title><type>57</type><refermsg><type>$type</type><svrid>88</svrid><content><![CDATA[quoted text]]></content></refermsg></appmsg></msg>",
    "","","",0,"","account-a"
)
fun main(args:Array<String>) {
    val now = System.currentTimeMillis()
    expect(QuoteAiTrigger.match(quote(1),"#豆包")?.question == "问题","strip keyword")
    expect(QuoteAiTrigger.match(quote(2,"#豆包子 请总结"),"#豆包") == null,"keyword boundary")
    expect(QuoteAiTrigger.match(quote(201,"#豆包 图片的风格是什么？"),"#豆包")?.editImage == false,"style question")
    expect(QuoteAiTrigger.match(quote(202,"#豆包 为什么这里添加了文字？"),"#豆包")?.editImage == false,"why question")
    expect(QuoteAiTrigger.match(quote(3," #豆包： 请总结"),"#豆包")?.question == "请总结","colon")
    expect(QuoteAiTrigger.match(quote(4,"前文#豆包 请总结"),"#豆包") == null,"leading keyword only")
    expect(QuoteAiTrigger.match(quote(5,out=0),"#豆包") == null,"incoming rejected")
    expect(QuoteAiTrigger.match(quote(6),"") == null,"empty disabled")
    expect(QuoteAiTrigger.match(quote(7,"#豆包 把背景换成蓝色"),"#豆包")?.editImage == true,"natural edit")
    expect(QuoteAiTrigger.match(quote(8,"#豆包 这张图片是什么"),"#豆包")?.editImage == false,"vision question")
    expect(QuoteAiTrigger.match(quote(9,"#豆包 怎么修改图片"),"#豆包")?.editImage == false,"how to question")
    expect(QuoteAiTrigger.match(quote(10,"#豆包 /edit please"),"#豆包")?.editImage == true,"explicit edit")
    expect(!QuoteAiTrigger.isFresh(now-120_000,now,now),"historical quote rejected")
    expect(QuoteAiTrigger.isFresh(now/1000,now,now),"seconds timestamp")
    expect(!QuoteAiTrigger.isFresh(0,now,now),"missing timestamp")
    expect(!QuoteAiTrigger.isFresh(now+120_000,now,now),"future timestamp")
    expect(QuoteAiClaims.claim("a","b",1,now),"first identity")
    expect(!QuoteAiClaims.claim("a","b",1,now),"duplicate identity")
    expect(QuoteAiClaims.claim("a","c",1,now),"talker identity")
    expect(QuoteAiClaims.claim("b","b",1,now),"account identity")
    val emojiText = "x".repeat(2999)+"😀"+"z".repeat(10)
    val parts = QuoteAiRuntime.textParts(emojiText)
    expect(parts.joinToString("") == emojiText && parts.all { it.length<=3000 },"lossless emoji chunks")
    expect(parts.none { it.isNotEmpty() && Character.isHighSurrogate(it.last()) },"surrogate boundary")

    val context = Context(File(args[0]).also { it.mkdirs() })
    val sender = WeChatApis.messages.senderApi
    val runtime = QuoteAiRuntime(context)
    runtime.onMessage(quote(101))
    until("result to originating chat") { sender.sent.any { it == "source-chat" to "AI answer" } }
    expect(QuoteAiClient.inputs.last().quotedText == "quoted text","quoted text passed")
    runtime.onMessage(quote(101))
    expect(QuoteAiClient.inputs.size == 1,"runtime duplicate rejected")
    runtime.onMessage(quote(102,out=0))
    runtime.onMessage(quote(103,time=now-100_000))
    expect(QuoteAiClient.inputs.size == 1,"incoming and history ignored")
    runtime.onMessage(quote(104,"#豆包"))
    until("empty question failure") { sender.sent.any { it.second.contains("填写问题") } }
    QuoteAiClient.response=QuoteAiResult()
    runtime.onMessage(quote(105))
    until("empty response failure") { sender.sent.any { it.second.contains("没有返回结果") } }
    QuoteAiClient.error=java.io.IOException("secret-key\nHTTP https://site/key-secret")
    runtime.onMessage(quote(106))
    until("sanitized failure") { sender.sent.any { it.second.contains("接口请求失败") } }
    expect(sender.sent.none { it.second.contains("secret-key") || it.second.contains("https://") },"credentials redacted")
    QuoteAiClient.error=null
    val output=File(args[0],"result.png").also { it.writeText("image") }
    QuoteAiClient.response=QuoteAiResult(images=listOf(output))
    runtime.onMessage(quote(107,"#豆包 换成蓝色背景",type=3))
    until("edited image sent") { WeChatApis.mediaApi.api.sent.isNotEmpty() }
    expect(QuoteAiClient.inputs.last().editImage && QuoteAiClient.inputs.last().imageFile != null,"image edit routed")
    WeChatApis.mediaApi.api.accepted=false
    runtime.onMessage(quote(108,"#豆包 改图",type=3))
    until("image send failure") { sender.sent.any { it.second.contains("图片发送失败") } }
    WeChatApis.mediaApi.api.accepted=true
    QuoteAiClient.response=QuoteAiResult("late result")
    val gate=CountDownLatch(1); QuoteAiClient.gate=gate
    val priorInputs = QuoteAiClient.inputs.size
    runtime.onMessage(quote(109))
    until("request running") { QuoteAiClient.inputs.size > priorInputs }
    WeChatApis.accountApi.id="account-b"
    gate.countDown()
    // A queued sentinel drains the executor without checking asynchronous state too early.
    Thread.sleep(30)
    expect(sender.sent.none { it.second == "late result" },"account switch suppresses result")
    runtime.close()
    QuoteAiClient.gate=null
    WeChatApis.accountApi.id="account-a"
    val before=QuoteAiClient.inputs.size
    runtime.onMessage(quote(110))
    expect(QuoteAiClient.inputs.size==before,"closed runtime ignores tasks")
    val runtime2=QuoteAiRuntime(context)
    runtime2.onMessage(quote(101))
    expect(QuoteAiClient.inputs.size==before,"toggle keeps duplicate identity")
    QuoteAiSettings.enabled=false
    runtime2.onMessage(quote(111))
    expect(QuoteAiClient.inputs.size==before,"disabled runtime ignores tasks")
    runtime2.close()
    println("PASS quote AI runtime: $assertions assertions")
}
''',
}


def main():
    libraries = Path(os.environ.get("KOTLIN_LIB_DIR", "/tmp/pl-kotlin-libs"))
    jars = list(libraries.glob("*.jar"))
    stdlib = next((p for p in jars if p.name.startswith("kotlin-stdlib-")), None)
    if not stdlib:
        raise SystemExit("Set KOTLIN_LIB_DIR to existing compiler JARs")
    java = os.environ.get("JAVA", "java")
    with tempfile.TemporaryDirectory(prefix="quote-ai-runtime-", dir=ROOT.parent.parent if os.name == "nt" else None) as tmp:
        temp = Path(tmp)
        (temp / "out").mkdir()
        files = []
        for name, text in STUBS.items():
            path = temp / name
            path.write_text(text, encoding="utf-8")
            files.append(path)
        sources = [BASE / "QuoteAiTrigger.kt", BASE / "QuoteAiRuntime.kt",
                   ROOT / "app/src/main/java/t/mma/hooks/api/model/WeChatMessage.kt",
                   ROOT / "app/src/main/java/t/mma/hooks/api/model/WeChatMessageTypes.kt"]
        cp = str(libraries / "*")
        subprocess.run([java, "-cp", cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
                        "-classpath", str(stdlib), "-d", str(temp / "out"), *map(str, sources+files)], check=True)
        subprocess.run([java,"-cp",os.pathsep.join([str(temp/"out"),str(stdlib)]),
                        "t.mma.hooks.items.quoteai.MainKt",str(temp/"cache")],check=True)
    feature = (BASE/"QuoteAiFeature.kt").read_text(encoding="utf-8")
    assert "changes.subscribe" in feature and "change.isInsert()" in feature
    assert "message().observe()" not in feature and "MessageMenu" not in feature
    print("PASS one insert-only observation source, no message menu")


if __name__ == "__main__":
    main()
