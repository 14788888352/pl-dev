"""Static regression checks for the maximum-quality audio policy."""
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
SILK = ROOT / "app/src/main/cpp/silk_codec/silk_codec.cpp"
DEFINE = ROOT / "app/src/main/cpp/silk_codec/silk/src/SKP_Silk_define.h"
TABLES = ROOT / "app/src/main/cpp/silk_codec/silk/src/SKP_Silk_tables_other.c"
BUILD = ROOT / "scripts/build_silk_native.sh"
WORKFLOW = ROOT / ".github/workflows/android-single.yml"


def main():
    silk = SILK.read_text(encoding="utf-8")
    define = DEFINE.read_text(encoding="utf-8")
    tables = TABLES.read_text(encoding="utf-8")
    build = BUILD.read_text(encoding="utf-8")
    workflow = WORKFLOW.read_text(encoding="utf-8")

    assert silk.count("encCtrl.bitRate = SILK_BIT_RATE;") == 5
    assert silk.count("encCtrl.complexity = SILK_COMPLEXITY;") == 5
    assert "#define SILK_BIT_RATE 100000" in silk
    assert "#define SILK_COMPLEXITY 2" in silk
    assert "#define SILK_USE_DTX 0" in silk
    assert "#define SILK_USE_IN_BAND_FEC 0" in silk
    assert "#define MAX_TARGET_RATE_BPS                     100000" in define
    assert tables.count("MAX_TARGET_RATE_BPS") == 4
    assert "APP_ABI='arm64-v8a armeabi-v7a'" in build
    android_mk = (ROOT / "app/src/main/cpp/silk_codec/Android.mk").read_text()
    assert "-Wl,-z,max-page-size=16384" in android_mk
    assert "scripts/build_silk_native.sh" in workflow
    print("PASS maximum SILK quality policy and reproducible dual-ARM build checks")


if __name__ == "__main__":
    main()
