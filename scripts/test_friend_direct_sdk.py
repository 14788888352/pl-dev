"""Scoped SDK typecheck of the real friend-direct production Kotlin files.

Uses an existing Android SDK/android-all JAR and Kotlin compiler JARs. Android UI,
Window, Handler, graphics, adapter and layout classes come from that JAR; only
unrelated project collaborators and the Xposed API are minimal compile fixtures.
This is not a complete application/R8 build, Gradle invocation, or device test.

Usage:
    python3 scripts/test_friend_direct_sdk.py
    ANDROID_JAR=/path/android.jar KOTLIN_LIB_DIR=/path/kotlin/jars \\
      python3 scripts/test_friend_direct_sdk.py
"""
from __future__ import annotations

import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / "app/src/main/java/t/mma/hooks/items/floatingchat"
DEFAULT_ANDROID_JAR = "/sdcard/Download/eta-quote-build/android.jar"
PRODUCTION = [
    BASE / "GroupMemberStatisticsSurface.kt",
    BASE / "FriendDirectDialogs.kt",
    BASE / "FriendDirectAvatarLoader.kt",
    BASE / "FriendDirectPickerBridge.kt",
    BASE / "GroupMemberStatisticsRuntime.kt",
    BASE / "GroupMemberStatisticsLabelHost.kt",
    BASE / "FriendDirectNames.kt",
    BASE / "FriendDirectMediaPreview.kt",
    BASE / "FriendDirectMediaCache.kt",
    ROOT / "app/src/main/java/t/mma/hooks/api/model/WeChatContact.kt",
    ROOT / "app/src/main/java/t/mma/hooks/api/media/WeChatEmojiPanel.kt",
]

# No android.* fixture is defined: every UI API/overload is typechecked against
# the supplied real Android classes, including ListView/BaseAdapter/Window.
STUBS = {
    "WeChatApis.kt": r'''package t.mma.hooks.api.core
import android.app.Activity
import t.mma.hooks.api.model.WeChatContact
import t.mma.hooks.api.ui.WeChatChatPageApi
object WeChatApis {
    @JvmStatic fun currentActivity(): ActivityApi? = null
    @JvmStatic fun chatPage(): WeChatChatPageApi? = null
    @JvmStatic fun contacts(): ContactsApi? = null
    @JvmStatic fun messages(): MessageApi? = null
    @JvmStatic fun media(): MediaApi? = null
    @JvmStatic fun ui(): UiApi? = null
}
class ActivityApi { fun currentActivity(): Activity? = null }
class ContactsApi {
    class Statistics(val male: Int, val female: Int, val unknown: Int, val friends: Int)
    fun getGroupMembers(groupId: String): List<WeChatContact>? = null
    fun getGroupMemberStatistics(groupId: String): Statistics? = null
    fun getGroupMemberRoomDisplayNames(groupId: String): Map<String, String> = emptyMap()
}
class MessageApi {
    fun sendText(talker: String, text: String): Boolean = false
    fun sendAt(talker: String, wxId: String, text: String): Boolean = false
}
class MediaApi {
    fun sendImage(talker: String, imagePath: String): Boolean = false
    fun sendEmoji(talker: String, md5: String): Boolean = false
    fun emojis(): EmojiApi? = null
    fun videos(): VideoApi? = null
}
class EmojiApi { fun decodeData(md5: String): ByteArray? = null }
class VideoApi { fun send(talker: String, path: String): Boolean = false }
class UiApi { fun openContactProfile(wxId: String): Boolean = false }
''',
    "WeChatChatPageApi.kt": r'''package t.mma.hooks.api.ui
class WeChatChatPageApi {
    class Event { val talker: String = ""; fun isExit(): Boolean = false }
    class Subscription { fun unsubscribe() { } }
    fun currentTalker(): String = ""
    fun subscribe(listener: (Event) -> Unit): Subscription = Subscription()
}
''',
    "HLog.kt": r'''package t.mma.utils
object HLog { @JvmStatic fun e(message: String, error: Throwable) { } }
''',
    "KavaReflector.kt": r'''package t.mma.utils
import java.lang.reflect.Method
import java.lang.reflect.Field
import java.lang.reflect.Constructor
object KavaReflector {
    @JvmStatic fun declaredMethods(type: Class<*>?): List<Method> = emptyList()
    @JvmStatic fun declaredFields(type: Class<*>?): List<Field> = emptyList()
    @JvmStatic fun findConstructor(type: Class<*>?, vararg parameters: Class<*>): Constructor<*>? = null
    @JvmStatic fun newInstance(ctor: Constructor<*>?, vararg args: Any?): Any? = null
    @JvmStatic fun findMethodRecursive(type: Class<*>?, name: String, vararg parameters: Class<*>): Method? = null
    @JvmStatic fun loadClass(name: String, loader: ClassLoader): Class<*>? = null
    @JvmStatic fun findDeclaredMethod(type: Class<*>?, name: String, vararg parameters: Class<*>): Method? = null
    @JvmStatic fun invokeOrThrow(method: Method, target: Any?, vararg arguments: Any?): Any? = null
}
''',
    "FloatingChatCardVisuals.kt": r'''package t.mma.hooks.items.floatingchat
object FloatingChatCardVisuals {
    fun ownPresentation(view: android.view.View) { }
    fun releasePresentation(view: android.view.View) { }
}
''',
    "HchatStorage.kt": r'''package t.mma.preferences
object HchatStorage {
    fun preferences(context: android.content.Context, name: String): android.content.SharedPreferences =
        context.getSharedPreferences(name, android.content.Context.MODE_PRIVATE)
}
''',
    "Xposed.kt": r'''package de.robv.android.xposed
open class XC_MethodHook {
    class MethodHookParam {
        var args: Array<Any?> = emptyArray()
        var thisObject: Any? = null
    }
    class Unhook { fun unhook() { } }
    protected open fun afterHookedMethod(param: MethodHookParam) { }
}
object XposedBridge {
    @JvmStatic fun hookAllMethods(type: Class<*>, name: String, callback: XC_MethodHook): Set<XC_MethodHook.Unhook> = emptySet()
}
''',
}


