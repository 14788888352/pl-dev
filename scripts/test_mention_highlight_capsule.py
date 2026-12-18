"""Compile actual mention capsule settings helpers and verify render wiring without Gradle."""
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SETTINGS = ROOT / "app/src/main/java/t/mma/hooks/items/mentionhighlight/MentionHighlightSettings.kt"
FEATURE = ROOT / "app/src/main/java/t/mma/hooks/items/mentionhighlight/MentionHighlightFeature.kt"
PAGE = ROOT / "app/src/main/java/t/mma/ui/miuix/MentionExtensionMiuixPage.kt"
WORKFLOW = ROOT / ".github/workflows/android-single.yml"
TOOLCHAIN = ROOT.parent / ".toolchain"
ANDROID_JAR = TOOLCHAIN / "android-sdk/platforms/android-36/android.jar"
compiler = next(TOOLCHAIN.glob("**/kotlin-compiler-embeddable-2.4.0.jar"))
stdlib = next(TOOLCHAIN.glob("**/kotlin-stdlib-2.4.0.jar"))
reflect = next(TOOLCHAIN.glob("**/kotlin-reflect-1.6.10.jar"))
annotations = next(TOOLCHAIN.glob("**/annotations-13.0.jar"))
trove = next(TOOLCHAIN.glob("**/trove4j-*.jar"))
coroutines = next(TOOLCHAIN.glob("**/kotlinx-coroutines-core-jvm-1.10.2.jar"))
compiler_cp = ";".join(map(str, (compiler, stdlib, reflect, annotations, trove, coroutines)))

feature = FEATURE.read_text(encoding="utf-8")
page = PAGE.read_text(encoding="utf-8")
workflow = WORKFLOW.read_text(encoding="utf-8")
assert feature.count("applyCapsuleBackground(builder, at, end,") == 2
assert 'val cacheSpec = "$colorSpec|$capsuleColorSpec"' in feature
assert "private class MentionCapsuleSpan(" in feature
assert "ReplacementSpan()" in feature
assert 'version?.versionName() != "8.0.78" || version.versionCode() != 3180L' in feature
assert 'ColorPickerRow(\n                            "昵称胶囊背景色"' in page
assert 'valueRange = 0f..100f' in page and "capsuleOpacity" in page
assert 'HCAT_SINGLE_VERSION_NAME_BASE: "6.1.8"' in workflow
assert "release/6.1.9" in workflow

with tempfile.TemporaryDirectory(dir=ROOT) as temp:
    temp = Path(temp)
    (temp / "Context.kt").write_text(
        "package android.content\nopen class Context\n", encoding="utf-8"
    )
    (temp / "Color.kt").write_text(
        """package android.graphics
object Color {
 const val RED:Int = -65536
 fun parseColor(value:String):Int {
  val hex=value.removePrefix("#")
  require(hex.length==6||hex.length==8)
  val n=hex.toLong(16)
  return if(hex.length==6) (0xff000000L or n).toInt() else n.toInt()
 }
 fun alpha(color:Int)=color ushr 24 and 255
}
""",
        encoding="utf-8",
    )
    (temp / "HchatStorage.kt").write_text(
        """package t.mma.preferences
object HchatStorage { fun preferences(context:android.content.Context,name:String)=Any() }
""",
        encoding="utf-8",
    )
    (temp / "Main.kt").write_text(
        """import t.mma.hooks.items.mentionhighlight.MentionHighlightSettings as S
fun main() {
 check(S.cleanCapsuleColor("#abcdef") == "#FFABCDEF")
 check(S.withCapsuleOpacity("#123456", 0) == "#00123456")
 check(S.withCapsuleOpacity("#123456", 50) == "#80123456")
 check(S.withCapsuleOpacity("#123456", 100) == "#FF123456")
 check(S.capsuleOpacityPercent("#22FF0000") == 13)
 check(S.parseCapsuleColor("#00123456") == 0x00123456)
 check(S.parseCapsuleColor("invalid") == S.parseCapsuleColor(S.DEFAULT_CAPSULE_COLOR))
 println("PASS capsule settings color/alpha: default, 0%, 50%, 100%, invalid fallback")
}
""",
        encoding="utf-8",
    )
    classes = temp / "classes"
    classes.mkdir()
    sources = [temp / "Context.kt", temp / "Color.kt", temp / "HchatStorage.kt", SETTINGS, temp / "Main.kt"]
    subprocess.run(
        ["java", "-cp", compiler_cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
         "-no-stdlib", "-no-reflect", "-classpath", str(stdlib), "-d", str(classes), *map(str, sources)],
        check=True,
        timeout=90,
    )
    subprocess.run(["java", "-cp", f"{classes};{stdlib}", "MainKt"], check=True, timeout=15)

    capsule_start = feature.index("    private class MentionCapsuleSpan(")
    capsule_end = feature.index("\n    companion object {", capsule_start)
    capsule_source = """package t.mma.hooks.items.mentionhighlight
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.text.style.ReplacementSpan
class CapsuleHarness {
""" + feature[capsule_start:capsule_end] + "\n}\n"
    (temp / "Capsule.kt").write_text(capsule_source, encoding="utf-8")
    capsule_classes = temp / "capsule-classes"
    capsule_classes.mkdir()
    subprocess.run(
        ["java", "-cp", compiler_cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
         "-no-stdlib", "-no-reflect", "-classpath", f"{ANDROID_JAR};{stdlib}",
         "-d", str(capsule_classes), str(temp / "Capsule.kt")],
        check=True,
        timeout=90,
    )

print("PASS per-member capsule spans, cache color invalidation, 8078-only gate and 6.1.9 workflow wiring")
