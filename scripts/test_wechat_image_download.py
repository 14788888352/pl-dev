"""Compile and execute the production native image service and its real Java API.

Uses the real KavaReflector/KavaRef, WeChatMessage model and HLog. Only the host
DexKit result/cache, message database, request queue and Xposed hooks are fixtures.
Kotlin and Java are compiled together, then javac emits the unchanged ImageApi;
this checks the internal Kotlin service's actual Java-visible constructor/methods.
No Gradle, APK, WeChat process or model/image upload is involved.
"""
from __future__ import annotations
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import urllib.request
from test_quote_ai_sdk import compiler_tools, sdk_path

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / "app/src/main/java/t/mma"
SOURCES = [BASE / p for p in (
    "hooks/api/media/WeChatImageDownloadApi.kt", "hooks/api/media/WeChatImageApi.java",
    "utils/KavaReflector.kt", "utils/HLog.java", "hooks/api/model/WeChatMessage.kt",
    "hooks/api/model/WeChatMessageTypes.kt",
)] + sorted((BASE / "compat/kavaref").rglob("*.kt"))
FIXTURE = ROOT / "scripts/wechat_image_download_fixture.kt"
STUBS = {
"TextUtils.java": '''package android.text;
public class TextUtils {public static boolean isEmpty(CharSequence s){return s==null || s.length()==0;}}
''',
"FeatureContext.kt": '''package t.mma.hooks.core
import java.lang.reflect.Constructor
import org.luckypray.dexkit.query.FindMethod
class Host {var runtime="runtime-a"}
class FeatureContext(val host:Host=Host(),val manager:Manager=Manager()) {
 fun hostContext()=host
 fun hostClassLoader()=javaClass.classLoader
 fun dexKitManager()=manager
}
class Manager {var searches=0;var constructors:List<Constructor<*>> = emptyList();var error:Throwable?=null
 fun <T> withCurrentBridge(action:(Bridge)->T):T {searches++;error?.let{throw it};return action(Bridge(this))}
}
class Bridge(private val manager:Manager) {
 fun findMethod(query:FindMethod):List<Resolved> {check(query.matcher!!.strings==listOf("MicroMsg.NetSceneGetMsgImg"));return manager.constructors.map(::Resolved)}
}
class Resolved(private val constructor:Constructor<*>) {val isConstructor=true;fun getConstructorInstance(loader:ClassLoader)=constructor}
''',
"FindMethod.kt": '''package org.luckypray.dexkit.query
import org.luckypray.dexkit.query.matchers.MethodMatcher
class FindMethod {var matcher:MethodMatcher?=null;fun matcher(value:MethodMatcher){matcher=value}}
''',
"MethodMatcher.kt": '''package org.luckypray.dexkit.query.matchers
class MethodMatcher {var strings=emptyList<String>();fun usingEqStrings(vararg values:String){strings=values.toList()}}
''',
"DexMethodCache.kt": '''package t.mma.dexkit
import java.lang.reflect.Constructor
import t.mma.hooks.core.Host
object DexMethodCache {
 var cached:Constructor<*>?=null;var cachedRuntime="runtime-a";var loads=0;var saves=0
 fun prefs(host:Host,name:String):String {check(name=="Hchat_native_image_download_v1");return name}
 fun runtimeKey(host:Host,loader:ClassLoader)=host.runtime
 fun loadConstructor(prefs:String,runtime:String,loader:ClassLoader,name:String):Constructor<*>? {loads++;return cached.takeIf{cachedRuntime==runtime}}
 fun saveConstructor(prefs:String,runtime:String,name:String,value:Constructor<*>) {cached=value;cachedRuntime=runtime;saves++}
 fun reset(){cached=null;cachedRuntime="runtime-a";loads=0;saves=0}
}
''',
"WeChatApis.kt": '''package t.mma.hooks.api.core
import java.io.Closeable
object WeChatApis {
 var db:Database?=Database();val queue=Network()
 @JvmStatic fun database()=db
 @JvmStatic fun network()=queue
 @JvmStatic fun account():Account?=null
 @JvmStatic fun version():Version?=null
 fun reset(){db=Database();queue.requests.clear();queue.accepted=true;queue.error=null}
}
class Account {fun selfWxId()=""}
class Version {fun versionName()="8.0.78";fun versionCode()=3180L}
class Network {val requests=mutableListOf<Any>();var accepted=true;var error:Throwable?=null
 fun sendRequest(scene:Any):Boolean {error?.let{throw it};requests+=scene;return accepted}
}
class Database {
  val images=mutableMapOf<String,LongArray>();val parents=mutableMapOf<String,LongArray>()
  val parentIdentities=mutableMapOf<String,LongArray>()
  val sent=mutableMapOf<List<String>,Map<String,Any?>>()
  val sentParents=mutableMapOf<String,Map<String,Any?>>()
  val queries=mutableListOf<Pair<String,List<String>>>();var closed=0;var error:Throwable?=null
  fun rawQuery(sql:String,args:Array<String>):Cursor? {error?.let{throw it};queries+=sql to args.toList()
   val row=when(sql){
    "SELECT id, reserved1, offset, totalLen FROM ImgInfo2 WHERE msgSvrId=?"->images[args.single()]
    "SELECT offset, totalLen FROM ImgInfo2 WHERE id=?"->parents[args.single()]
    "SELECT id, msgSvrId, offset, totalLen FROM ImgInfo2 WHERE id=?"->parents[args.single()]?.let { progress ->
     val identity=parentIdentities[args.single()] ?: longArrayOf(args.single().toLong(),0L)
     longArrayOf(identity[0],identity[1],progress[0],progress[1])
    }
    "SELECT * FROM ImgInfo2 WHERE msglocalid=? AND msgTalker=?"->sent[args.toList()]
    "SELECT * FROM ImgInfo2 WHERE id=?"->sentParents[args.single()]
    else->error("unexpected SQL: $sql")}
   return Cursor(row){closed++}
  }
 }
class Cursor(private val row:Any?,private val done:()->Unit):Closeable {
  private val columns=(row as? Map<*,*>)?.keys?.map{it.toString()}.orEmpty()
  fun moveToFirst()=row!=null
  fun moveToLast()=row!=null
  fun getLong(index:Int):Long=when(val value=row){
   is LongArray->value[index]
   is Map<*,*>->(value[columns[index]] as? Number)?.toLong() ?: 0L
   else->error("missing row")
  }
  fun getColumnIndex(name:String):Int=columns.indexOf(name)
  fun getString(index:Int):String?=when(val value=row){is Map<*,*>->value[columns[index]] as? String;is LongArray->value[index].toString();else->null}
 override fun close()=done()
}
''',
"DexFinder.java": '''package t.mma.dexkit;
import java.lang.reflect.Method;
public class DexFinder {
 public Class<?> marsCdnManagerClass,marsCdnDownloadRequestClass,marsCdnDownloadCallbackClass,sendImageAsyncParamsClass,sendImageCrossParamsClass,sendImageAppInfoClass;
 public Method sendImageMethod,marsCdnStartDownloadMethod,imageBestPathMethod,imageTokenPathMethod,imageStoragePathMethod,imageStorageGetterMethod,imageCdnServiceGetterMethod,sendImageAsyncSubmitMethod;
 public boolean marsReady;
 public boolean isMarsCdnReady(){return marsReady;}
}
''',
"HookRegistry.java": '''package t.mma.hooks.core;
import de.robv.android.xposed.XC_MethodHook;
public class HookRegistry {private static final HookRegistry I=new HookRegistry();public static HookRegistry get(){return I;}public void add(XC_MethodHook.Unhook h){}public void unhook(XC_MethodHook.Unhook h){}}
''',
"XC_MethodHook.java": '''package de.robv.android.xposed;
public abstract class XC_MethodHook {
 public static class MethodHookParam {public Object thisObject;}
 public static class Unhook {}
 protected void beforeHookedMethod(MethodHookParam p)throws Throwable{}
 protected void afterHookedMethod(MethodHookParam p)throws Throwable{}
}
''',
"XposedBridge.java": '''package de.robv.android.xposed;
import java.util.Set;import java.util.Collections;
public class XposedBridge {
 public static Set<XC_MethodHook.Unhook> hookAllConstructors(Class<?> c,XC_MethodHook h){return Collections.emptySet();}
 public static Set<XC_MethodHook.Unhook> hookAllMethods(Class<?> c,String name,XC_MethodHook h){return Collections.emptySet();}
 public static void log(String s){}public static void log(Throwable t){}
}
''',
"WeChatInternalServices.java": '''package t.mma.hooks.api.media;
import t.mma.dexkit.DexFinder;
public class WeChatInternalServices {public static Object getService(DexFinder d,Class<?> c){return null;}}
''',
"RuntimeLogStore.java": '''package t.mma.utils;
import java.util.ArrayList;import java.util.List;import android.content.Context;
public class RuntimeLogStore {
 public static final List<String> messages=new ArrayList<>();public static final List<Throwable> errors=new ArrayList<>();
 public static void initialize(Context c){}
 public static void append(String level,String message,Throwable error){messages.add(message);errors.add(error);}
}
''',
}