def main() -> None:
    android = Path(os.environ.get("ANDROID_JAR", DEFAULT_ANDROID_JAR))
    if not android.is_file():
        raise SystemExit(f"Missing existing Android JAR: {android}; set ANDROID_JAR")
    with zipfile.ZipFile(android) as archive:
        required = {
            "android/view/Window.class", "android/widget/ListView.class",
            "android/widget/BaseAdapter.class", "android/app/AlertDialog.class",
            "android/graphics/BitmapFactory.class",
        }
        absent = required.difference(archive.namelist())
        if absent:
            raise SystemExit(f"Android JAR lacks required real APIs: {sorted(absent)}")
    libraries = Path(os.environ.get("KOTLIN_LIB_DIR", "/tmp/pl-kotlin-libs"))
    jars = sorted(libraries.glob("*.jar"))
    stdlibs = [jar for jar in jars if jar.name.startswith("kotlin-stdlib-")]
    if not stdlibs or not any(jar.name.startswith("kotlin-compiler-embeddable-") for jar in jars):
        raise SystemExit(f"Missing Kotlin compiler/stdlib in {libraries}; scoped SDK typecheck not executed")
    for jar in jars:
        if not zipfile.is_zipfile(jar):
            raise SystemExit(f"Incomplete/invalid Kotlin dependency: {jar}")
    for path in PRODUCTION:
        if not path.is_file():
            raise SystemExit(f"Missing actual production source: {path}")
    compiler_classpath = os.pathsep.join(map(str, jars))
    annotation_jars = [jar for jar in jars if jar.name.startswith("annotations-")]
    android_classpath = os.pathsep.join(map(str, [android, stdlibs[0], *annotation_jars]))
    with tempfile.TemporaryDirectory(prefix="pl-friend-direct-sdk-") as temporary:
        folder = Path(temporary)
        stub_paths = []
        for name, text in STUBS.items():
            path = folder / name
            path.write_text(text, encoding="utf-8")
            stub_paths.append(path)
        subprocess.run([
            "java", "-Xmx768m", "-cp", compiler_classpath,
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-jvm-target", "17",
            "-nowarn", "-no-stdlib", "-no-reflect", "-classpath", android_classpath,
            "-d", str(folder / "classes"),
            *map(str, PRODUCTION), *map(str, stub_paths),
        ], cwd=ROOT, check=True, timeout=180)
    print(
        f"PASS scoped real-Android SDK typecheck: {len(PRODUCTION)} actual production files including "
        "Surface, Names, MediaPreview, PickerBridge, statistics and emoji panel; "
        "project/Xposed collaborators use compile fixtures; not full application/R8/device test"
    )
    print(f"Android API source: {android} ({android.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
