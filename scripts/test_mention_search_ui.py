"""Check both mention entries share the search-aware production MemberPage.

This is an explicit Kotlin source-wiring regression test, not a rendered UI or
Compose compilation test. Execute test_mention_selection_policy.py separately
for the unchanged production Kotlin filter and selection policy bodies.
No Gradle, Android runtime, network access or device messages are used.
"""
from __future__ import annotations

import hashlib
import json
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "app/src/main/java/t/mma"
SOURCES = {
    "dialogs": MAIN / "ui/miuix/MentionSelectionDialogs.kt",
    "anonymous": MAIN / "hooks/items/hiddenat/HiddenAtComposerRuntime.kt",
    "emoji": MAIN / "hooks/items/emojiat/EmojiAtRuntime.kt",
}


def balanced(text: str, opening: int, left: str, right: str) -> str:
    """Return a balanced source fragment, ignoring quoted strings and comments."""
    if text[opening] != left:
        raise ValueError(f"Expected {left!r} at {opening}")
    depth = 0
    pos = opening
    quote = ""
    while pos < len(text):
        if quote:
            if text[pos] == "\\":
                pos += 2
                continue
            if text.startswith(quote, pos):
                pos += len(quote)
                quote = ""
                continue
        elif text.startswith("//", pos):
            end = text.find("\n", pos)
            pos = len(text) if end < 0 else end
            continue
        elif text.startswith("/*", pos):
            end = text.find("*/", pos + 2)
            if end < 0:
                raise ValueError("Unterminated source comment")
            pos = end + 2
            continue
        elif text.startswith('"""', pos):
            quote = '"""'
            pos += 3
            continue
        elif text[pos] in ('"', "'"):
            quote = text[pos]
        elif text[pos] == left:
            depth += 1
        elif text[pos] == right:
            depth -= 1
            if depth == 0:
                return text[opening:pos + 1]
        pos += 1
    raise ValueError(f"Unterminated source fragment: {text[opening:opening + 80]}")


def function(text: str, name: str) -> str:
    declaration = re.search(r"\bfun\s+" + re.escape(name) + r"\s*\(", text)
    if declaration is None:
        raise ValueError(f"Production function missing: {name}")
    signature = balanced(text, text.index("(", declaration.start()), "(", ")")
    opening = text.index("{", declaration.start() + len(declaration.group()) - 1 + len(signature))
    return text[declaration.start():opening] + balanced(text, opening, "{", "}")


def lambda_argument(text: str, name: str) -> str:
    match = re.search(r"\b" + re.escape(name) + r"\s*=\s*(\{)", text)
    if match is None:
        raise ValueError(f"Production lambda missing: {name}")
    return balanced(text, match.start(1), "{", "}")


