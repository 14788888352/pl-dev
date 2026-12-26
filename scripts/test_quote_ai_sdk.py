"""Typecheck production quote AI and every Xiaowei backend file with android-36.

Public WeChat services use Java signature fixtures checked against repository
API declarations. Kotlin and Java callers verify readable-path/normal-download,
storage-path resolution, and image-source snapshots using K2 and javac. Host-hooking
API implementations and Panel use narrow stubs; KavaReflector, its compatibility
sources, HookRegistry, and all Xiaowei Kotlin sources compile unchanged. Xposed
dispatch has explicit Java signature fixtures. The real Client compiles against
Android Bitmap/BitmapFactory and real OkHttp/okio. The real Panel/CompareView has
a separate suite. No Gradle, native library, service, or Android execution.
"""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import re
import shutil
import tempfile
import subprocess
import runpy
from zipfile import ZipFile

_helpers = runpy.run_path(str(Path(__file__).with_name("test_quote_ai_runtime.py")))
REPO, compiler_tools = _helpers["ROOT"], _helpers["compiler_tools"]
ROOT = REPO / "app/src/main/java/t/mma"


JAVA_FIXTURES = {
    "ImageApiJavaCalls.java": """package t.mma.hooks.items.quoteai.sdkfixture;
import t.mma.hooks.api.media.WeChatImageApi;
import t.mma.hooks.api.model.WeChatMessage;
public final class ImageApiJavaCalls {
 public static String readablePath(WeChatImageApi images,String path){return images.resolveReadableImagePath(path);}
 public static String storagePath(WeChatImageApi images,String path){return images.resolveImageStoragePath(path);}
 public static String originalStoragePath(WeChatImageApi images,Object nativeMessage,String parentPath){return images.resolveOriginalImageStoragePath(nativeMessage,parentPath);}
 public static boolean downloadNormal(WeChatImageApi images,WeChatMessage message){return images.downloadNormalForMessage(message);}
 public static WeChatImageApi.ImageSourceInfo sourceInfo(WeChatImageApi images,WeChatMessage message){return images.imageSourceInfoForMessage(message);}
 public static String[] sourceFields(WeChatImageApi.ImageSourceInfo source){
  return new String[]{source.originalPath,source.normalPath,source.secondaryPath,source.thumbPath,source.originalMetadata,source.normalMetadata};
 }
}
""",
    "WeChatApis.java": """package t.mma.hooks.api.core;
import t.mma.hooks.api.contact.WeChatAccountApi;
import t.mma.hooks.api.contact.WeChatContactApi;
import t.mma.hooks.api.media.WeChatMediaApi;
import t.mma.hooks.api.message.*;
import t.mma.hooks.api.runtime.WeChatDatabaseApi;
import t.mma.hooks.api.ui.*;
public final class WeChatApis {
 public static MessageGroup message(){return null;}
 public static WeChatMediaApi media(){return null;}
 public static WeChatAccountApi account(){return null;}
 public static WeChatContactApi contacts(){return null;}
 public static WeChatDatabaseApi database(){return null;}
 public static WeChatLifecycleApi lifecycle(){return null;}
 public static WeChatCurrentActivityApi currentActivity(){return null;}
 public static WeChatChatPageApi chatPage(){return null;}
 public static final class MessageGroup {
  public WeChatMessageChangeApi changes(){return null;}
  public WeChatMessageStoreApi store(){return null;}
  public WeChatMessageApi sender(){return null;}
 }
}
""",
    "WeChatAccountApi.java": """package t.mma.hooks.api.contact;
public final class WeChatAccountApi {
 public static final int FIELD_WXID=2;
 public String getSelfProfileField(int fieldCode){return null;}
 public String selfWxId(){return null;}
 }
 """,
    "WeChatContactApi.java": """package t.mma.hooks.api.contact;
 public final class WeChatContactApi {public String getDisplayName(String wxid){return null;}}
 """,
    "WeChatMediaApi.java": """package t.mma.hooks.api.media;
public final class WeChatMediaApi {public WeChatImageApi images(){return null;} public WeChatEmojiApi emojis(){return null;}}
""",
    "WeChatEmojiApi.java": """package t.mma.hooks.api.media;
public final class WeChatEmojiApi {
 public String resolvePath(String emojiPathOrMd5){return null;}
 public boolean requestDownload(String emojiPathOrMd5){return false;}
 public byte[] decodeData(String emojiPathOrMd5){return null;}
}
""",
    "WeChatImageApi.java": """package t.mma.hooks.api.media;
import java.io.File;
import t.mma.hooks.api.model.WeChatMessage;
import t.mma.hooks.core.FeatureContext;
public final class WeChatImageApi {
 public interface DownloadCallback {void onSuccess(File file);void onError(String message);}
  public static final class ImageDownloadInfo {
   public final long imageId=0L,originalId=0L,normalOffset=0L,normalLength=0L,originalOffset=0L,originalLength=0L;
   public final boolean originalRecordAvailable=false;
   public long completeLength(boolean original){return 0L;}
 }
 public ImageDownloadInfo imageDownloadInfoForMessage(WeChatMessage message){return null;}
 public static final class ImageSourceInfo {
  public final String originalPath=null;
  public final String normalPath=null;
  public final String secondaryPath=null;
  public final String thumbPath=null;
  public final String originalMetadata=null;
  public final String normalMetadata=null;
  private ImageSourceInfo(){}
 }
 public ImageSourceInfo imageSourceInfoForMessage(WeChatMessage message){return null;}
 public synchronized boolean installNativeDownload(FeatureContext context){return false;}
 public boolean canDownloadForMessage(){return false;}
 public boolean downloadForMessage(WeChatMessage message){return false;}
 public boolean downloadForMessage(WeChatMessage message,boolean requireOriginal){return false;}
 public boolean downloadNormalForMessage(WeChatMessage message){return false;}
 public boolean isDownloadedForMessage(WeChatMessage message){return false;}
 public boolean isDownloadedForMessage(WeChatMessage message,boolean requireOriginal){return false;}
 public long originalLengthForMessage(WeChatMessage message){return 0L;}
 public boolean canDownloadCdn(){return false;}
 public boolean sendOriginal(String talker,String imagePath){return false;}
 public String resolveBestAvailablePath(Object nativeMessage){return null;}
 public String resolveReadableImagePath(String path){return null;}
 public String resolveImageStoragePath(String path){return null;}
 public String resolveOriginalImageStoragePath(Object nativeMessage,String parentPath){return null;}
 public String resolvePathToken(String token){return null;}
 public String resolveOriginalPathToken(String token){return null;}
 public String resolveImagePathToken(String token,boolean original){return null;}
 public boolean downloadCdn(String md5,String cdnUrl,String aesKey,String savePath,int fileType,int totalLen,DownloadCallback callback){return false;}
}
""",
    "WeChatMessageApi.java": """package t.mma.hooks.api.message;
public final class WeChatMessageApi {public boolean sendText(String talker,String text){return false;}}
""",
    "WeChatMessageStoreApi.java": """package t.mma.hooks.api.message;
import t.mma.hooks.api.model.WeChatMessage;
 public final class WeChatMessageStoreApi {
  public WeChatMessage getMessageById(long msgId){return null;}
  public WeChatMessage getMessageBySvrId(String talker,long msgSvrId){return null;}
  public java.util.List<WeChatMessage> getMessagesBetween(String talker,long startTime,long endTime,int limit){return null;}
 }
""",
    "WeChatDatabaseApi.java": """package t.mma.hooks.api.runtime;
public final class WeChatDatabaseApi {
 public Object nativeMessageById(long msgId){return null;}
 public Object nativeMessageById(String talker,long msgId){return null;}
}
""",
    "WeChatLifecycleApi.java": """package t.mma.hooks.api.ui;
import android.app.Activity;
public final class WeChatLifecycleApi {
 public interface Listener {void onActivityEvent(ActivityEvent event);}
 public static final class ActivityEvent {
  public final Activity activity=null;
  public boolean isDestroy(){return false;}
 }
 public final class Subscription {public void unsubscribe(){} public boolean isActive(){return false;}}
 public synchronized Subscription subscribe(Listener listener){return null;}
}
""",
    "WeChatCurrentActivityApi.java": """package t.mma.hooks.api.ui;
import android.app.Activity;
public final class WeChatCurrentActivityApi {public Activity currentActivity(){return null;}}
""",
    "WeChatChatPageApi.java": """package t.mma.hooks.api.ui;
public final class WeChatChatPageApi {public String currentTalker(){return null;}}
""",
    "WeChatMessageChangeApi.java": """package t.mma.hooks.api.message;
import t.mma.hooks.api.model.WeChatMessage;
import t.mma.hooks.api.model.DatabaseChange;
public final class WeChatMessageChangeApi {
 public interface Listener {void onMessageChanged(MessageChange change);}
 public static final class MessageChange {
  public final DatabaseChange databaseChange=null;
  public final WeChatMessage message=null;
  public boolean isInsert(){return false;}
 }
 public final class Subscription {public void unsubscribe(){} public boolean isActive(){return false;}}
 public boolean isAvailable(){return false;}
 public boolean isInstalled(){return false;}
 public synchronized Subscription subscribe(Listener listener){return null;}
 public synchronized void install(){}
}
""",
    "XC_MethodHook.java": """package de.robv.android.xposed;
import java.lang.reflect.Member;
public abstract class XC_MethodHook {
 protected void beforeHookedMethod(MethodHookParam param) throws Throwable {}
 protected void afterHookedMethod(MethodHookParam param) throws Throwable {}
 public static final class MethodHookParam {
  public Member method; public Object thisObject; public Object[] args;
  public Object getResult(){return null;} public void setResult(Object value){}
  public Throwable getThrowable(){return null;} public void setThrowable(Throwable error){}
  public boolean hasThrowable(){return false;}
  public Object getObjectExtra(String key){return null;}
  public void setObjectExtra(String key,Object value){}
 }
 public static class Unhook {public void unhook(){} public Member getHookedMethod(){return null;}}
}
""",
    "XposedBridge.java": """package de.robv.android.xposed;
import java.lang.reflect.Member;
public final class XposedBridge {
 public static XC_MethodHook.Unhook hookMethod(Member method,XC_MethodHook callback){return null;}
}
""",
}


