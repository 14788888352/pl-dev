"""Offline production panel-data SDK compile + executable JVM lifecycle/HTTP/parser tests.

No Gradle, live account, APK or network endpoint is touched. Android API 36 and the
repository's actual OkHttp 4.12 dependency type-check all production data sources.
The JVM uses named Android/API fixtures; weather normalization is extracted verbatim
from HomeWeather and JSONObject is bridged to the existing fastjson dependency.

CI may supply OKHTTP_JAR, OKIO_JAR and FASTJSON_JAR as explicit existing jar files;
JAVA_HOME, KOTLIN_LIB_DIR, ANDROID_JAR and HCHAT_TEST_TMP select the remaining tools.
The script never downloads dependencies or requires a populated Gradle cache.
"""
from __future__ import annotations

import os
from pathlib import Path
import shutil
import subprocess
import tempfile
from zipfile import BadZipFile, ZipFile


ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / "app/src/main/java/t/mma/hooks/items/homesidepanel/panel/data"
TOOLS = ROOT.parent / ".toolchain"
LIBS = Path(os.environ.get("KOTLIN_LIB_DIR", TOOLS / "folded-kotlin"))
ANDROID = Path(os.environ.get("ANDROID_JAR", TOOLS / "android-sdk/platforms/android-36/android.jar"))
CACHE = TOOLS / "gradle-home/caches/modules-2/files-2.1"


def dependency(group: str, artifact: str, environment: str, entry: str) -> Path:
    """Explicit CI paths take precedence; local prepared caches remain an offline fallback."""
    configured = os.environ.get(environment)
    candidates = [Path(configured).expanduser()] if configured else sorted(
        (CACHE / group / artifact).glob(f"*/*/{artifact}-*.jar"))
    if not candidates or not candidates[0].is_file():
        raise RuntimeError(f"Set {environment} to an existing {group}:{artifact} jar")
    path = candidates[0].resolve()
    try:
        with ZipFile(path) as archive:
            if entry not in archive.namelist():
                raise RuntimeError(f"{environment} is not the required {artifact} jar: {path}")
    except BadZipFile as error:
        raise RuntimeError(f"{environment} is not a readable jar archive: {path}") from error
    return path


def java_executable() -> str:
    configured = os.environ.get("JAVA") or os.environ.get("JAVA_BIN")
    if configured:
        return configured
    java_home = os.environ.get("JAVA_HOME")
    homes = [Path(java_home)] if java_home else sorted(TOOLS.glob("jdk-*"))
    for home in homes:
        for name in ("java.exe", "java") if os.name == "nt" else ("java", "java.exe"):
            candidate = home / "bin" / name
            if candidate.is_file():
                return str(candidate)
    return shutil.which("java") or "java"


SDK_STUBS = {
    "Apis.kt": """package t.mma.hooks.api.core
object WeChatApis {
 fun account(): t.mma.hooks.api.contact.WeChatAccountApi? = TODO()
 fun contacts(): Contacts? = TODO()
}
class Contacts { fun getContact(id:String): Contact? = TODO() }
class Contact(val avatarUrl:String)
""",
    "Database.kt": """package t.mma.hooks.api.runtime
class WeChatDatabaseApi { val isAvailable:Boolean = false
 fun queryFirstString(sql:String,args:Array<String>,field:String):String = ""
}
""",
    "Reflect.kt": """package t.mma.utils
object KavaReflector {
 @JvmStatic fun invokeStaticMethod(owner:Class<*>, name:String, vararg args:Any?):Any? = null
 @JvmStatic fun loadClass(name:String, loader:ClassLoader):Class<*> = TODO()
 @JvmStatic fun invokeMethod(owner:Any,name:String,vararg args:Any?):Any? = null
}
""",
    "Weather.kt": """package t.mma.hooks.items.homeextension
internal object HomeWeather {
 data class City(val name:String,val latitude:Double,val longitude:Double)
 fun normalizeBackup(data:org.json.JSONObject):org.json.JSONObject = data
}
""",
    "Routes.kt": """package t.mma.hooks.items.homesidepanel
internal object HomeSidePanelPageLauncher {
 fun openShortcut(activity:android.app.Activity, shortcut:HomeSidePanelSettings.Shortcut):Boolean = false
}
object HomeSidePanelSettings { enum class Shortcut { WALLET, PAY } }
""",
    "Log.kt": """package t.mma.utils
object HLog { fun e(message:String,error:Throwable) {} }
""",
}


