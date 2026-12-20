"""Compile the complete production renderer with SDK, then run it with recording JVM Android fakes.

No Gradle and no generated implementation copy. Project services/Xposed are test stubs;
the second compile replaces only Android platform classes to execute Canvas assertions.
"""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
FIXTURE = ROOT / "scripts/tests/mention_capsule"
ITEMS = ROOT / "app/src/main/java/t/mma/hooks/items/mentionhighlight"
MODEL = ROOT / "app/src/main/java/t/mma/hooks/api/model"
TOOLCHAIN = ROOT.parent / ".toolchain"
ANDROID_JAR = Path(os.environ.get("ANDROID_JAR", str(TOOLCHAIN / "android-sdk/platforms/android-36/android.jar")))
KOTLIN_LIBS = Path(os.environ.get("KOTLIN_LIB_DIR", ""))
search_roots = [p for p in (KOTLIN_LIBS, TOOLCHAIN) if str(p) not in ("", ".") and p.exists()]

def find_jar(pattern):
    return next(p for root in search_roots for p in root.rglob(pattern))

java = os.environ.get("JAVA", shutil.which("java") or str(TOOLCHAIN / "jdk-21.0.13+9/bin/java.exe"))
javac = os.environ.get("JAVAC", shutil.which("javac") or str(Path(java).with_name("javac.exe")))
compiler = find_jar("kotlin-compiler-embeddable-*.jar")
stdlib = find_jar("kotlin-stdlib-[0-9]*.jar")
compiler_cp = os.pathsep.join(map(str, (compiler, stdlib, find_jar("kotlin-reflect-*.jar"),
    find_jar("annotations-*.jar"), find_jar("trove4j-*.jar"), find_jar("kotlinx-coroutines-core-jvm-*.jar"))))
sources = [ITEMS / name for name in ("MentionHighlightFeature.kt", "MentionHighlightSettings.kt",
    "MentionBindingLookup.kt", "MentionHighlightScope.kt")]
sources += [MODEL / name for name in ("WeChatMessage.kt", "WeChatMessageTypes.kt", "WeChatParsedMessage.kt")]
sources += [p for p in FIXTURE.glob("*.kt") if p.name != "Main.kt"]

def compile_kotlin(out, platform, extra=()):
    subprocess.run([java, "-Xmx512m", "-cp", compiler_cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
        "-no-stdlib", "-no-reflect", "-classpath", os.pathsep.join((str(platform), str(stdlib))),
        "-d", str(out), *map(str, sources), *map(str, extra)], check=True, timeout=120)

feature = (ITEMS / "MentionHighlightFeature.kt").read_text(encoding="utf-8")
page = (ROOT / "app/src/main/java/t/mma/ui/miuix/MentionExtensionMiuixPage.kt").read_text(encoding="utf-8")
assert "ReplacementSpan" not in feature
assert feature.count("applyCapsuleBackground(builder, at, end,") == 2
assert 'val cacheSpec = "$colorSpec|$capsuleColorSpec"' in feature
assert "entryEnd > text.length" in feature
assert "maxOf(range.start, entryStart) >= minOf(range.end, entryEnd)" in feature
assert "as? ProfileSpan ?: continue" in feature
assert "canvas.restoreToCount(saveCount)" in feature
assert "drawMentionCapsulesSafely(view, canvas)" in feature
assert "!classes.any { it.isInstance(view) } || !enterCapsuleDraw(view)" in feature
assert 'version?.versionName() == "8.0.78" && version.versionCode() == 3180L' in feature
install = feature.split('fun install(): Boolean {', 1)[1].split('private fun installCapsuleDrawHooks', 1)[0]
assert 'versionName()' not in install and 'versionCode()' not in install
assert install.index('hook(method, touchHook)') < install.index('if (installed && supportsCapsules) installCapsuleDrawHooks(classes)')
assert 'ColorPickerRow(\n                            "昵称胶囊背景色"' in page
assert 'valueRange = 0f..100f' in page and "capsuleOpacity" in page

with tempfile.TemporaryDirectory(prefix=".tmp-", dir=FIXTURE) as work:
    work = Path(work)
    sdk_classes = work / "sdk.jar"
    compile_kotlin(sdk_classes, ANDROID_JAR)
    print("PASS complete production MentionHighlightFeature + settings/model/scope compile with Android SDK", flush=True)
    fake_classes = work / "android-fakes"
    fake_classes.mkdir()
    subprocess.run([javac, "-encoding", "UTF-8", "-d", str(fake_classes),
        *map(str, (FIXTURE / "android").rglob("*.java"))], check=True, timeout=60)
    runtime_classes = work / "runtime.jar"
    compile_kotlin(runtime_classes, fake_classes, (FIXTURE / "Main.kt",))
    subprocess.run([java, "-cp", os.pathsep.join(map(str, (runtime_classes, fake_classes, stdlib))),
        "MainKt"], check=True, timeout=30)

print("PASS capsule production SDK compile + recording-Canvas JVM regression; device rendering remains separate")