KOTLIN_FIXTURES = {
    "ImageApiKotlinCalls.kt": """package t.mma.hooks.items.quoteai.sdkfixture
import t.mma.hooks.api.media.WeChatImageApi
import t.mma.hooks.api.model.WeChatMessage
internal object ImageApiKotlinCalls {
 fun readablePath(images:WeChatImageApi,path:String):String=images.resolveReadableImagePath(path)
 fun storagePath(images:WeChatImageApi,path:String):String=images.resolveImageStoragePath(path)
 fun originalStoragePath(images:WeChatImageApi,nativeMessage:Any,parentPath:String):String=images.resolveOriginalImageStoragePath(nativeMessage,parentPath)
 fun downloadNormal(images:WeChatImageApi,message:WeChatMessage):Boolean=images.downloadNormalForMessage(message)
 fun sourceInfo(images:WeChatImageApi,message:WeChatMessage):WeChatImageApi.ImageSourceInfo=images.imageSourceInfoForMessage(message)
 fun sourceFields(source:WeChatImageApi.ImageSourceInfo):Array<String> = arrayOf(
  source.originalPath,source.normalPath,source.secondaryPath,source.thumbPath,source.originalMetadata,source.normalMetadata)
}
""",
    "HostCore.kt": """package t.mma.hooks.core
import android.content.Context
import t.mma.event.EventHandler
import t.mma.ui.FeatureSettingsProvider
open class FeatureContext {fun hostContext():Context=error("SDK typecheck only");fun hostClassLoader():ClassLoader=error("SDK typecheck only")}
abstract class BaseFeature {
 open fun featureId():String="";open fun name():String=""
 open fun isEnabled(context:FeatureContext)=true
 protected open fun onFeatureInit(context:FeatureContext){}
 protected abstract fun onFeatureInstall(context:FeatureContext)
 protected fun registerSettingsProvider(provider:FeatureSettingsProvider?,enabledCheck:(()->Boolean)?=null){}
 protected fun trackResource(release:()->Unit){}
 protected fun <E> subscribe(eventType:Class<E>,handler:EventHandler<E>){}
}
object DexInstallScheduler {
 enum class Stage {EARLY,BRIDGE,WARMUP}
 class Installation:AutoCloseable {fun schedule(installer:()->Boolean){};override fun close(){}}
 fun installation(key:String,label:String=key,stage:Stage=Stage.BRIDGE,priority:Int=0)=Installation()
}
""",
    "Client.kt": """package t.mma.hooks.items.quoteai
import java.io.File
class QuoteAiClient {
 fun execute(config:QuoteAiConfig,input:QuoteAiInput,directory:File,onProgress:(String)->Unit):QuoteAiResult=error("SDK typecheck only")
 fun cancel(){}
 companion object {fun failureReason(error:Throwable,config:QuoteAiConfig):String=""}
}
""",
    "Panel.kt": """package t.mma.hooks.items.quoteai
import android.app.Activity
import t.mma.hooks.api.model.WeChatMessage
import t.mma.hooks.core.FeatureContext
internal class QuoteAiMenu(context:FeatureContext,enabled:()->Boolean,onAsk:(Activity,WeChatMessage)->Unit):AutoCloseable {
 fun install():Boolean=true
 override fun close(){}
}
internal class QuoteAiTaskPanel {
 enum class Mode { CHAT, EDIT, GENERATE }
  interface Actions {fun cancel();fun send(text:String,imageIndex:Int);fun generate(prompt:String);fun adoptCurrentText(revision:Long,text:String){};fun presentationChanged(visible:Boolean){}}
 fun render(snapshot:QuoteAiTaskSnapshot){}
 fun close(){}
 companion object {
  fun prompt(activity:Activity,sourceLabel:String,image:Boolean,emoji:Boolean,onSubmit:(String,Mode)->Unit):AutoCloseable?=null
  fun show(activity:Activity,snapshot:QuoteAiTaskSnapshot,actions:Actions):QuoteAiTaskPanel?=null
 }
}
""",
    "Storage.kt": """package t.mma.preferences
import android.content.Context
import android.content.SharedPreferences
object HchatStorage {fun preferences(context:Context,name:String):SharedPreferences=error("SDK typecheck only")}
""",
    "Log.kt": """package t.mma.utils
object HLog {fun e(message:String,error:Throwable?=null){}}
""",
}


