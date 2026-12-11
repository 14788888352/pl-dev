"""Compile the production QuoteAiClient/Models and exercise real HTTP, without Gradle.

Usage: python scripts/test_quote_ai_client.py [--case SUBSTRING] [--verbose]
JAVA (or JAVA_HOME), KOTLIN_LIB_DIR, OKHTTP_JAR, OKIO_JAR and JSON_JAR can
select existing toolchains. Otherwise the ancestor .toolchain is discovered;
only org.json:json:20240303 is downloaded from Maven Central into test temp.
All generated Kotlin, classes, images and downloaded JARs live in one temporary
folder. The only host substitutes are Android Context/Storage, Android Base64
(backed by java.util.Base64), and BitmapFactory (backed by real ImageIO decode).
The production client, JSON library and OkHttp/okio execute without substitutes.
Ark cases validate JSON generations, original-image data URLs, endpoint/catalog
normalization, legacy official-host routing, and one inference on HTTP failure;
OpenAI multipart edits remain separately covered. Sticker cases cover complete
GIF/WebP/PNG/JPEG bytes and one strictly gated, full-size first-frame PNG fallback.
Animated WebP decoding uses an explicit Pillow-verified Android-codec fixture;
JVM ImageIO decodes actual GIF/PNG/JPEG and performs actual PNG encoding.
"""
from __future__ import annotations

import argparse
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/t/mma/hooks/items/quoteai"
JSON_URL = "https://repo.maven.apache.org/maven2/org/json/json/20240303/json-20240303.jar"