def dependency(artifact: str, version: str, temporary: Path, lib: Path) -> Path:
    if artifact == "kotlin-reflect":
        existing = next(lib.glob("kotlin-reflect-*.jar"), None)
        group = "org.jetbrains.kotlin"
    else:
        existing = None
        group = "com.highcapable.kavaref"
    if existing:
        return existing
    env_name = artifact.upper().replace("-", "_") + "_JAR"
    if os.environ.get(env_name):
        return Path(os.environ[env_name])
    for ancestor in ROOT.parents:
        for cache in (ancestor / ".toolchain/gradle-home", ancestor / ".gradle"):
            found = next((cache / "caches/modules-2/files-2.1" / group / artifact).glob(f"{version}/*/*.jar"), None)
            if found:
                return found
    found = next((Path.home() / ".gradle/caches/modules-2/files-2.1" / group / artifact).glob(f"{version}/*/*.jar"), None)
    if found:
        return found
    target = temporary / f"{artifact}-{version}.jar"
    url = f"https://repo.maven.apache.org/maven2/{group.replace('.', '/')}/{artifact}/{version}/{target.name}"
    urllib.request.urlretrieve(url, target)
    return target


def main() -> None:
    java, lib, std = compiler_tools()
    android = sdk_path()
    checked = SOURCES + [FIXTURE, BASE / "hooks/items/autocache/NativeMediaCache.kt"]
    owned = [BASE / "hooks/api/media/WeChatImageDownloadApi.kt",
             BASE / "hooks/api/media/WeChatImageApi.java", FIXTURE]
    hashes = lambda: {str(p.relative_to(ROOT)): hashlib.sha256(p.read_bytes()).hexdigest() for p in owned}
    before = hashes()
    auto = checked[-1].read_text(encoding="utf-8")
    image_api = (BASE / "hooks/api/media/WeChatImageApi.java").read_text(encoding="utf-8")
    assert 'version == "8.0.78" && versionCode == 3180L' in auto
    assert 'version == "8.0.80" && versionCode == 3220L' in auto
    assert 'Lcom/tencent/mm/pluginsdk/model/app/k0;->u(JLjava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;' in auto
    assert 'it.declaringClass.name == "com.tencent.mm.pluginsdk.model.app.k0"' in auto
    assert 'it.name == memberName && validInit(it)' in auto
    assert 'method.declaringClass.name == "com.tencent.mm.vfs.z6" && method.name == "l"' in auto
    assert '?.takeIf(::validAttachmentLength)' in auto
    assert "KavaReflector.invokeOrThrow(build, request)" in image_api
    assert "dexFinder.marsCdnStartDownloadMethod" in image_api and "KavaReflector.invokeOrThrow(" in image_api
    assert 'if (method == null) throw new NoSuchMethodException("C2CDownloadRequest." + name)' in image_api
    assert 'installNativeDownload(context)' in auto
    assert 'isDownloadedForMessage(message, false)' in auto and 'downloadForMessage(message, false)' in auto
    assert 'MicroMsg.NetSceneGetMsgImg' not in auto and 'FROM ImgInfo2' not in auto
    with tempfile.TemporaryDirectory(prefix="q-native-", dir=os.environ.get("HCHAT_TEST_TMP", str(ROOT.parent.parent))) as td:
        temp = Path(td)
        deps = [std, android, dependency("kavaref-core", "1.1.0", temp, lib),
                dependency("kavaref-extension", "1.1.0", temp, lib), dependency("kotlin-reflect", "2.4.0", temp, lib)]
        fixtures = []
        for name, text in STUBS.items():
            p = temp / name
            p.write_text(text, encoding="utf-8")
            fixtures.append(p)
        output = temp / "classes"
        output.mkdir()
        args = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn", "-classpath",
                os.pathsep.join(map(str, deps)), "-d", str(output), *map(str, SOURCES + fixtures + [FIXTURE])]
        argfile = temp / "compile.args"
        argfile.write_text("\n".join('"' + a.replace('\\', '/') + '"' for a in args), encoding="utf-8")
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
        for name in ("WeChatImageApi", "WeChatImageDownloadApi"):
            assert (output / "t/mma/hooks/api/media" / f"{name}.class").is_file(), name
        subprocess.run([java, "-cp", os.pathsep.join(map(str, [output, *deps])),
                        "t.mma.hooks.api.media.Wechat_image_download_fixtureKt"], check=True, timeout=30)
    assert hashes() == before, "Production sources changed during native download regression"
    print("PASS unchanged production Kotlin service + Java ImageApi/HLog + KavaReflector/KavaRef + Message model; native arguments/status/limits; AutoCache delegates one shared image service; no Gradle/device/upload")

if __name__ == "__main__":
    main()