def check_public_signatures() -> int:
    # Whitespace is irrelevant; Java method names, types, order, and visibility match.
    signatures = {
        "hooks/api/core/WeChatApis.java": [
            "public static MessageGroup message()", "public static WeChatMediaApi media()",
            "public static WeChatAccountApi account()", "public static WeChatContactApi contacts()", "public static WeChatDatabaseApi database()",
            "public static WeChatLifecycleApi lifecycle()", "public static WeChatCurrentActivityApi currentActivity()",
            "public static WeChatChatPageApi chatPage()", "public WeChatMessageChangeApi changes()", "public WeChatMessageStoreApi store()", "public WeChatMessageApi sender()"],
        "hooks/api/contact/WeChatAccountApi.java": ["public static final int FIELD_WXID = 2", "public String getSelfProfileField(int fieldCode)", "public String selfWxId()"],
        "hooks/api/media/WeChatMediaApi.java": ["public WeChatImageApi images()", "public WeChatEmojiApi emojis()"],
        "hooks/api/media/WeChatEmojiApi.java": ["public String resolvePath(String emojiPathOrMd5)", "public byte[] decodeData(String emojiPathOrMd5)"],
        "hooks/api/media/WeChatImageApi.java": [
            "public interface DownloadCallback", "void onSuccess(File file)", "void onError(String message)",
            "public synchronized boolean installNativeDownload(FeatureContext context)",
            "public boolean canDownloadForMessage()", "public boolean downloadForMessage(WeChatMessage message)",
            "public boolean downloadForMessage(WeChatMessage message, boolean requireOriginal)",
            "public boolean downloadNormalForMessage(WeChatMessage message)",
            "public boolean isDownloadedForMessage(WeChatMessage message)",
            "public boolean isDownloadedForMessage(WeChatMessage message, boolean requireOriginal)",
            "public long originalLengthForMessage(WeChatMessage message)",
            "public static final class ImageDownloadInfo",
            "public ImageDownloadInfo imageDownloadInfoForMessage(WeChatMessage message)",
            "public long completeLength(boolean original)",
            "public static final class ImageSourceInfo",
            "public ImageSourceInfo imageSourceInfoForMessage(WeChatMessage message)",
            "public final String originalPath", "public final String normalPath",
            "public final String secondaryPath", "public final String thumbPath",
            "public final String originalMetadata", "public final String normalMetadata",
            "public boolean canDownloadCdn()", "public boolean sendOriginal(String talker, String imagePath)",
            "public String resolveBestAvailablePath(Object nativeMessage)", "public String resolvePathToken(String token)",
            "public String resolveReadableImagePath(String path)",
            "public String resolveImageStoragePath(String path)",
            "public String resolveOriginalImageStoragePath(Object nativeMessage, String parentPath)",
            "public String resolveOriginalPathToken(String token)",
            "public String resolveImagePathToken(String token, boolean original)",
            "public boolean downloadCdn(String md5, String cdnUrl, String aesKey, String savePath, int fileType, int totalLen, DownloadCallback callback)"],
        "hooks/api/message/WeChatMessageApi.java": ["public boolean sendText(String talker, String text)"],
        "hooks/api/message/WeChatMessageStoreApi.java": [
            "public WeChatMessage getMessageBySvrId(String talker, long msgSvrId)",
            "public List<WeChatMessage> getMessagesBetween(String talker, long startTime, long endTime, int limit)"],
        "hooks/api/runtime/WeChatDatabaseApi.java": [
            "public Object nativeMessageById(long msgId)",
            "public Object nativeMessageById(String talker,long msgId)",
        ],
        "hooks/api/ui/WeChatLifecycleApi.java": [
            "public interface Listener", "void onActivityEvent(ActivityEvent event)",
            "public static final class ActivityEvent", "public final Activity activity", "public boolean isDestroy()",
            "public final class Subscription", "public void unsubscribe()", "public boolean isActive()",
            "public synchronized Subscription subscribe(Listener listener)"],
        "hooks/api/ui/WeChatCurrentActivityApi.java": ["public Activity currentActivity()"],
        "hooks/api/ui/WeChatChatPageApi.java": ["public String currentTalker()"],
        "hooks/api/message/WeChatMessageChangeApi.java": [
            "public interface Listener", "void onMessageChanged(MessageChange change)",
            "public final DatabaseChange databaseChange", "public final WeChatMessage message", "public boolean isInsert()",
            "public final class Subscription", "public void unsubscribe()", "public boolean isActive()",
            "public boolean isAvailable()", "public boolean isInstalled()",
             "public synchronized Subscription subscribe(Listener listener)", "public synchronized void install()"],
        "hooks/core/FeatureContext.kt": [
            "fun hostContext(): Context", "fun hostClassLoader(): ClassLoader"],
    }
    for path, declarations in signatures.items():
        text = re.sub(r"\s+", "", (ROOT / path).read_text(encoding="utf-8"))
        for declaration in declarations:
            assert re.sub(r"\s+", "", declaration) in text, (path, declaration)
    scheduler = (ROOT / "hooks/core/DexInstallScheduler.kt").read_text(encoding="utf-8")
    assert "fun schedule(installer: () -> Boolean)" in scheduler
    assert "fun installation(" in scheduler
    base = (ROOT / "hooks/core/BaseFeature.kt").read_text(encoding="utf-8")
    assert "enabledCheck: (() -> Boolean)? = null" in base
    assert "handler: EventHandler<E>" in base
    return sum(map(len, signatures.values())) + 4


