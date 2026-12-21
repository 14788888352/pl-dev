"""Type-check the verbatim production switch palette with real Miuix/Compose/SDK.

Uses prepare_monet_regression_deps.py's jars, K2 and the matching Compose plugin.
No Android/Compose/Miuix API is stubbed, and no Gradle or device is invoked.
This is a compilation check, not a rendered light/dark/device acceptance test.
"""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile
from zipfile import ZipFile

from check_group_bar_sdk import jar


ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT.parent / ".toolchain"


def main():
    home = os.environ.get("JAVA_HOME")
    executable = "java.exe" if os.name == "nt" else "java"
    java = os.environ.get("JAVA") or (str(Path(home) / "bin" / executable) if home else shutil.which("java"))
    if not java:
        raise RuntimeError("Set JAVA_HOME or JAVA to the test JDK")
    libs = Path(os.environ.get("KOTLIN_LIB_DIR", TOOLS / "folded-kotlin"))
    deps = Path(os.environ.get("MONET_TEST_DEPS", "/tmp/hchat-monet-regression"))
    sdk = Path(os.environ.get("ANDROID_JAR", TOOLS / "android-sdk/platforms/android-36/android.jar"))
    with ZipFile(sdk) as archive:
        archive.getinfo("android/os/Build$VERSION_CODES_FULL.class")
    miuix = Path(os.environ["MIUIX_JAR"]) if os.environ.get("MIUIX_JAR") else jar(deps, "miuix-android")
    with ZipFile(miuix) as archive:
        archive.getinfo("top/yukonga/miuix/kmp/basic/SwitchDefaults.class")
        archive.getinfo("top/yukonga/miuix/kmp/basic/SwitchColors.class")
    cp = [sdk, jar(libs, "kotlin-stdlib"), miuix]
    cp += [jar(deps, name) for name in (
        "annotation-jvm", "collection-jvm", "runtime-android", "runtime-annotation-android",
        "ui-android", "ui-unit-android", "ui-util-android", "ui-graphics-android",
        "ui-geometry-android", "ui-text-android", "animation-android", "animation-core-android",
        "foundation-android", "foundation-layout-android",
    )]
    cp.append(Path(os.environ["COROUTINES_JAR"]) if os.environ.get("COROUTINES_JAR") else jar(libs, "kotlinx-coroutines-core-jvm"))
    plugin = jar(deps, "kotlin-compose-compiler-plugin-embeddable")
    source = (ROOT / "app/src/main/java/t/mma/ui/miuix/MiuixSettingsPagePart02.kt").read_text(encoding="utf-8")
    start = source.index("@Composable\ninternal fun HchatSwitchColors()")
    end = source.index("\n@OptIn(ExperimentalAnimationApi::class)", start)
    palette = source[start:end]
    probe = "\n".join((
        "package t.mma.ui.miuix",
        "import androidx.compose.runtime.Composable",
        "import top.yukonga.miuix.kmp.basic.Switch",
        "import top.yukonga.miuix.kmp.basic.SwitchColors",
        "import top.yukonga.miuix.kmp.basic.SwitchDefaults",
        "import top.yukonga.miuix.kmp.theme.MiuixTheme",
        palette,
        "@Composable internal fun PaletteAbiProbe(checked:Boolean, enabled:Boolean, change:(Boolean)->Unit) {",
        "    val colors:SwitchColors = HchatSwitchColors()",
        "    Switch(checked = checked, enabled = enabled, onCheckedChange = change, colors = colors)",
        "}",
        "",
    ))
    with tempfile.TemporaryDirectory(prefix="settings-switch-sdk-", dir=os.environ.get("HCHAT_TEST_TMP")) as temp:
        work = Path(temp)
        path = work / "SwitchProbe.kt"
        path.write_text(probe, encoding="utf-8")
        output = work / "classes"
        output.mkdir()
        subprocess.run([
            java, "-Dfile.encoding=UTF-8", "-Xmx512m", "-cp", str(libs / "*"),
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
            "-jvm-target", "17", f"-Xplugin={plugin}", "-classpath", os.pathsep.join(map(str, cp)),
            "-d", str(output), str(path),
        ], check=True, timeout=150)
        assert (output / "t/mma/ui/miuix/SwitchProbeKt.class").is_file()
    print("PASS verbatim HchatSwitchColors and enabled/checked caller: real Miuix 0.8.8 + Compose K2 + Android 36 SDK")


if __name__ == "__main__":
    main()
