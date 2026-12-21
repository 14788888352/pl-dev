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
    tabs = source("app/src/main/java/t/mma/hooks/items/groupbar/ConversationGroupTabs.kt")
    fab = source("app/src/main/java/t/mma/hooks/items/floatingshortcut/FloatingShortcutRuntime.kt")
    sdk = source("scripts/check_group_bar_sdk.py")

    # The native list observes palette changes outside Compose. Recycled islands
    # update existing drawables; non-island rows only get a translucent unread tint.
    for token in ("palette.observeReads(this, paletteChanged) { MonetSurfaces.current(false) }",
                  "palette.stop()", "val monet = MonetSurfaces.current(night)",
                  "accent = monet?.primary?.and(0x00ffffff) ?: 0x3CB371",
                  "ColorDrawable(accent or if (night) 0x24000000 else 0x14000000)",
                  "island.update(night, monet, shape, unread, settings.hideDividers)",
                  "page.color = monet?.page ?: if (night)", "paintFooters(container, island.page.color)",
                  "unread && monet != null -> monet.primaryContainer", "monet != null -> monet.surface",
                  "shape.last || hide -> Color.TRANSPARENT", "monet != null -> monet.divider"):
        require(list_ui, token, "conversation list")

    # The host supplies the Material palette and passes both the full-width page
    # and the optional glass color to the separate Compose tab implementation.
    for token in ("val monet = MonetSurfaces.current(dark)", "primary = monet?.primary?.let(::Color) ?: palette.primary",
                  "background = if (monet == null) palette.background else Color(monet.page)",
                  "surface = if (monet == null) palette.surface else Color(monet.surface)",
                  "MaterialTheme(colorScheme = colors)", "tabs.ConversationTabs(",
                  "containerColor = colors.background", "monetSurface = monet?.surface?.let(::Color)"):
        require(group_bar, token, "group bar")
    for token in ("if (capsuleStyle) Color.Transparent else containerColor",
                  "if (darkTheme) (monetSurface ?: Color(0xFF1C1C1E)).copy(alpha = 0.55f)",
                  "else (monetSurface ?: Color.White).copy(alpha = 0.58f)",
                  "drawRect(glassTint)", "Modifier.background(glassTint, CircleShape)", ".then(glassSurface)",
                  "Modifier.background(containerColor)", "containerColor = tabContainerColor",
                  "MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)",
                  "if (selected) MaterialTheme.colorScheme.primary",
                  "labelText(MaterialTheme.colorScheme.primary, Modifier.clipToPill(pillMask))"):
        require(tabs, token, "conversation group tabs")

    # Main/sub/label FAB defaults are surfaceHigh + primary, but non-empty stored
    # color strings still win over Monet defaults.
    for token in ("parseColorSpec(custom, monet?.surfaceHigh ?: Color.WHITE)",
                  "MonetSurfaces.current(isDark(context))?.surfaceHigh",
                  "MonetSurfaces.current(isDark(context))?.primary ?: contrastColor(background)",
                  "KEY_BUBBLE_COLOR, null", "KEY_ACTION_COLOR, null", "KEY_LABEL_COLOR, null",
                  "KEY_LABEL_BACKGROUND_COLOR, null", "if (value.isBlank()) return intArrayOf(fallback)"):
        require(fab, token, "floating shortcut")

    # The SDK regression must compile the actual Compose surface and host bridge,
    # not an Android-only subset with replacement mutableStateOf declarations.
    for token in ("kotlin-compose-compiler-plugin-embeddable", "-Xplugin=", "runtime-android", "material3-android",
                  "hooks/items/groupbar", "ConversationListViewBridge.kt", "MonetSurfaces.kt",
                  "GroupBarDialogs.kt", "ViewBackdrop.kt"):
        require(sdk, token, "group-bar SDK test")
    if "package androidx.compose.runtime" in sdk:
        raise AssertionError("group-bar SDK test must use the real Compose runtime")
    print("PASS Monet 1970 surface consumer wiring: list, group bar, floating shortcut, SDK fixture")


if __name__ == "__main__":
    main()
