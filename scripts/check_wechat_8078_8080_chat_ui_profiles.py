#!/usr/bin/env python3
"""Check the two verified APK resource/class profile contracts without Gradle."""
from __future__ import annotations
import argparse
from pathlib import Path
import zipfile

ROOT = Path(__file__).resolve().parents[1]
RESOURCE_NAMES = (
    "ei", "odk", "bki", "ssr", "bm2", "bm4", "actionbar_up_indicator",
    "obn", "obr", "coy", "fq", "cm", "nwr", "actionbar_setting_icon",
    "actionbar_icon_dark_more",
)
CLASS_DESCRIPTORS = (
    b"com/tencent/mm/ui/conversation/ConvBoxServiceConversationUI",
    b"com/tencent/mm/ui/HomeUI",
    b"com/tencent/mm/pluginsdk/ui/chat/ChattingUILayout",
    b"com/tencent/mm/pluginsdk/ui/chat/ChattingContent",
)


def archive_data(path: Path, name: str) -> bytes:
    with zipfile.ZipFile(path) as archive:
        return archive.read(name)


def check_apk(label: str, path: Path) -> None:
    resources = archive_data(path, "resources.arsc")
    dex = b"".join(
        data for entry, data in (
            (name, archive_data(path, name))
            for name in zipfile.ZipFile(path).namelist()
            if name.startswith("classes") and name.endswith(".dex")
        )
    )
    missing_resources = [name for name in RESOURCE_NAMES if name.encode() not in resources]
    missing_classes = [name.decode() for name in CLASS_DESCRIPTORS if name not in dex]
    assert not missing_resources, f"{label}: missing resources {missing_resources}"
    assert not missing_classes, f"{label}: missing classes {missing_classes}"
    print(f"PASS {label}: {len(RESOURCE_NAMES)} resource names and {len(CLASS_DESCRIPTORS)} host classes")


def check_sources() -> None:
    folded = (ROOT / "app/src/main/java/t/mma/hooks/items/foldedheader/FoldedHeaderHostProfile.kt").read_text(encoding="utf-8")
    toolbar = (ROOT / "app/src/main/java/t/mma/hooks/items/chattoolbar/ChatToolbarNewMessagePosition.kt").read_text(encoding="utf-8")
    capsule = (ROOT / "app/src/main/java/t/mma/hooks/items/floatingchat/FloatingChatHeaderCapsule.kt").read_text(encoding="utf-8")
    assert 'WX_8078("8.0.78", 3180L' in folded and 'WX_8080("8.0.80", 3220L' in folded
    assert 'homeWriterName: String?' in folded and 'WX_8078("8.0.78", 3180L, "ei", "odk", "s")' in folded
    assert 'WX_8080("8.0.80", 3220L, "ei", "odk", "v")' in folded
    assert 'WX_8078("8.0.78", 3180L' in toolbar and 'WX_8080("8.0.80", 3220L' in toolbar
    assert 'WX_8078("8.0.78", 3180L' in capsule and 'WX_8080("8.0.80", 3220L' in capsule
    assert 'fun supportsHost(): Boolean = hostProfile() != null' in capsule
    print("PASS source profiles: folded writer gate, quote resource profile, capsule dual-version gate")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--apk-8078", type=Path, default=Path(r"C:\Users\Administrator\AppData\Local\Temp\wx8078-analysis.apk"))
    parser.add_argument("--apk-8080", type=Path, default=Path(r"C:\Users\Administrator\AppData\Local\Temp\微信8.0.80.apk"))
    args = parser.parse_args()
    check_apk("8.0.78/3180", args.apk_8078)
    check_apk("8.0.80/3220", args.apk_8080)
    check_sources()