RUNTIME_STUBS = {
    "Context.kt": """package android.content
open class Context { val applicationContext:Context get() = this }
interface SharedPreferences { fun getString(key:String,default:String?):String? }
""",
    "Activity.kt": """package android.app
class Activity:android.content.Context()
""",
    "Os.kt": """package android.os
object SystemClock { @JvmStatic fun elapsedRealtime():Long = System.nanoTime()/1_000_000 }
class Looper { companion object { @JvmStatic fun getMainLooper() = Looper() } }
class Handler(looper:Looper) {
 fun post(action:Runnable):Boolean { queue.add(action); return true }
 companion object {
  private val queue = java.util.concurrent.LinkedBlockingQueue<Runnable>()
  fun drain() { while(true) (queue.poll() ?: return).run() }
 }
}
""",
    "Apis.kt": """package t.mma.hooks.api.core
object WeChatApis {
 @Volatile var id:String = "wxid_real"
 fun account(): Account? = Account()
 fun contacts(): Contacts? = Contacts()
}
class Account {
 fun selfWxId() = WeChatApis.id
 fun selfName() = "真实昵称"
 fun signature() = "真实签名"
 fun province() = "北京"
 fun city() = "海淀"
}
class Contacts { fun getContact(id:String):Contact? = Contact("https://wx.qlogo.cn/real") }
class Contact(val avatarUrl:String)
""",
    "Routes.kt": """package t.mma.hooks.items.homesidepanel
internal object HomeSidePanelPageLauncher {
 var last:HomeSidePanelSettings.Shortcut? = null
 fun openShortcut(activity:android.app.Activity, shortcut:HomeSidePanelSettings.Shortcut):Boolean { last=shortcut; return true }
}
object HomeSidePanelSettings { enum class Shortcut { WALLET, PAY } }
""",
    "Log.kt": SDK_STUBS["Log.kt"],
    "Json.kt": """package org.json
class JSONObject(val map:MutableMap<String,Any?> = linkedMapOf()) {
 constructor(source:String):this(com.alibaba.fastjson2.JSON.parseObject(source))
 fun getJSONObject(key:String) = JSONObject(map[key] as MutableMap<String,Any?>)
 fun optJSONObject(key:String):JSONObject? = (map[key] as? MutableMap<String,Any?>)?.let(::JSONObject)
 fun getJSONArray(key:String) = JSONArray(map[key] as MutableList<Any?>)
 fun optJSONArray(key:String):JSONArray? = (map[key] as? MutableList<Any?>)?.let(::JSONArray)
 fun getString(key:String):String = checkNotNull(map[key]) as String
 fun getDouble(key:String):Double = (checkNotNull(map[key]) as Number).toDouble()
 fun getInt(key:String):Int = getDouble(key).toInt()
 fun optString(key:String, fallback:String=""):String = map[key]?.toString() ?: fallback
 fun optInt(key:String, fallback:Int=0):Int = (map[key] as? Number)?.toInt() ?: fallback
 fun has(key:String):Boolean = map.containsKey(key)
 fun isNull(key:String):Boolean = map[key] == null
 fun put(key:String,value:Any?):JSONObject { map[key]=when(value) { is JSONObject->value.map; is JSONArray->value.list; else->value }; return this }
}
class JSONArray(val list:MutableList<Any?> = mutableListOf()) {
 fun length() = list.size
 fun getJSONObject(index:Int) = JSONObject(list[index] as MutableMap<String,Any?>)
 fun getString(index:Int) = list[index] as String
 fun getInt(index:Int) = (list[index] as Number).toInt()
 fun getDouble(index:Int) = (list[index] as Number).toDouble()
 fun put(value:Any?):JSONArray { list.add(when(value) { is JSONObject->value.map; else->value }); return this }
}
""",
}


