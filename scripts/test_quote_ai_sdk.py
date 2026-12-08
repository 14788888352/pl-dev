"""Typecheck quote-AI feature/runtime/image source against the real Android SDK; no Gradle.

Production Kotlin is compiled together. Public WeChat services use Java signature
fixtures checked against the repository declarations; host-hooking internals and
QuoteAiClient use narrow stubs. This does not run Android, images, DexKit, or R8.
"""
from __future__ import annotations

import os
from pathlib import Path
import re
import tempfile
import subprocess
import runpy

_helpers = runpy.run_path(str(Path(__file__).with_name("test_quote_ai_ui.py")))
ROOT, REPO, compiler_tools = _helpers["ROOT"], _helpers["REPO"], _helpers["compiler_tools"]


JAVA_FIXTURES = {
    "WeChatApis.java": """package t.mma.hooks.api.core;
import t.mma.hooks.api.contact.WeChatAccountApi;
import t.mma.hooks.api.media.WeChatMediaApi;
import t.mma.hooks.api.message.*;
import t.mma.hooks.api.runtime.WeChatDatabaseApi;
public final class WeChatApis {
 public static MessageGroup message(){return null;}
 public static WeChatMediaApi media(){return null;}
 public static WeChatAccountApi account(){return null;}
 public static WeChatDatabaseApi database(){return null;}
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
    "WeChatMediaApi.java": """package t.mma.hooks.api.media;
public final class WeChatMediaApi {public WeChatImageApi images(){return null;}}
""",
    "WeChatImageApi.java": """package t.mma.hooks.api.media;
import java.io.File;
public final class WeChatImageApi {
 public interface DownloadCallback {void onSuccess(File file);void onError(String message);}
 public boolean canDownloadCdn(){return false;}
 public boolean sendOriginal(String talker,String imagePath){return false;}
 public String resolveBestAvailablePath(Object nativeMessage){return null;}
 public String resolvePathToken(String token){return null;}
 public boolean downloadCdn(String md5,String cdnUrl,String aesKey,String savePath,int fileType,int totalLen,DownloadCallback callback){return false;}
}
""",
    "WeChatMessageApi.java": """package t.mma.hooks.api.message;
public final class WeChatMessageApi {public boolean sendText(String talker,String text){return false;}}
""",
    "WeChatMessageStoreApi.java": """package t.mma.hooks.api.message;
import t.mma.hooks.api.model.WeChatMessage;
public final class WeChatMessageStoreApi {public WeChatMessage getMessageBySvrId(String talker,long msgSvrId){return null;}}
""",
    "WeChatDatabaseApi.java": """package t.mma.hooks.api.runtime;
public final class WeChatDatabaseApi {public Object nativeMessageById(long msgId){return null;}}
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
}