FIXTURES = {
    "Context.kt": r'''package android.content
open class Context { open val applicationContext: Context? get() = this }
''',
    "Storage.kt": r'''package t.mma.preferences
import android.content.Context
object HchatStorage {
    private val stores=mutableMapOf<String,Preferences>()
    fun preferences(c:Context,name:String)=stores.getOrPut(name) { Preferences() }
    fun reset() { stores.clear() }
}
class Preferences {
    val values=linkedMapOf<String,Any>()
    var commits=0
    var commitResult=true
    fun contains(key:String)=values.containsKey(key)
    fun getString(key:String, fallback:String?):String?=values[key] as? String ?: fallback
    fun getBoolean(key:String, fallback:Boolean)=values[key] as? Boolean ?: fallback
    fun getInt(key:String, fallback:Int)=values[key] as? Int ?: fallback
    fun edit()=Editor(this)
}
class Editor(private val preferences:Preferences) {
    private val changes=linkedMapOf<String,Any?>()
    fun putString(key:String,value:String?)=apply { changes[key]=value }
    fun putBoolean(key:String,value:Boolean)=apply { changes[key]=value }
    fun putInt(key:String,value:Int)=apply { changes[key]=value }
    fun commit():Boolean {
        preferences.commits++
        if(!preferences.commitResult) return false
        changes.forEach { (key,value) -> if(value==null) preferences.values.remove(key) else preferences.values[key]=value }
        return true
    }
}
''',
    "Base64.kt": r'''package android.util
object Base64 {
    const val DEFAULT=0; const val NO_PADDING=1; const val NO_WRAP=2; const val CRLF=4; const val URL_SAFE=8
    @JvmStatic fun encodeToString(input:ByteArray,flags:Int):String {
        var encoder=if(flags and URL_SAFE != 0) java.util.Base64.getUrlEncoder() else java.util.Base64.getEncoder()
        if(flags and NO_PADDING != 0) encoder=encoder.withoutPadding()
        return encoder.encodeToString(input)
    }
    @JvmStatic fun decode(input:String,flags:Int):ByteArray {
        val decoder=if(flags and URL_SAFE != 0) java.util.Base64.getUrlDecoder() else java.util.Base64.getDecoder()
        return decoder.decode(input.filterNot { it.isWhitespace() })
    }
    @JvmStatic fun decode(input:ByteArray,flags:Int)=decode(input.toString(Charsets.US_ASCII),flags)
}
''',
    "BitmapFactory.kt": r'''package android.graphics
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
class Bitmap(val width:Int,val height:Int,private var pixels:java.awt.image.BufferedImage?=null) {
    var isRecycled=false; private set
    val allocationByteCount:Int get()=BitmapFactory.allocationOverride ?: (width*height*4)
    init { BitmapFactory.bitmaps+=this }
    fun recycle() { isRecycled=true;pixels?.flush();pixels=null }
    enum class Config { ARGB_8888, RGB_565 }
    enum class CompressFormat { PNG }
    fun compress(format:CompressFormat,quality:Int,output:java.io.OutputStream):Boolean {
        BitmapFactory.beforeCompress?.invoke(output)
        val image=pixels ?: return false
        return ImageIO.write(image,"png",output)
    }
}
object BitmapFactory {
    data class Decode(val width:Int,val height:Int,val sample:Int,val boundsOnly:Boolean)
    val decodes=java.util.concurrent.CopyOnWriteArrayList<Decode>()
    val bitmaps=java.util.concurrent.CopyOnWriteArrayList<Bitmap>()
    @Volatile var beforeDecodeFile:((String,Options?)->Unit)?=null
    @Volatile var beforeDecodeByteArray:((Options?)->Unit)?=null
    @Volatile var beforeCompress:((java.io.OutputStream)->Unit)?=null
    @Volatile var allocationOverride:Int?=null
    // JVM ImageIO has no WebP codec. One explicit, Pillow-verified animated fixture
    // supplies its actual first frame; this substitutes Android decoding, not HTTP/client logic.
    var webpFixture:Pair<ByteArray,ByteArray>?=null
    fun reset() { decodes.clear();bitmaps.clear();beforeDecodeFile=null;beforeDecodeByteArray=null;beforeCompress=null;allocationOverride=null }
    class Options {
        var inJustDecodeBounds=false
        var outWidth=-1; var outHeight=-1; var outMimeType:String?=null
        var inSampleSize=1; var inPreferredConfig:Bitmap.Config?=null
    }
    @JvmStatic fun decodeByteArray(data:ByteArray,offset:Int,length:Int,options:Options?=null):Bitmap? {
        beforeDecodeByteArray?.invoke(options)
        options?.apply { outWidth=-1;outHeight=-1;outMimeType=null }
        if(offset<0 || length<=0 || offset>data.size-length) return null
        webpFixture?.let { (encoded,firstFrame) ->
            if(data.copyOfRange(offset,offset+length).contentEquals(encoded)) {
                val bitmap=decodeByteArray(firstFrame,0,firstFrame.size,options)
                options?.outMimeType="image/webp"
                return bitmap
            }
        }
        return try {
            val stream=ImageIO.createImageInputStream(ByteArrayInputStream(data,offset,length)) ?: return null
            stream.use { input ->
                val readers=ImageIO.getImageReaders(input)
                if(!readers.hasNext()) return null
                val reader=readers.next()
                try {
                    reader.input=input
                    val width=reader.getWidth(0); val height=reader.getHeight(0)
                    options?.apply { outWidth=width;outHeight=height;outMimeType="image/"+reader.formatName.lowercase() }
                    val sample=(options?.inSampleSize ?: 1).coerceAtLeast(1)
                    decodes += Decode(width,height,sample,options?.inJustDecodeBounds==true)
                    if(options?.inJustDecodeBounds==true) null else {
                        val param=reader.defaultReadParam
                        param.setSourceSubsampling(sample,sample,0,0)
                        val decoded=reader.read(0,param) ?: return null
                        Bitmap(decoded.width,decoded.height,decoded)
                    }
                } finally { reader.dispose() }
            }
        } catch (_:Exception) { options?.apply { outWidth=-1;outHeight=-1 };null }
    }
    @JvmStatic fun decodeFile(path:String,options:Options?=null):Bitmap? {
        beforeDecodeFile?.invoke(path,options)
        val bytes=java.io.File(path).readBytes();return decodeByteArray(bytes,0,bytes.size,options)
    }
}
''',
    "QuoteAiClientRegression.kt": r'''package t.mma.hooks.items.quoteai

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO

internal const val SECRET="sk-regression-KEEP-PRIVATE"
internal const val SYSTEM="系统提示：保持精确"
internal const val QUESTION="请分析这条引用"
internal const val QUOTED="引用甲\n引用乙"
internal val FAILURES=mutableListOf<String>()
internal var checks=0
internal var cases=0
internal var verbose=false
internal lateinit var root:File
internal lateinit var sourceImage:File
internal lateinit var png:ByteArray
internal lateinit var b64:String
internal val client=QuoteAiClient()
internal fun expect(value:Boolean,message:String) { checks++;check(value) { message } }
internal fun eq(actual:Any?,expected:Any?,label:String) { expect(actual==expected,"$label: expected=$expected actual=$actual") }
internal fun redact(text:String)=text.replace(SECRET,"[REDACTED]")
internal fun test(name:String,filter:String,block:()->Unit) {
    if(!name.contains(filter,true)) return
    cases++
    try { block();println("PASS $name") }
    catch(e:Throwable) {
        val reason=redact("${e.javaClass.simpleName}: ${e.message}")
        FAILURES += "$name: $reason";println("FAIL $name: $reason")
        if(verbose) e.stackTrace.take(5).forEach { println("  at $it") }
    }
}
internal data class Seen(val method:String,val path:String,val headers:Map<String,List<String>>,val bytes:ByteArray) {
    fun header(name:String)=headers.entries.firstOrNull { it.key.equals(name,true) }?.value?.joinToString(",").orEmpty()
    fun json()=JSONObject(bytes.toString(Charsets.UTF_8))
}
internal class LocalHttp(private val responder:(Seen)->Reply):AutoCloseable {
    private val executor=Executors.newCachedThreadPool { runnable -> Thread(runnable,"quote-ai-http").apply { isDaemon=true } }
    private val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
    val requests=CopyOnWriteArrayList<Seen>()
    val url:String get()="http://127.0.0.1:${server.address.port}"
    init {
        server.executor=executor
        server.createContext("/") { exchange ->
            try {
                val seen=Seen(exchange.requestMethod,exchange.requestURI.toString(),exchange.requestHeaders.mapValues { it.value.toList() },exchange.requestBody.use { it.readBytes() })
                requests += seen
                val reply=responder(seen)
                if(reply.delayMs>0) Thread.sleep(reply.delayMs)
                if(reply.disconnect) { exchange.close() }
                else {
                    reply.headers.forEach { (key,value) -> exchange.responseHeaders.add(key,value) }
                    exchange.responseHeaders.set("Content-Type",reply.contentType)
                    exchange.sendResponseHeaders(reply.status,if(reply.chunked) 0L else reply.bytes.size.toLong())
                    exchange.responseBody.use { it.write(reply.bytes) }
                }
            } catch(_:Exception) { exchange.close() }
        }
        server.start()
    }
    override fun close() { server.stop(0);executor.shutdownNow() }
}
internal data class Reply(
    val bytes:ByteArray="{}".toByteArray(), val status:Int=200, val contentType:String="application/json",
    val headers:Map<String,String> = emptyMap(), val delayMs:Long=0, val disconnect:Boolean=false, val chunked:Boolean=false
)
internal fun json(body:String,status:Int=200)=Reply(body.toByteArray(Charsets.UTF_8),status)
internal fun config(url:String,protocol:String="openai_chat",timeout:Int=3)=QuoteAiConfig(
    baseUrl=url,apiKey=SECRET,protocol=protocol,model="test-model",imageProtocol="openai_images",
    imageModel="edit-model",systemPrompt=SYSTEM,timeoutSeconds=timeout,imageBaseUrl=url,imageApiKey=SECRET
)
internal fun input(withImage:Boolean=false,edit:Boolean=false)=QuoteAiInput(QUESTION,QUOTED,if(withImage) sourceImage else null,edit)
internal fun output()=File(root,"result-${System.nanoTime()}").also { it.mkdirs() }
internal fun execute(config:QuoteAiConfig,input:QuoteAiInput=input())=client.execute(config,input,output())
internal fun failure(config:QuoteAiConfig,input:QuoteAiInput=input()):String {
    val error=try { execute(config,input);null } catch(e:Throwable) { e }
    expect(error!=null,"expected execute failure")
    val reason=QuoteAiClient.failureReason(error!!,config)
    expect(reason.isNotBlank(),"safe failureReason must be nonempty")
    expect(!reason.contains(SECRET),"failureReason leaked configured API key")
    expect(!reason.contains("http://") && !reason.contains("https://"),"failureReason leaked URL")
    return reason
}
internal fun only(server:LocalHttp):Seen { eq(server.requests.size,1,"single HTTP request");return server.requests.single() }
internal fun auth(request:Seen,protocol:String) {
    eq(request.method,"POST","HTTP method")
    expect(request.header("Content-Type").startsWith("application/json"),"JSON Content-Type")
    when(protocol) {
        "anthropic" -> {
            eq(request.header("x-api-key"),SECRET,"Anthropic API key")
            eq(request.header("anthropic-version"),"2023-06-01","Anthropic version")
            eq(request.header("Authorization"),"","Anthropic bearer omitted")
        }
        "gemini" -> {
            eq(request.header("x-goog-api-key"),SECRET,"Gemini API key")
            eq(request.header("Authorization"),"","Gemini bearer omitted")
            expect(!request.path.contains(SECRET),"Gemini key stays out of URL")
        }
        else -> eq(request.header("Authorization"),"Bearer $SECRET","OpenAI bearer")
    }
}
internal fun prompt(text:String) {
    expect(text.contains(QUESTION),"question sent")
    expect(text.contains(QUOTED),"full quoted text sent")
}
internal fun dataUrl(value:String) {
    expect(value.startsWith("data:image/png;base64,"),"PNG data URI")
    expect(Base64.getDecoder().decode(value.substringAfter(',')).contentEquals(png),"exact input image bytes")
}
internal fun hasTexts(text:String,first:String="第一段",second:String="第二段") {
    expect(text.contains(first) && text.contains(second),"all text segments preserved: $text")
    expect(text.indexOf(first)<text.indexOf(second),"text segment order preserved")
}
internal fun images(result:QuoteAiResult,count:Int=1) {
    eq(result.images.size,count,"image result count")
    result.images.forEach { file ->
        expect(file.isFile,"image saved to output directory")
        expect(file.readBytes().contentEquals(png),"saved image bytes unchanged")
        val image=ImageIO.read(file)
        expect(image!=null && image.width==3 && image.height==2,"saved image decodes with actual dimensions")
    }
}
internal fun success(protocol:String)=when(protocol) {
    "openai_chat" -> """{"choices":[{"message":{"content":"第一段第二段"}}]}"""
    "openai_responses" -> """{"output":[{"type":"message","content":[{"type":"output_text","text":"第一段第二段"}]}]}"""
    "anthropic" -> """{"content":[{"type":"text","text":"第一段第二段"}]}"""
    else -> """{"candidates":[{"content":{"parts":[{"text":"第一段第二段"}]}}]}"""
}
internal fun nativeSuffix(protocol:String)=when(protocol) {
    "openai_chat" -> "/v1/chat/completions"
    "openai_responses" -> "/v1/responses"
    "anthropic" -> "/v1/messages"
    else -> "/v1beta/models/test-model:generateContent"
}
internal fun runCases(filter:String) {
    for(protocol in listOf("openai_chat","openai_responses","anthropic","gemini")) {
        for(withImage in listOf(false,true)) test("$protocol ${if(withImage) "image" else "text"} native path headers body",filter) {
            LocalHttp { json(success(protocol)) }.use { server ->
                val result=execute(config(server.url,protocol),input(withImage))
                hasTexts(result.text)
                val request=only(server);eq(request.path,nativeSuffix(protocol),"native endpoint");auth(request,protocol)
                val body=request.json()
                when(protocol) {
                    "openai_chat" -> {
                        eq(body.getString("model"),"test-model","model")
                        val messages=body.getJSONArray("messages")
                        eq(messages.getJSONObject(0).getString("role"),"system","system role")
                        eq(messages.getJSONObject(0).getString("content"),SYSTEM,"system prompt")
                        val user=messages.getJSONObject(1);eq(user.getString("role"),"user","user role")
                        if(withImage) {
                            val parts=user.getJSONArray("content");eq(parts.length(),2,"multimodal part count")
                            eq(parts.getJSONObject(0).getString("type"),"text","text type");prompt(parts.getJSONObject(0).getString("text"))
                            eq(parts.getJSONObject(1).getString("type"),"image_url","image type")
                            val imagePart=parts.getJSONObject(1).getJSONObject("image_url")
                            eq(imagePart.getString("detail"),"high","original image high detail")
                            dataUrl(imagePart.getString("url"))
                        } else prompt(user.getString("content"))
                    }
                    "openai_responses" -> {
                        eq(body.getString("model"),"test-model","model");eq(body.getString("instructions"),SYSTEM,"instructions")
                        val user=body.getJSONArray("input").getJSONObject(0);eq(user.getString("role"),"user","user role")
                        val parts=user.getJSONArray("content");eq(parts.length(),if(withImage)2 else 1,"input parts")
                        eq(parts.getJSONObject(0).getString("type"),"input_text","input text type");prompt(parts.getJSONObject(0).getString("text"))
                        if(withImage) {
                            val imagePart=parts.getJSONObject(1)
                            eq(imagePart.getString("type"),"input_image","input image type")
                            eq(imagePart.getString("detail"),"high","original input high detail")
                            dataUrl(imagePart.getString("image_url"))
                        }
                    }
                    "anthropic" -> {
                        eq(body.getString("model"),"test-model","model");eq(body.getString("system"),SYSTEM,"system prompt")
                        expect(body.getInt("max_tokens")>0,"max_tokens supplied")
                        val user=body.getJSONArray("messages").getJSONObject(0);eq(user.getString("role"),"user","user role")
                        val parts=user.getJSONArray("content");eq(parts.length(),if(withImage)2 else 1,"content parts")
                        val text=(0 until parts.length()).map { parts.getJSONObject(it) }.single { it.optString("type")=="text" };prompt(text.getString("text"))
                        if(withImage) {
                            val image=(0 until parts.length()).map { parts.getJSONObject(it) }.single { it.optString("type")=="image" }.getJSONObject("source")
                            eq(image.getString("type"),"base64","image source");eq(image.getString("media_type"),"image/png","image MIME")
                            expect(Base64.getDecoder().decode(image.getString("data")).contentEquals(png),"Anthropic exact image bytes")
                        }
                    }
                    "gemini" -> {
                        eq(body.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text"),SYSTEM,"system prompt")
                        val user=body.getJSONArray("contents").getJSONObject(0);eq(user.getString("role"),"user","user role")
                        val parts=user.getJSONArray("parts");eq(parts.length(),if(withImage)2 else 1,"content parts");prompt(parts.getJSONObject(0).getString("text"))
                        if(withImage) {
                            val inline=parts.getJSONObject(1).getJSONObject("inlineData");eq(inline.getString("mimeType"),"image/png","Gemini input MIME")
                            expect(Base64.getDecoder().decode(inline.getString("data")).contentEquals(png),"Gemini exact image bytes")
                        }
                        expect(!body.optJSONObject("generationConfig").let { it?.has("responseModalities")==true },"text/vision request does not force edit modalities")
                    }
                }
            }
        }
    }
    val paths=listOf(
        Triple("openai_chat","/v1/","/v1/chat/completions"),
        Triple("openai_chat","/v1/chat/completions","/v1/chat/completions"),
        Triple("openai_responses","/gateway/","/gateway/responses"),
        Triple("openai_responses","/v1/chat/completions","/v1/responses"),
        Triple("anthropic","/v1/","/v1/messages"),
        Triple("anthropic","/v1/messages","/v1/messages"),
        Triple("anthropic","/gateway","/gateway/messages"),
        Triple("gemini","/v1beta","/v1beta/models/test-model:generateContent"),
        Triple("gemini","/v1beta/models","/v1beta/models/test-model:generateContent"),
        Triple("gemini","/v1beta/models/old:generateContent","/v1beta/models/test-model:generateContent"),
        Triple("gemini","/gateway","/gateway/models/test-model:generateContent")
    )
    for((protocol,base,expected) in paths) test("endpoint $protocol $base",filter) {
        LocalHttp { json(success(protocol)) }.use { server ->
            execute(config(server.url+base,protocol));eq(only(server).path,expected,"normalized endpoint")
        }
    }
    val multi=listOf(
        "openai_chat" to """{"choices":[{"message":{"content":[{"type":"text","text":"第一段"},{"type":"text","text":"第二段"}]}}]}""",
        "openai_responses" to """{"output":[{"type":"message","content":[{"type":"output_text","text":"第一段"}]},{"type":"message","content":[{"type":"output_text","text":"第二段"}]}]}""",
        "anthropic" to """{"content":[{"type":"thinking","thinking":"保留在服务端"},{"type":"text","text":"第一段"},{"type":"text","text":"第二段"}]}""",
        "gemini" to """{"candidates":[{"content":{"parts":[{"text":"第一段"},{"text":"第二段"}]}}]}"""
    )
    for((protocol,body) in multi) test("multi text $protocol",filter) {
        LocalHttp { json(body) }.use { server -> hasTexts(execute(config(server.url,protocol)).text);only(server) }
    }
    test("responses output_text convenience field",filter) {
        LocalHttp { json("""{"output_text":"便捷文本"}""") }.use { server -> eq(execute(config(server.url,"openai_responses")).text,"便捷文本","output_text") }
    }
    test("openai image edit multipart excludes response_format",filter) {
        LocalHttp { json("""{"data":[{"b64_json":"$b64"}]}""") }.use { server ->
            images(execute(config(server.url),input(true,true)))
            val request=only(server);eq(request.path,"/v1/images/edits","image edit endpoint")
            eq(request.header("Authorization"),"Bearer $SECRET","image edit auth")
            val type=request.header("Content-Type");expect(type.startsWith("multipart/form-data;"),"multipart content type")
            val body=request.bytes.toString(Charsets.ISO_8859_1)
            fun part(name:String):String = body.split("--"+type.substringAfter("boundary=").trim('"')).single { it.contains("name=\"$name\"") }.substringAfter("\r\n\r\n").removeSuffix("\r\n")
            eq(part("model"),"edit-model","multipart image model")
            prompt(part("prompt").toByteArray(Charsets.ISO_8859_1).toString(Charsets.UTF_8))
            expect(Regex("name=\\\"image\\\"; filename=\\\"[^\\\"]+\\.png\\\"").containsMatchIn(body),"multipart source image")
            expect(body.contains("Content-Type: image/png"),"multipart image MIME")
            expect(body.contains(png.toString(Charsets.ISO_8859_1)),"multipart exact image bytes")
            expect(!body.contains("response_format"),"unsupported response_format field omitted")
        }
    }
    test("gemini image edit responseModalities",filter) {
        LocalHttp { json("""{"candidates":[{"content":{"parts":[{"text":"已完成"},{"inlineData":{"mimeType":"image/png","data":"$b64"}}]}}]}""") }.use { server ->
            val result=execute(config(server.url).copy(imageProtocol="gemini"),input(true,true));images(result);eq(result.text,"已完成","image edit text")
            val request=only(server);eq(request.path,"/v1beta/models/edit-model:generateContent","Gemini image model endpoint");auth(request,"gemini")
            val body=request.json();val modes=body.getJSONObject("generationConfig").getJSONArray("responseModalities")
            val values=(0 until modes.length()).map { modes.getString(it).uppercase() }.toSet()
            expect(values.containsAll(listOf("TEXT","IMAGE")),"Gemini edit requests TEXT and IMAGE")
            val inline=body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(1).getJSONObject("inlineData")
            expect(Base64.getDecoder().decode(inline.getString("data")).contentEquals(png),"Gemini edit source image")
        }
    }
    test("openai root data array b64_json images",filter) {
        LocalHttp { json("""{"data":[{"b64_json":"$b64"},{"b64_json":"$b64"}]}""") }.use { server -> images(execute(config(server.url),input(true,true)),2);only(server) }
    }
    test("openai root data array image URL download no key",filter) {
        LocalHttp { Reply(png,contentType="image/png") }.use { imageServer ->
            LocalHttp { json("""{"data":[{"url":"${imageServer.url}/result.png"}]}""") }.use { server ->
                images(execute(config(server.url),input(true,true)));only(server)
                val request=only(imageServer);eq(request.method,"GET","image download method");eq(request.path,"/result.png","download path")
                for(header in listOf("Authorization","x-api-key","x-goog-api-key")) eq(request.header(header),"","image download omits $header")
            }
        }
    }
    for(key in listOf("inlineData","inline_data")) test("gemini $key returned base64 image",filter) {
        val mime=if(key=="inlineData") "mimeType" else "mime_type"
        LocalHttp { json("""{"candidates":[{"content":{"parts":[{"text":"图片说明"},{"$key":{"$mime":"image/png","data":"$b64"}}]}}]}""") }.use { server ->
            val result=execute(config(server.url,"gemini"));images(result);eq(result.text,"图片说明","Gemini image text");only(server)
        }
    }
    for((name,body) in listOf(
        "empty object" to "{}", "empty content" to """{"choices":[{"message":{"content":""}}]}""",
        "malformed JSON" to "not json", "error JSON on HTTP 200" to """{"error":{"message":"upstream $SECRET https://example.invalid/private"}}"""
    )) test("no result $name",filter) {
        LocalHttp { json(body) }.use { server -> failure(config(server.url));only(server) }
    }
    for(status in listOf(400,401,429,500,503)) test("HTTP $status redacted single request",filter) {
        LocalHttp { json("""{"error":{"message":"key=$SECRET at https://example.invalid/private?key=$SECRET"}}""",status) }.use { server ->
            val reason=failure(config(server.url));expect(reason.contains(status.toString()),"HTTP status retained: $reason");only(server)
        }
    }
    for(status in listOf(408,503)) test("HTTP $status Retry-After zero never retries",filter) {
        LocalHttp { json("""{"error":{"message":"temporary"}}""",status).copy(headers=mapOf("Retry-After" to "0")) }.use { server ->
            failure(config(server.url));only(server)
        }
    }
    test("timeout single request within configured deadline",filter) {
        LocalHttp { json(success("openai_chat")).copy(delayMs=2500) }.use { server ->
            val start=System.nanoTime();failure(config(server.url,timeout=1));val elapsed=(System.nanoTime()-start)/1_000_000
            expect(elapsed in 700..2300,"timeout elapsed $elapsed ms");only(server)
        }
    }
    test("disconnect single request without automatic retry",filter) {
        LocalHttp { Reply(disconnect=true) }.use { server -> failure(config(server.url));only(server) }
    }
    test("failureReason throwable sanitization",filter) {
        val cfg=config("https://example.invalid/v1?api_key=$SECRET")
        val reason=QuoteAiClient.failureReason(java.io.IOException("boom $SECRET https://example.invalid/path?api_key=$SECRET\nsecond line"),cfg)
        expect(reason.isNotBlank() && !reason.contains(SECRET) && !reason.contains("https://"),"throwable secret and URL redacted")
        expect(reason.length<=240,"bounded failure reason")
    }
    test("invalid local image rejected before HTTP",filter) {
        val invalid=File(root,"invalid.png").also { it.writeText("not a valid PNG") }
        LocalHttp { json(success("openai_chat")) }.use { server ->
            failure(config(server.url),input().copy(imageFile=invalid));eq(server.requests.size,0,"invalid image makes zero requests")
        }
    }
    test("truncated local image fails real full decode",filter) {
        // PNG signature and IHDR dimensions survive; incomplete IDAT fails actual ImageIO decode.
        val broken=File(root,"truncated.png").also { it.writeBytes(png.copyOf(40)) }
        LocalHttp { json(success("openai_chat")) }.use { server ->
            failure(config(server.url),input().copy(imageFile=broken));eq(server.requests.size,0,"truncated image makes zero requests")
        }
    }
    test("oversized local image rejected before HTTP",filter) {
        val max=QuoteAiClient.MAX_IMAGE_BYTES
        val large=File(root,"oversized.png");RandomAccessFile(large,"rw").use { it.write(png);it.setLength(max+1) }
        LocalHttp { json(success("openai_chat")) }.use { server ->
            failure(config(server.url),input().copy(imageFile=large));eq(server.requests.size,0,"oversized input makes zero requests")
        }
    }
    for(body in listOf("%%%","bm90LWFuLWltYWdl",Base64.getEncoder().encodeToString(png.copyOf(40)))) test("invalid returned image ${body.take(8)}",filter) {
        LocalHttp { json("""{"data":[{"b64_json":"$body"}]}""") }.use { server -> failure(config(server.url),input(true,true));only(server) }
    }
    test("oversized returned base64 image rejected",filter) {
        val large=png.copyOf((QuoteAiClient.MAX_IMAGE_BYTES+1).toInt())
        val encoded=Base64.getEncoder().encodeToString(large)
        LocalHttp { json("""{"data":[{"b64_json":"$encoded"}]}""") }.use { server -> failure(config(server.url),input(true,true));only(server) }
    }
    test("oversized downloaded image rejected",filter) {
        val large=png.copyOf((QuoteAiClient.MAX_IMAGE_BYTES+1).toInt())
        LocalHttp { Reply(large,contentType="image/png") }.use { imageServer ->
            LocalHttp { json("""{"data":[{"url":"${imageServer.url}/large.png"}]}""") }.use { server -> failure(config(server.url),input(true,true));only(server);only(imageServer) }
        }
    }
    test("chunked oversized response rejected",filter) {
        val body=" ".repeat((QuoteAiClient.MAX_RESPONSE_BYTES+1).toInt()).toByteArray()
        LocalHttp { Reply(body,chunked=true) }.use { server -> failure(config(server.url));only(server) }
    }
    test("image edit requires source before HTTP",filter) {
        LocalHttp { json(success("openai_chat")) }.use { server -> failure(config(server.url),input(false,true));eq(server.requests.size,0,"missing edit image makes zero requests") }
    }
    for(protocol in listOf("openai_images","gemini")) test("text-only edit result rejected $protocol",filter) {
        val body=if(protocol=="gemini") success("gemini") else success("openai_chat")
        LocalHttp { json(body) }.use { server -> failure(config(server.url).copy(imageProtocol=protocol),input(true,true));only(server) }
    }
    test("more than four images rejected with output cleanup",filter) {
        val data=JSONArray();repeat(5) { data.put(JSONObject().put("b64_json",b64)) }
        LocalHttp { json(JSONObject().put("data",data).toString()) }.use { server ->
            val dir=output();val cfg=config(server.url)
            val error=try { client.execute(cfg,input(true,true),dir);null } catch(e:Throwable) { e }
            expect(error!=null,"five images fail")
            expect(dir.listFiles().orEmpty().isEmpty(),"partial image files cleaned after failure");only(server)
        }
    }
    test("later invalid image cleans already generated image",filter) {
        LocalHttp { json("""{"data":[{"b64_json":"$b64"},{"b64_json":"aW52YWxpZA=="}]}""") }.use { server ->
            val dir=output();val error=runCatching { client.execute(config(server.url),input(true,true),dir) }.exceptionOrNull()
            expect(error!=null,"second invalid image fails")
            expect(dir.listFiles().orEmpty().isEmpty(),"first output image removed after later failure");only(server)
        }
    }
    test("responses image_generation_call output",filter) {
        LocalHttp { json("""{"output":[{"type":"image_generation_call","result":"$b64"}]}""") }.use { server -> images(execute(config(server.url,"openai_responses")));only(server) }
    }
    test("chat message image_url output data URI",filter) {
        LocalHttp { json("""{"choices":[{"message":{"content":"已生成","images":[{"type":"image_url","image_url":{"url":"data:image/png;base64,$b64"}}]}}]}""") }.use { server ->
            val result=execute(config(server.url));eq(result.text,"已生成","text accompanying chat image");images(result);only(server)
        }
    }
    test("downloaded image redirect has no provider key",filter) {
        LocalHttp { Reply(png,contentType="image/png") }.use { imageTarget ->
            LocalHttp { Reply(status=302,headers=mapOf("Location" to "${imageTarget.url}/final.png")) }.use { imageSource ->
                LocalHttp { json("""{"data":[{"url":"${imageSource.url}/redirect.png"}]}""") }.use { server ->
                    images(execute(config(server.url),input(true,true)));only(server)
                    for(imageServer in listOf(imageSource,imageTarget)) {
                        val request=only(imageServer)
                        for(header in listOf("Authorization","x-api-key","x-goog-api-key")) eq(request.header(header),"","download redirect omits $header")
                    }
                }
            }
        }
    }
    for(status in listOf("failed","incomplete","in_progress","queued","cancelled")) test("responses task status $status rejected",filter) {
        LocalHttp { json("""{"status":"$status","output_text":"partial"}""") }.use { server -> failure(config(server.url,"openai_responses"));only(server) }
    }
    for(protocol in listOf("openai_chat","anthropic","gemini")) test("cross-origin redirect protects $protocol API key",filter) {
        LocalHttp { json(success(protocol)) }.use { target ->
            LocalHttp { Reply(status=307,headers=mapOf("Location" to "${target.url}/redirected")) }.use { source ->
                runCatching { execute(config(source.url,protocol)) }
                only(source)
                expect(target.requests.size<=1,"redirect single hop")
                target.requests.forEach { request ->
                    for(header in listOf("Authorization","x-api-key","x-goog-api-key")) eq(request.header(header),"","cross-origin redirect omits $header")
                    expect(!request.path.contains(SECRET),"redirect URL omits key")
                }
            }
        }
    }
}
fun main(args:Array<String>) {
    ImageIO.setUseCache(false)
    root=File(args[0]).also { it.mkdirs() };val filter=args.getOrNull(1).orEmpty();verbose=args.getOrNull(2)=="verbose"
    val image=BufferedImage(3,2,BufferedImage.TYPE_INT_RGB)
    image.setRGB(0,0,0x123456);image.setRGB(2,1,0xabcdef)
    png=ByteArrayOutputStream().also { ImageIO.write(image,"png",it) }.toByteArray();image.flush()
    b64=Base64.getEncoder().encodeToString(png);sourceImage=File(root,"input.png").also { it.writeBytes(png) }
    runCases(filter)
    runV2Cases(filter)
    runEmojiCases(filter)
    expect(cases>0,"case filter matched tests")
    println("RESULT quote AI production client: $cases cases, $checks assertions, ${FAILURES.size} failures")
    if(FAILURES.isNotEmpty()) throw AssertionError(FAILURES.joinToString("\n"))
}
''',
}