TEST = r'''package t.mma.hooks.items.homesidepanel.panel.data
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.Protocol
import okhttp3.ResponseBody
import okio.Buffer

private fun await(latch:CountDownLatch, label:String) { check(latch.await(3,TimeUnit.SECONDS)) { label } }
private fun rejected(label:String, action:()->Unit) { check(runCatching(action).isFailure) { label } }
private class Dispatch {
 val events = LinkedBlockingQueue<Runnable>()
 fun until(done:()->Boolean) {
  val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3)
  while(!done()) { check(System.nanoTime()<deadline) { "Callback deadline" }; events.poll(50,TimeUnit.MILLISECONDS)?.run() }
 }
 fun drain() { while(true) (events.poll() ?: return).run() }
}
private fun lifecycle() {
 val dispatch=Dispatch();val errors=mutableListOf<Throwable>()
 val owner=PanelDataRequests({dispatch.events.add(it);Unit},{errors.add(it)},5000)
 val before=Thread.getAllStackTraces().keys.count { it.name.startsWith("Hchat-Panel") }
 check(before==0) { "Construction started worker" }
 val started=CountDownLatch(1);val stopped=CountDownLatch(1);val block=CountDownLatch(1)
 val states=mutableListOf<PanelDataState<Int>>()
 val handle=owner.request<Int>({states.add(it)}) { scope->scope.onCancel { stopped.countDown() };started.countDown();block.await();1 }
 await(started,"Worker start");handle.cancel();await(stopped,"Cancel did not stop transport")
 dispatch.drain();check(states.isEmpty()) { "Cancelled queued callback leaked" }
 var done=false
 owner.request<Int>({if(it is PanelDataState.Ready) {check(it.value==7);done=true}}) {7}
 dispatch.until {done};owner.cancelAll()
 var after=false
 owner.request<Int>({if(it is PanelDataState.Ready) after=true}) {8}
 dispatch.until {after};owner.close()
 val ran=AtomicInteger()
 owner.request<Int>({error("Closed owner callback")}) {ran.incrementAndGet()}
 check(ran.get()==0)
 val late=PanelDataRequests.Scope();late.stop();var lateClosed=false;late.onCancel {lateClosed=true};check(lateClosed)
 check(errors.isEmpty())
 println("PASS owner inert construction, running/queued cancellation, reopen, close, late resource release")
}
private fun deadlineAndBody() {
 val dispatch=Dispatch();val owner=PanelDataRequests({dispatch.events.add(it);Unit},{},80)
 val start=CountDownLatch(1);val cancelled=CountDownLatch(1);val end=CountDownLatch(1)
 val states=mutableListOf<PanelDataState<Int>>()
 owner.request<Int>({states.add(it)}) {scope->scope.onCancel {cancelled.countDown()};start.countDown();end.await();4}
 await(start,"Deadline request start")
 dispatch.until {states.any {it is PanelDataState.Unavailable}}
 await(cancelled,"Deadline failed to cancel transport")
 check(states.count {it is PanelDataState.Unavailable}==1 && states.none {it is PanelDataState.Ready})
 owner.close()
 val input=ByteArrayInputStream(ByteArray(32))
 check(PanelDataHttp.readBounded(input,32,PanelDataRequests.Scope()).size==32)
 rejected("Oversize body accepted") {PanelDataHttp.readBounded(ByteArrayInputStream(ByteArray(33)),32,PanelDataRequests.Scope())}
 val out=ByteArrayOutputStream();GZIPOutputStream(out).use {it.write(ByteArray(4096))}
 rejected("Decoded gzip exceeds body cap") { GZIPInputStream(ByteArrayInputStream(out.toByteArray())).use {PanelDataHttp.readBounded(it,64,PanelDataRequests.Scope())} }
 val scope=PanelDataRequests.Scope()
 val slow=object:InputStream() {var count=0;override fun read():Int {scope.stop();return 1}; override fun read(buffer:ByteArray):Int {scope.stop();return 1}}
 rejected("Body reader ignored cancellation") {PanelDataHttp.readBounded(slow,32,scope)}
 check(PanelDataHttp.isAllowed("https://api.open-meteo.com/v1/forecast"))
 listOf("http://api.open-meteo.com/","https://api.open-meteo.com.evil.test/","https://u@api.open-meteo.com/","https://127.0.0.1/","https://v1.hitokoto.cn:8443/","https://v1.hitokoto.cn/#x").forEach {check(!PanelDataHttp.isAllowed(it))}
 println("PASS total deadline cancels, exact/oversize/decompressed body limits, HTTPS host allowlist")
}
private fun coalescing() {
 val dispatch=Dispatch();val owner=PanelDataRequests({dispatch.events.add(it);Unit},{},5000);val pool=PanelDataRequestPool<Int>(owner)
 val started=CountDownLatch(1);val blocked=CountDownLatch(1);val cancelled=CountDownLatch(1);val calls=AtomicInteger()
 val first=mutableListOf<PanelDataState<Int>>();val second=mutableListOf<PanelDataState<Int>>()
 val a=pool.request("same",{first.add(it)}) {scope->calls.incrementAndGet();scope.onCancel {cancelled.countDown()};started.countDown();blocked.await();10}
 await(started,"Pool start")
 pool.request("same",{second.add(it)}) {error("Duplicated same-key request")}
 a.cancel();check(cancelled.count==1L);blocked.countDown()
 dispatch.until {second.any {it is PanelDataState.Ready}}
 check(first.isEmpty() && calls.get()==1)
 val start2=CountDownLatch(1);val stop2=CountDownLatch(1);val block2=CountDownLatch(1)
 val c=pool.request("last",{error("Released subscriber callback")}) {scope->scope.onCancel {stop2.countDown()};start2.countDown();block2.await();3}
 await(start2,"Last subscriber start");c.cancel();await(stop2,"Last subscriber cancellation")
 dispatch.drain()
 var delivery=0
 pool.request("throwing",{if(it is PanelDataState.Ready) throw IllegalArgumentException("subscriber")}) {20}
 pool.request("throwing",{if(it is PanelDataState.Ready) delivery++}) {error("Second shared work")}
 dispatch.until {delivery==1}
 pool.close();owner.close()
 println("PASS keyed single flight, partial/last subscriber cancellation, callback exception isolation")
}
private fun transport() {
 val dispatch=Dispatch();val owner=PanelDataRequests({dispatch.events.add(it);Unit},{},5000)
 val started=CountDownLatch(1);val cancelObserved=CountDownLatch(1);val bodyClosed=CountDownLatch(1)
 val client=OkHttpClient.Builder().addInterceptor {chain->
  started.countDown()
  val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3)
  while(!chain.call().isCanceled()) {check(System.nanoTime()<deadline);Thread.yield()}
  cancelObserved.countDown()
  throw java.io.IOException("Cancelled")
 }.build()
 val http=PanelDataHttp {client}
 val request=owner.request<String>({error("Cancelled HTTP callback")}) {http.get("https://api.open-meteo.com/test",it)}
 await(started,"Actual OkHttp request did not start");request.cancel();await(cancelObserved,"Actual OkHttp Call.cancel not observed")
 dispatch.drain();http.close();owner.close()
 val oversized=OkHttpClient.Builder().addInterceptor {chain->
  val source=Buffer().write(ByteArray(40))
  val body=object:ResponseBody() {
   override fun contentType():okhttp3.MediaType? = null
   override fun contentLength():Long = -1
   override fun source():okio.BufferedSource = source
   override fun close() {bodyClosed.countDown();super.close()}
  }
  Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
 }.build()
 val bounded=PanelDataHttp {oversized}
 rejected("Transport accepted chunked oversize response") {bounded.get("https://v1.hitokoto.cn/",PanelDataRequests.Scope(),32)}
 await(bodyClosed,"Rejected body was not closed");bounded.close()
 rejected("Closed transport accepted request") {bounded.get("https://v1.hitokoto.cn/",PanelDataRequests.Scope(),32)}
 println("PASS actual OkHttp Call cancellation, chunked body limit, rejected body close, transport close")
}
private val weatherPayload="""{"current_units":{"temperature_2m":"°C","apparent_temperature":"°C","relative_humidity_2m":"%","wind_speed_10m":"km/h"},"daily_units":{"temperature_2m_max":"°C","temperature_2m_min":"°C"},"current":{"temperature_2m":23.4,"apparent_temperature":24.2,"relative_humidity_2m":65,"weather_code":0,"wind_speed_10m":8.5,"is_day":1},"daily":{"time":["2026-12-21"],"temperature_2m_max":[26.0],"temperature_2m_min":[18.0],"weather_code":[0]}}"""
private fun payloads() {
 val city=PanelWeatherCity("北京",39.9,116.4);check(city.isValid())
 check(city==PanelWeatherCity.from(city.toHomeWeatherCity()))
 check(!city.copy(latitude=Double.NaN).isValid())
 val weather=PanelDataParsers.weather(city,weatherPayload,123)
 check(weather.temperature==23 && weather.weatherCode==100 && weather.condition=="晴" && weather.fetchedAt==123L)
 rejected("Bad humidity accepted") {PanelDataParsers.weather(city,weatherPayload.replace(":65,",":165,"))}
 rejected("Missing/bad units accepted") {PanelDataParsers.weather(city,weatherPayload.replace("km/h","mph"))}
 rejected("Inverted range accepted") {PanelDataParsers.weather(city,weatherPayload.replace("[26.0]","[10.0]"))}
 val cities=PanelDataParsers.cities("""{"results":[{"name":"北京","latitude":39.9,"longitude":116.4},{"name":"北京","latitude":39.9,"longitude":116.4},{"name":"错误","latitude":100,"longitude":0}]}""")
 check(cities.size==1 && cities.first().name=="北京")
 check(PanelDataParsers.cities("{}").isEmpty())
 val config=PanelHitokotoSettings(setOf("c","a"),1,40)
 val quote=PanelDataParsers.hitokoto("""{"uuid":"real-id","hitokoto":"真实一言","type":"a","from":"真实出处","from_who":"作者"}""",config,456)
 check(quote.author=="作者" && quote.text=="真实一言" && quote.fetchedAt==456L)
 rejected("Empty quote accepted") {PanelDataParsers.hitokoto("""{"uuid":"id","hitokoto":""}""",config)}
 rejected("Missing UUID accepted") {PanelDataParsers.hitokoto("""{"hitokoto":"text"}""",config)}
 check(PanelHitokotoSettings(emptySet()).validationMessage()!=null)
 check(PanelHitokotoSettings(minLength=4,maxLength=2).validationMessage()!=null)
 check(PanelHitokotoSettings(minLength=-1).validationMessage()!=null)
 check(PanelHitokotoSettings(maxLength=1001).validationMessage()!=null)
 check(config.requestKey()==config.copy(showAuthor=false,showSource=false).requestKey())
 check(PanelDataParsers.hitokotoUrl(config).contains("&c=a&c=c&min_length=1&max_length=40"))
 check(PanelDataParsers.citiesUrl("北京 &x").contains("%E5%8C%97%E4%BA%AC+%26x"))
 println("PASS real-payload normalization, units/ranges, city validation/dedup, hitokoto filters/metadata")
}
private fun adapter() {
 val adapter=HomeSidePanelDataAdapter(android.content.Context())
 val wallet=mutableListOf<PanelDataState<PanelWalletSnapshot>>()
 adapter.loadWallet {wallet.add(it)}
 val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3)
 while(wallet.none {it is PanelDataState.Unavailable}) {check(System.nanoTime()<deadline);android.os.Handler.drain();Thread.yield()}
 check(wallet.none {it is PanelDataState.Ready})
 check(PanelWalletSnapshot::class.java.declaredFields.none {it.name.contains("balance",true)})
 val profile=mutableListOf<PanelDataState<PanelProfileSnapshot>>()
 adapter.loadProfile {profile.add(it)}
 while(profile.none {it is PanelDataState.Ready}) {check(System.nanoTime()<deadline);android.os.Handler.drain();Thread.yield()}
 val ready=(profile.last() as PanelDataState.Ready).value
 check(ready.wxId=="wxid_real" && ready.nickname=="真实昵称" && ready.signature=="真实签名")
 check(adapter.openWallet(android.app.Activity()))
 check(t.mma.hooks.items.homesidepanel.HomeSidePanelPageLauncher.last==t.mma.hooks.items.homesidepanel.HomeSidePanelSettings.Shortcut.WALLET)
 check(adapter.openPaymentCode(android.app.Activity()))
 check(t.mma.hooks.items.homesidepanel.HomeSidePanelPageLauncher.last==t.mma.hooks.items.homesidepanel.HomeSidePanelSettings.Shortcut.PAY)
 val prefs=object:android.content.SharedPreferences {override fun getString(key:String,default:String?)=mapOf("weather_city" to "北京","weather_lat" to "39.9","weather_lon" to "116.4")[key]?:default}
 check(adapter.selectedWeatherCity(prefs)==PanelWeatherCity("北京",39.9,116.4))
 var callback=false;adapter.loadWallet {callback=true};adapter.cancelAll();android.os.Handler.drain();check(!callback)
 adapter.close();adapter.loadWallet {error("Closed adapter callback")};android.os.Handler.drain()
 println("PASS adapter real account fixture, wallet Unavailable without balance, official routes, preferences reuse, close")
}
fun main() {lifecycle();deadlineAndBody();coalescing();transport();payloads();adapter()}
'''