KOTLIN_FIXTURES = {
    "HostCore.kt": """package t.mma.hooks.core
import android.content.Context
import t.mma.event.EventHandler
import t.mma.ui.FeatureSettingsProvider
open class FeatureContext {fun hostContext():Context=error("SDK typecheck only")}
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
 fun execute(config:QuoteAiConfig,input:QuoteAiInput,directory:File):QuoteAiResult=error("SDK typecheck only")
 companion object {fun failureReason(error:Throwable,config:QuoteAiConfig):String=""}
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


def check_public_signatures() -> None:
    # Whitespace is irrelevant; Java method names, types, order, and visibility match.
    signatures = {
        "hooks/api/core/WeChatApis.java": [
            "public static MessageGroup message()", "public static WeChatMediaApi media()",
            "public static WeChatAccountApi account()", "public static WeChatDatabaseApi database()",
            "public WeChatMessageChangeApi changes()", "public WeChatMessageStoreApi store()", "public WeChatMessageApi sender()"],
        "hooks/api/contact/WeChatAccountApi.java": ["public static final int FIELD_WXID = 2", "public String getSelfProfileField(int fieldCode)", "public String selfWxId()"],
        "hooks/api/media/WeChatMediaApi.java": ["public WeChatImageApi images()"],
        "hooks/api/media/WeChatImageApi.java": [
            "public interface DownloadCallback", "void onSuccess(File file)", "void onError(String message)",
            "public boolean canDownloadCdn()", "public boolean sendOriginal(String talker, String imagePath)",
            "public String resolveBestAvailablePath(Object nativeMessage)", "public String resolvePathToken(String token)",
            "public boolean downloadCdn(String md5, String cdnUrl, String aesKey, String savePath, int fileType, int totalLen, DownloadCallback callback)"],
        "hooks/api/message/WeChatMessageApi.java": ["public boolean sendText(String talker, String text)"],
        "hooks/api/message/WeChatMessageStoreApi.java": ["public WeChatMessage getMessageBySvrId(String talker, long msgSvrId)"],
        "hooks/api/runtime/WeChatDatabaseApi.java": ["public Object nativeMessageById(long msgId)"],
        "hooks/api/message/WeChatMessageChangeApi.java": [
            "public interface Listener", "void onMessageChanged(MessageChange change)",
            "public final DatabaseChange databaseChange", "public final WeChatMessage message", "public boolean isInsert()",
            "public final class Subscription", "public void unsubscribe()", "public boolean isActive()",
            "public boolean isAvailable()", "public boolean isInstalled()",
            "public synchronized Subscription subscribe(Listener listener)", "public synchronized void install()"],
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
    check_public_signatures()
    java, lib, std = compiler_tools()
    android = sdk_path()
    temp_root = Path(os.environ.get("HCHAT_TEST_TMP", str(REPO.parent.parent)))
    with tempfile.TemporaryDirectory(prefix=".quote-sdk-", dir=temp_root) as td:
        temp = Path(td)
        output = temp / "out"
        output.mkdir()
        fixtures = JAVA_FIXTURES | KOTLIN_FIXTURES
        for name, content in fixtures.items():
            (temp / name).write_text(content, encoding="utf-8")
        sources = [ROOT / path for path in (
            "hooks/items/quoteai/QuoteAiFeature.kt", "hooks/items/quoteai/QuoteAiRuntime.kt",
            "hooks/items/quoteai/QuoteAiTrigger.kt", "hooks/items/quoteai/QuoteAiImageSource.kt",
            "hooks/items/quoteai/QuoteAiModels.kt", "hooks/items/quoteai/QuoteAiSettingsProvider.kt",
            "hooks/api/model/WeChatMessage.kt", "hooks/api/model/WeChatMessageTypes.kt", "hooks/api/model/DatabaseChange.kt",
            "ui/FeatureSettingsProvider.kt", "ui/SimpleFeatureSettingsProvider.kt", "event/Events.kt", "event/EventHandler.kt",
        )] + [temp / name for name in fixtures]
        arguments = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-Werror", "-nowarn",
                     "-classpath", os.pathsep.join(map(str, [std, android])), "-d", str(output), *map(str, sources)]
        argfile = temp / "compile.args"
        argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"' for arg in arguments), encoding="utf-8")
        subprocess.run([java, "-Xmx384m", "-cp", str(lib / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                        "@" + str(argfile)], check=True, timeout=90)
        for name in ("QuoteAiFeature", "QuoteAiRuntime", "QuoteAiTrigger", "QuoteAiImageSource", "QuoteAiSettings"):
            assert (output / "t/mma/hooks/items/quoteai" / f"{name}.class").is_file(), name
    print("PASS quote-AI SDK typecheck: real android-36, Feature/Runtime/Trigger/ImageSource/Models; checked public Java signatures, lambda labels and Boolean Java properties")
    print("Boundary: host-hooking/API/Client implementations use signature fixtures; no image execution, Gradle, R8, or device test")


if __name__ == "__main__":
    main()