def toolchain() -> tuple[str, Path, list[Path]]:
    ancestors = [ROOT, *ROOT.parents]
    toolchains = [path / ".toolchain" for path in ancestors if (path / ".toolchain").is_dir()]
    java = os.environ.get("JAVA")
    if not java and os.environ.get("JAVA_HOME"):
        java = str(Path(os.environ["JAVA_HOME"]) / "bin" / ("java.exe" if os.name == "nt" else "java"))
    if not java:
        java = next((str(p) for base in toolchains for p in base.glob("jdk*/bin/java.exe")), None)
    java = java or shutil.which("java")
    candidates = [Path(os.environ["KOTLIN_LIB_DIR"])] if os.environ.get("KOTLIN_LIB_DIR") else []
    candidates.extend(p.parent for base in toolchains for p in base.glob("gradle-home/wrapper/dists/gradle/*/gradle-*/lib/kotlin-compiler-embeddable-*.jar"))
    candidates.append(Path("/tmp/pl-kotlin-libs"))
    libraries = next((p for p in candidates if list(p.glob("kotlin-stdlib-[0-9]*.jar"))), None)
    if not java or not libraries:
        raise RuntimeError("Set JAVA (or JAVA_HOME) and KOTLIN_LIB_DIR to the JDK/Kotlin compiler")
    deps = [next(libraries.glob("kotlin-stdlib-[0-9]*.jar"))]
    for env, group, artifact in (("OKHTTP_JAR", "com.squareup.okhttp3", "okhttp"), ("OKIO_JAR", "com.squareup.okio", "okio-jvm")):
        matches = [Path(os.environ[env])] if os.environ.get(env) else [p for base in toolchains for p in (base / "gradle-home/caches/modules-2/files-2.1" / group / artifact).glob("*/*/*.jar")]
        if not matches:
            raise RuntimeError(f"Set {env} to the real {artifact} JAR")
        deps.append(sorted(matches)[-1])
    annotations = next(libraries.glob("annotations-[0-9]*.jar"), None)
    if annotations:
        deps.append(annotations)
    return java, libraries, deps


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--case", default="", help="Only run case names containing this text")
    parser.add_argument("--verbose", action="store_true", help="Print five stack frames on each failed case")
    parser.add_argument("--temp-root", type=Path, help="Temporary compilation directory (Windows: short workspace ancestor; elsewhere: system temp)")
    args = parser.parse_args()
    java, libraries, dependencies = toolchain()
    # Windows JVM file writes to the system temp may be restricted; the short
    # workspace ancestor also keeps generated class paths below MAX_PATH.
    temporary_root = args.temp_root or os.environ.get("HCHAT_TEST_TMP") or (ROOT.parent if os.name == "nt" else None)
    with tempfile.TemporaryDirectory(prefix="quote-ai-client-", dir=temporary_root) as temporary:
        temp = Path(temporary)
        json_jar = Path(os.environ["JSON_JAR"]) if os.environ.get("JSON_JAR") else temp / "json-20240303.jar"
        if not json_jar.is_file():
            urllib.request.urlretrieve(JSON_URL, json_jar)
        dependencies.append(json_jar)
        fixtures = []
        for name, text in FIXTURES.items():
            path = temp / name
            path.write_text(text, encoding="utf-8")
            fixtures.append(path)
        fixtures.append(ROOT / "scripts/quote_ai_client_v2_fixture.kt")
        fixtures.append(ROOT / "scripts/quote_ai_emoji_client_fixture.kt")
        sources = [SOURCE / "QuoteAiClient.kt", SOURCE / "QuoteAiModels.kt"]
        before = {p: hashlib.sha256(p.read_bytes()).hexdigest() for p in sources}
        print("Compiling production QuoteAiClient.kt and QuoteAiModels.kt with real OkHttp/okio/org.json", flush=True)
        # The JVM compiler classpath stays short on Windows by using lib/*.
        # Compiler arguments use a response file so source/dependency paths cannot
        # exceed the Windows CreateProcess command-line limit.
        compiler_args = ["-no-stdlib", "-no-reflect", "-nowarn", "-jvm-target", "17", "-classpath", os.pathsep.join(map(str, dependencies)), "-d", str(temp / "classes"), *map(str, sources + fixtures)]
        argfile = temp / "compiler.args"
        argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"' for arg in compiler_args), encoding="utf-8")
        subprocess.run([java, "-cp", str(libraries / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True)
        print("Running real production client against loopback HTTP services", flush=True)
        subprocess.run([java, "-Xmx768m", "-Djava.awt.headless=true", "-Djava.io.tmpdir=" + str(temp), "-cp", os.pathsep.join([str(temp / "classes"), *map(str, dependencies)]), "t.mma.hooks.items.quoteai.QuoteAiClientRegressionKt", str(temp / "run"), args.case, "verbose" if args.verbose else ""], check=True)
        after = {p: hashlib.sha256(p.read_bytes()).hexdigest() for p in sources}
        if before != after:
            raise RuntimeError("Production sources changed during the test; rerun against a stable client revision")
        print("PASS production sources remained unchanged during compilation/regression", flush=True)


if __name__ == "__main__":
    main()