def main() -> None:
    java = java_executable()
    stdlib = next(LIBS.glob("kotlin-stdlib-[0-9]*.jar"))
    okhttp = dependency("com.squareup.okhttp3", "okhttp", "OKHTTP_JAR", "okhttp3/OkHttpClient.class")
    okio = dependency("com.squareup.okio", "okio-jvm", "OKIO_JAR", "okio/Buffer.class")
    fastjson = dependency("com.alibaba.fastjson2", "fastjson2", "FASTJSON_JAR", "com/alibaba/fastjson2/JSON.class")
    sources = sorted(BASE.glob("*.kt"))
    assert len(sources) == 5
    source_text = "\n".join(path.read_text(encoding="utf-8") for path in sources)
    assert "HomeWeather.normalizeBackup(raw)" in source_text
    assert "WeChatApis.account()" in source_text
    assert "HchatStorage" not in source_text and "putString(" not in source_text
    assert "callTimeout(10" in source_text and "followRedirects(false)" in source_text
    with tempfile.TemporaryDirectory(prefix="panel-data-", dir=os.environ.get("HCHAT_TEST_TMP")) as temp:
        work = Path(temp)
        compiler = [java, "-Dfile.encoding=UTF-8", "-Xmx384m", "-cp", str(LIBS / "*"),
                    "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-nowarn", "-jvm-target", "17"]
        sdk = work / "sdk"
        sdk.mkdir()
        (sdk / "classes").mkdir()
        for name, content in SDK_STUBS.items():
            (sdk / name).write_text(content, encoding="utf-8")
        sdk_cp = os.pathsep.join(map(str, [stdlib, ANDROID, okhttp, okio]))
        sdk_sources = [*sources, *sdk.glob("*.kt"), ROOT / "app/src/main/java/t/mma/hooks/api/contact/WeChatAccountApi.java"]
        subprocess.run([*compiler, "-classpath", sdk_cp, "-d", str(sdk / "classes"), *map(str, sdk_sources)], check=True, timeout=90)
        print("PASS all five production data sources compile against real Android API 36 + OkHttp 4.12 + account API source")
        runtime = work / "runtime"
        runtime.mkdir()
        for name, content in RUNTIME_STUBS.items():
            (runtime / name).write_text(content, encoding="utf-8")
        weather = (ROOT / "app/src/main/java/t/mma/hooks/items/homeextension/HomeWeather.kt").read_text(encoding="utf-8")
        normalize = weather[weather.index("    internal fun normalizeBackup("):weather.index("    fun search(")]
        (runtime / "Weather.kt").write_text("package t.mma.hooks.items.homeextension\nimport org.json.JSONObject\ninternal object HomeWeather {\ndata class City(val name:String,val latitude:Double,val longitude:Double)\n" + normalize + "\n}\n", encoding="utf-8")
        (runtime / "Test.kt").write_text(TEST, encoding="utf-8")
        runtime_cp = os.pathsep.join(map(str, [stdlib, okhttp, okio, fastjson]))
        output = runtime / "test.jar"
        subprocess.run([*compiler, "-classpath", runtime_cp, "-d", str(output), *map(str, sources), *map(str, runtime.glob("*.kt"))], check=True, timeout=90)
        subprocess.run([java, "-Dfile.encoding=UTF-8", "-cp", str(output) + os.pathsep + runtime_cp,
                        "t.mma.hooks.items.homesidepanel.panel.data.TestKt"], check=True, timeout=30)


if __name__ == "__main__":
    main()
