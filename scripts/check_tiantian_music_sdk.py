"""Compile complete 天天动听 sources with real Android SDK, Compose and Miuix.

Offline and Gradle-free. Only the module's dialog host, JNI codec and hook-install
edges are doubles. Android APIs, lifecycle callbacks, Text/Slider, file picker,
Compose IR and Miuix bytecode are real; this is not an APK/R8/device test.
"""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
MODULES = Path(os.environ.get("GRADLE_MODULE_CACHE", str(Path.home() / ".gradle/caches/modules-2/files-2.1")))
lib_default = Path("/tmp/pl-kotlin-libs")
if not lib_default.is_dir():
    cached = sorted((Path.home() / ".gradle/wrapper/dists").glob("**/lib/kotlin-compiler-embeddable-*.jar"))
    if cached:
        lib_default = cached[-1].parent
LIB = Path(os.environ.get("KOTLIN_LIB_DIR", str(lib_default)))
SDK = Path(os.environ.get("ANDROID_JAR", "/usr/lib/android-sdk/platforms/android-36/android.jar"))
STD = next(LIB.glob("kotlin-stdlib-[0-9]*.jar"))
VERSION = STD.name.removeprefix("kotlin-stdlib-").removesuffix(".jar")
plugin_default = next(MODULES.glob(f"org.jetbrains.kotlin/kotlin-compose-compiler-plugin-embeddable/{VERSION}/**/*.jar"), Path("missing-compose-compiler"))
PLUGIN = Path(os.environ.get("COMPOSE_COMPILER", str(plugin_default)))
JAVA = os.environ.get("JAVA") or shutil.which("java")
UI = ROOT / "app/src/main/java/t/mma/ui/miuix"
MUSIC = ROOT / "app/src/main/java/t/mma/hooks/items/tiantianmusic"
for path in [SDK, STD, PLUGIN]:
    if not path.is_file():
        raise SystemExit(f"missing local dependency: {path}")

STUBS = {
    "Log.kt": '''package t.mma.utils
object HLog { fun e(message:String, error:Throwable) {} }
''',
    "Codec.kt": '''package t.mma.media
class AudioTransformBridge {
    data class PcmDecodeResult(val code:Int,val sampleRate:Int)
    fun autoToMonoPcmWithInfo(source:String, output:String, hz:Int) = PcmDecodeResult(0, hz)
    fun pcmToSilk(source:String, output:String, hz:Int, pcmHz:Int, channels:Int):Int = 0
}
''',
    "Dialog.kt": '''package t.mma.ui.miuix
import android.app.Activity
import androidx.compose.runtime.Composable
object VoiceForwardMiuixDialog {
    interface DialogHandle { fun close(); fun isShowing():Boolean }
    fun showPanel(activity:Activity, title:String, widthFraction:Float = 1f, onDismiss:()->Unit,
                  content:@Composable (() -> Unit) -> Unit):DialogHandle = error("module host boundary")
}
''',
    "XposedBridge.kt": '''package de.robv.android.xposed
object XposedBridge {
    @JvmStatic fun hookAllMethods(clazz:Class<*>, name:String, hook:XC_MethodHook):Set<XC_MethodHook.Unhook> = emptySet()
}
''',
}


def latest_artifacts(extension):
    selected = {}
    for path in MODULES.glob(f"*/*/*/*/*{extension}"):
        group, artifact, *_ = path.relative_to(MODULES).parts
        key = (group, artifact)
        if key not in selected or path.stat().st_mtime > selected[key].stat().st_mtime:
            selected[key] = path
    return sorted(selected.values())


with tempfile.TemporaryDirectory(prefix="tiantian-sdk-") as directory:
    work = Path(directory)
    classes = work / "classes"
    extracted = work / "aar-jars"
    extracted.mkdir()
    for name, body in STUBS.items():
        (work / name).write_text(body, encoding="utf-8")
    cp = [SDK, STD]
    cp += [p for p in latest_artifacts(".jar") if p.relative_to(MODULES).parts[0].startswith(("androidx.", "org.jetbrains.kotlinx", "org.jetbrains/annotations"))]
    aars = latest_artifacts(".aar") + sorted((ROOT / "app/libs").glob("*.aar"))
    for index, aar in enumerate(aars):
        with zipfile.ZipFile(aar) as archive:
            for member in sorted(archive.namelist()):
                if member == "classes.jar" or (member.startswith("libs/") and member.endswith(".jar")):
                    jar = extracted / f"{index:03d}-{aar.stem}-{Path(member).name}"
                    jar.write_bytes(archive.read(member))
                    cp.append(jar)
    names = set()
    for jar in cp:
        with zipfile.ZipFile(jar) as archive:
            names.update(archive.namelist())
    for required in ("android/app/Activity.class", "android/media/MediaPlayer.class",
                     "androidx/compose/runtime/Composer.class", "androidx/compose/foundation/layout/ColumnKt.class",
                     "top/yukonga/miuix/kmp/basic/TextKt.class", "top/yukonga/miuix/kmp/basic/SliderKt.class"):
        if required not in names:
            raise SystemExit(f"missing real dependency bytecode: {required}")
    sources = [*work.glob("*.kt"), *MUSIC.glob("*.kt"),
               ROOT / "app/src/main/java/t/mma/hooks/items/chatinputmenu/TiantianMusicLinks.kt",
               ROOT / "app/src/modern/java/de/robv/android/xposed/XC_MethodHook.java",
               UI / "TiantianMusicDialog.kt"]
    command = [JAVA, "-Xmx768m", "-Dfile.encoding=UTF-8", "-cp", str(LIB / "*"),
               "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-jvm-target", "17", "-no-stdlib", "-no-reflect",
               f"-Xplugin={PLUGIN}", "-classpath", os.pathsep.join(map(str, cp)), "-d", str(classes),
               *map(str, sources)]
    subprocess.run(command, cwd=ROOT, check=True, timeout=180)
    print("PASS complete music dialog/processor/leases/picker/HTTPS validator: real SDK36 Android lifecycle/media APIs + Compose compiler + Miuix Text/Slider; only module/JNI/hook edges stubbed; no Gradle/APK/R8/device test")