def main() -> None:
    snapshots = {name: path.read_bytes() for name, path in SOURCES.items()}
    texts = {name: data.decode("utf-8") for name, data in snapshots.items()}
    dialogs = texts["dialogs"]
    composer = function(dialogs, "Composer")
    member_dialog = function(dialogs, "MemberDialog")
    page = function(dialogs, "MemberPage")
    checks: list[str] = []

    def require(value: object, label: str) -> None:
        if not value:
            raise AssertionError(label)
        checks.append(label)
        print(f"PASS {label}", flush=True)

    require("MentionSelectionDialogs.showComposer(" in texts["anonymous"]
            and "MentionSelectionDialogs.showMembers(" in texts["emoji"],
            "anonymous and emoji runtime entries use the common mention dialogs")
    composer_entry = dialogs[dialogs.index("fun showComposer("):dialogs.index("fun showMembers(")]
    member_entry = dialogs[dialogs.index("fun showMembers("):dialogs.index("fun showEmojiChoices(")]
    require("Composer(" in composer_entry and "MemberDialog(" in member_entry,
            "public entries dispatch to Composer and MemberDialog")
    require(len(re.findall(r"\bMemberPage\s*\(", composer)) == 1
            and len(re.findall(r"\bMemberPage\s*\(", member_dialog)) == 1
            and len(re.findall(r"\bfun\s+MemberPage\s*\(", dialogs)) == 1,
            "both entries render exactly one shared MemberPage implementation")
    require(re.search(r"onAll\s*:\s*\(\s*List<Member>\s*\)\s*->\s*Unit", page),
            "MemberPage onAll accepts the visible member range")
    require(re.search(r'var\s+query\s+by\s+remember\s*\{\s*mutableStateOf\(""\)\s*\}', page)
            and not re.search(r"\bquery\b", composer + member_dialog),
            "query state is remembered locally and independently from both selection owners")
    require(re.search(r"val\s+visibleMembers\s*=\s*remember\(\s*members\s*,\s*query\s*\)\s*"
                      r"\{\s*filterMembers\(\s*members\s*,\s*query\s*\)\s*\}", page),
            "visibleMembers recomputes from the complete stable roster and query only")
    require(not re.search(r"\b(?:selected|pending)\s*=(?!=)", page)
            and "orderedMembers(" not in page
            and not re.search(r"\b(?:sorted|sortedBy|sortedWith|sortedByDescending)\s*\(", page),
            "filtering neither resets selections nor reorders members after toggles")

    field_start = page.index("BasicTextField(") + len("BasicTextField")
    search_field = balanced(page, field_start, "(", ")")
    edit_query = lambda_argument(search_field, "onValueChange")
    require(re.search(r"\bvalue\s*=\s*query\b", search_field)
            and re.search(r"\bsingleLine\s*=\s*true\b", search_field)
            and re.search(r"\bquery\s*=\s*it\b", edit_query)
            and not re.search(r"\b(?:selected|pending|members)\s*=(?!=)|\bon(?:All|Toggle)\s*\(", edit_query),
            "single-line search input updates query without changing any selection")
    require(page.index("BasicTextField(") < page.index("LazyColumn(")
            and re.search(r'Pill\("清空",\s*\{\s*query\s*=\s*""\s*\}', page),
            "search input appears above the list and clear only resets query")
    require(re.search(r"val\s+(\w+)\s*=\s*canClearAll\(\s*visibleMembers\s*,\s*selected\s*\)", page)
            and re.search(r'Pill\(if\s*\(allSelected\)\s*"取消全选"\s*else\s*"全选"', page),
            "all/clear button label uses the production visible-range canClearAll policy")
    require(re.search(r"\bonAll\(\s*visibleMembers\s*\)", page)
            and re.search(r"enabled\s*=\s*!loading\s*&&\s*!failed\s*&&\s*visibleMembers\.isNotEmpty\(\)", page),
            "all/clear dispatches only visibleMembers and is disabled for zero results")
    require(re.search(r"\bitems\(\s*visibleMembers\s*,\s*key\s*=\s*\{\s*it\.id\s*\}", page)
            and not re.search(r"\bitems\(\s*members\b", page)
            and "onToggle(member)" in page,
            "list items use visibleMembers with stable ID keys and unchanged single toggle")

    for name, owner, selection in (("anonymous", composer, "pending"),
                                    ("emoji", member_dialog, "selected")):
        callback = lambda_argument(owner, "onAll")
        parameter = re.match(r"\{\s*(\w+)\s*->", callback)
        require(parameter is not None
                and re.search(r"\ball\(\s*" + re.escape(parameter.group(1)) + r"\s*,\s*"
                              + selection + r"\s*\)", callback)
                and not re.search(r"\ball\(\s*members\s*,", callback),
                f"{name} onAll forwards its visible range and session-wide {selection}")
    require(re.search(r"visibleMembers\.isEmpty\(\).*?Text\(\"未找到匹配成员\"", page)
            and "${visibleMembers.size}" in page and "${selected.size}" in page,
            "empty search results and visible/total selection counts have dedicated source wiring")
    require("LocalMentionDialogMaxHeight.current" in page and ".imePadding()" not in page
            and "AnchoredMentionDialog(activity, anchor" in composer and "AnchoredMentionDialog(activity, anchor" in member_dialog
            and "rememberLazyListState()" in page
            and re.search(r"LaunchedEffect\(\s*query\s*\)\s*\{\s*\w+\.scrollToItem\(0\)\s*\}", page),
            "search uses the anchored shell single keyboard budget and query changes reset list position")

    after = {name: path.read_bytes() for name, path in SOURCES.items()}
    require(snapshots == after, "production sources remain unchanged during UI source checks")
    report = ROOT / "build/reports/mention-search-ui"
    report.mkdir(parents=True, exist_ok=True)
    evidence = {
        "check_kind": "production Kotlin source wiring (not rendered UI)",
        "checks": checks,
        "check_count": len(checks),
        "sources_sha256": {str(SOURCES[name].relative_to(ROOT)): hashlib.sha256(data).hexdigest()
                           for name, data in snapshots.items()},
        "production_sources_unchanged": snapshots == after,
        "gradle_invoked": False,
        "network_downloads": False,
        "device_tested": False,
    }
    (report / "result.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n",
                                       encoding="utf-8")
    print(f"PASS mention search UI source wiring: {len(checks)} checks", flush=True)
    print(f"Evidence: {report}", flush=True)


if __name__ == "__main__":
    main()