def sdk_path() -> Path:
    explicit = os.environ.get("ANDROID_JAR")
    if explicit:
        path = Path(explicit)
        assert path.is_file(), path
        return path
    for ancestor in REPO.parents:
        path = ancestor / ".toolchain/android-sdk/platforms/android-36/android.jar"
        if path.is_file():
            return path
    raise RuntimeError("Set ANDROID_JAR to a real Android SDK platform JAR")


def main() -> None:
    sources = [ROOT / path for path in (
        "hooks/items/quoteai/QuoteAiFeature.kt", "hooks/items/quoteai/QuoteAiRuntime.kt",
        "hooks/items/quoteai/QuoteAiTrigger.kt", "hooks/items/quoteai/QuoteAiTaskState.kt", "hooks/items/quoteai/QuoteAiClient.kt",
        "hooks/items/quoteai/QuoteAiImageSource.kt", "hooks/items/quoteai/QuoteAiEmojiSource.kt", "hooks/items/quoteai/QuoteAiModels.kt",
        "hooks/items/quoteai/QuoteAiCache.kt", "hooks/items/quoteai/QuoteAiNativeBackend.kt", "hooks/items/quoteai/QuoteAiOriginalResolver.kt",
        "hooks/items/quoteai/QuoteAiXiaoweiBackend.kt", "hooks/core/HookRegistry.kt", "utils/KavaReflector.kt",
        "hooks/items/quoteai/QuoteAiSettingsProvider.kt", "hooks/api/model/WeChatMessage.kt",
        "hooks/api/model/WeChatMessageTypes.kt", "hooks/api/model/DatabaseChange.kt",
        "ui/FeatureSettingsProvider.kt", "ui/SimpleFeatureSettingsProvider.kt", "event/Events.kt", "event/EventHandler.kt",
    )] + sorted((ROOT / "hooks/items/quoteai/xiaowei").glob("*.kt")) + sorted((ROOT / "compat/kavaref").rglob("*.kt"))
    xiaowei_sources = sorted((ROOT / "hooks/items/quoteai/xiaowei").glob("*.kt"))
    assert {path.name for path in xiaowei_sources} >= {
        "XiaoweiContracts.kt", "XiaoweiWire.kt", "XiaoweiHostSession.kt",
        "XiaoweiMessageStore.kt", "XiaoweiMediaDownloader.kt", "XiaoweiRequestCoordinator.kt",
    }, "All production Xiaowei modules must be included, not replaced by test backend stubs"
    api_paths = [ROOT / "hooks/api" / section / name for section, name in (
        ("core", "WeChatApis.java"), ("contact", "WeChatAccountApi.java"), ("contact", "WeChatContactApi.java"), ("media", "WeChatMediaApi.java"),
        ("media", "WeChatImageApi.java"), ("media", "WeChatEmojiApi.java"), ("message", "WeChatMessageApi.java"), ("message", "WeChatMessageStoreApi.java"),
        ("message", "WeChatMessageChangeApi.java"), ("runtime", "WeChatDatabaseApi.java"),
        ("ui", "WeChatLifecycleApi.java"), ("ui", "WeChatCurrentActivityApi.java"), ("ui", "WeChatChatPageApi.java"),
    )] + [ROOT / "hooks/core" / name for name in ("DexInstallScheduler.kt", "BaseFeature.kt")]
    task_sources = sorted((ROOT / "hooks/items/quoteai").rglob("*.kt")) + [ROOT / "ui/miuix/QuoteAiMiuixPage.kt"]
    checked = list(dict.fromkeys(sources + api_paths + task_sources))
    hashes = lambda: {str(p.relative_to(REPO)): hashlib.sha256(p.read_bytes()).hexdigest() for p in checked}
    before = hashes()
    try:
        signatures = check_public_signatures()
        java, lib, std = compiler_tools()
        client_helpers = runpy.run_path(str(Path(__file__).with_name("test_quote_ai_client.py")))
        _, _, client_deps = client_helpers["toolchain"]()
        # This helper reuses pinned local/cache JARs before downloading a missing
        # KavaRef artifact. Compile the actual wrapper, not a permissive fake.
        from test_wechat_image_download import dependency
        javac = Path(shutil.which(java) or java).with_name("javac.exe" if os.name == "nt" else "javac")
        assert javac.is_file(), f"A JDK with javac is required alongside {java}"
        android = sdk_path()
        metadata = android.with_name("source.properties")
        assert metadata.is_file() and re.search(r"(?m)^AndroidVersion\.ApiLevel=36\s*$",
                                                metadata.read_text(encoding="utf-8")), "This regression requires the real Android36 SDK platform"
        with ZipFile(android) as platform:
            for api in ("android/app/Activity.class", "android/graphics/BitmapFactory.class",
                        "android/database/Cursor.class", "android/os/Handler.class"):
                assert api in platform.namelist(), f"Android platform JAR is missing {api}"
        temp_root = Path(os.environ.get("HCHAT_TEST_TMP", str(REPO.parent.parent)))
        with tempfile.TemporaryDirectory(prefix=".quote-sdk-", dir=temp_root) as td:
            temp = Path(td)
            output = temp / "out"
            output.mkdir()
            fixtures = JAVA_FIXTURES | KOTLIN_FIXTURES
            fixtures.pop("Client.kt")  # The real client now typechecks Android PNG compatibility APIs.
            reflection_deps = [dependency("kavaref-core", "1.1.0", temp, lib),
                               dependency("kavaref-extension", "1.1.0", temp, lib),
                               dependency("kotlin-reflect", "2.4.0", temp, lib)]
            classpath = [std, android, *client_deps, *reflection_deps]
            for name, content in fixtures.items():
                (temp / name).write_text(content, encoding="utf-8")
            # The existing reflection wrapper intentionally maps primitive JVM
            # descriptors to java.lang boxed classes. Silence only that known
            # compatibility diagnostic; all other warnings still fail this SDK check.
            arguments = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-Werror", "-nowarn",
                         "-Xwarning-level=PLATFORM_CLASS_MAPPED_TO_KOTLIN:disabled",
                         "-classpath", os.pathsep.join(map(str, classpath)), "-d", str(output),
                         *map(str, sources + [temp / name for name in fixtures])]
            argfile = temp / "compile.args"
            argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"' for arg in arguments), encoding="utf-8")
            subprocess.run([java, "-Xmx512m", "-cp", str(lib / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                            "@" + str(argfile)], check=True, timeout=120)
            # K2 resolves Java source signatures but emits only Kotlin classes. Compile
            # the Java fixtures too, including source snapshot fields and storage resolution.
            java_arguments = ["--release", "17", "-proc:none",
                              "-classpath", os.pathsep.join(map(str, [output, *classpath])),
                              "-d", str(output), *map(str, (temp / name for name in JAVA_FIXTURES))]
            java_argfile = temp / "javac.args"
            java_argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"' for arg in java_arguments), encoding="utf-8")
            subprocess.run([str(javac), "@" + str(java_argfile)], check=True, timeout=90)
            for name in ("ImageApiJavaCalls", "ImageApiKotlinCalls"):
                assert (output / "t/mma/hooks/items/quoteai/sdkfixture" / f"{name}.class").is_file(), name
            assert (output / "t/mma/hooks/api/media/WeChatImageApi$ImageSourceInfo.class").is_file()
            classes = ("QuoteAiFeature", "QuoteAiRuntime", "QuoteAiTrigger", "QuoteAiImageSource", "QuoteAiSettings",
                       "QuoteAiTaskState", "QuoteAiTaskSnapshot", "QuoteAiTaskPhase", "QuoteAiEmojiSource", "QuoteAiClient", "QuoteAiNativeBackend", "QuoteAiOriginalResolver", "QuoteAiXiaoweiBackend")
            for name in classes:
                assert (output / "t/mma/hooks/items/quoteai" / f"{name}.class").is_file(), name
            xiaowei_classes = ("XiaoweiInput", "XiaoweiStart", "XiaoweiReceipt", "XiaoweiReport", "XiaoweiImage",
                               "XiaoweiCard", "XiaoweiStoreUpdate", "XiaoweiWire", "XiaoweiHostSession",
                               "XiaoweiMessageStore", "XiaoweiMediaDownloader", "XiaoweiRequestCoordinator")
            for name in xiaowei_classes:
                assert (output / "t/mma/hooks/items/quoteai/xiaowei" / f"{name}.class").is_file(), name
            for name in ("utils/KavaReflector", "hooks/core/HookRegistry"):
                assert (output / "t/mma" / f"{name}.class").is_file(), name
        print(f"PASS quote-AI SDK typecheck: real android-36, Feature/Runtime/TaskState/Trigger/ImageSource/EmojiSource/Client/Models/NativeBackend/XiaoweiBackend; {signatures} public signature checks, {len(classes)} production class outputs")
        print(f"PASS all {len(xiaowei_sources)} Xiaowei production Kotlin files: {len(xiaowei_classes)} class outputs; real KavaReflector/KavaRef/HookRegistry compiled")
        print(f"PASS {len(sources)} production source files compiled; {len(classes) + len(xiaowei_classes) + 2} named primary production class outputs verified against AndroidVersion.ApiLevel=36")
        print("PASS image API Java/Kotlin call fixtures: resolveReadableImagePath(String):String, resolveImageStoragePath(String):String, resolveOriginalImageStoragePath(Object,String):String, downloadNormalForMessage(WeChatMessage):boolean, imageSourceInfoForMessage(WeChatMessage):ImageSourceInfo + 6 public final String fields; K2 + javac --release 17")
        print("Boundary: WeChat APIs/Panel/Xposed dispatch use explicit signature fixtures; Android36, Client OkHttp/okio, KavaReflector/KavaRef and HookRegistry are real; real Panel/CompareView has a separate suite; no native/service/Android/device execution, Gradle, or R8")
    finally:
        after = hashes()
        changed = [name for name in before if before[name] != after[name]]
        if changed:
            raise RuntimeError("Production sources changed during SDK regression; rerun required: " + ", ".join(changed))
        digest = hashlib.sha256("\n".join(f"{name}:{value}" for name, value in sorted(after.items())).encode()).hexdigest()
        print(f"PASS production SHA256 unchanged: {digest} ({len(after)} sources)")


if __name__ == "__main__":
    main()
