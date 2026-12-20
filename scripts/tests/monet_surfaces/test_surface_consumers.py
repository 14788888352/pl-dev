"""Static regression checks for WeKit 1970 Monet surface consumers.

Run from the Hchat checkout with:
    python scripts/tests/monet_surfaces/test_surface_consumers.py
"""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]


def source(relative: str) -> str:
    path = ROOT / relative
    if not path.is_file():
        raise AssertionError(f"missing source: {relative}")
    return path.read_text(encoding="utf-8")


def require(text: str, needle: str, label: str) -> None:
    if needle not in text:
        raise AssertionError(f"{label}: missing {needle!r}")


def main() -> None:
    list_ui = source(
        "app/src/main/java/t/mma/hooks/items/conversationlistbeauty/"
        "ConversationListBeautyFeature.kt"
    )
    group_bar = source("app/src/main/java/t/mma/hooks/items/groupbar/GroupBarRuntime.kt")
    fab = source("app/src/main/java/t/mma/hooks/items/floatingshortcut/FloatingShortcutRuntime.kt")
    sdk = source("scripts/check_group_bar_sdk.py")

    # Conversation islands use the exact 1970 mapping, while the non-island unread
    # tint remains the reference's 0x14/0x24 alpha split.
    for token in ("MonetSurfaces.current(night)", "monet.primaryContainer", "monet.surface",
                  "ColorDrawable(monet.page)", "monet?.divider", "0x24000000", "0x14000000"):
        require(list_ui, token, "conversation list")

    # Group tabs are page-flat or surface glass, retain the Hchat transparency
    # preference, and use the generated primary for selection.
    for token in ("MonetSurfaces.current(dark)", "monet.page", "monet.surface",
                  "monet?.primary", "0.55f", "0.58f"):
        require(group_bar, token, "group bar")

    # Main/sub/label FAB defaults are surfaceHigh + primary, but non-empty stored
    # color strings still win over Monet defaults.
    for token in ("MonetSurfaces.current(isDark(context))", "monet?.surfaceHigh", "?.primary",
                  "KEY_BUBBLE_COLOR, null", "KEY_ACTION_COLOR, null", "KEY_LABEL_COLOR, null",
                  "KEY_LABEL_BACKGROUND_COLOR, null"):
        require(fab, token, "floating shortcut")

    require(sdk, "MonetSurfaces.kt", "group-bar SDK test")
    require(sdk, "ComposeRuntime.kt", "group-bar SDK test")
    print("PASS Monet 1970 surface consumer wiring: list, group bar, floating shortcut, SDK fixture")


if __name__ == "__main__":
    main()
