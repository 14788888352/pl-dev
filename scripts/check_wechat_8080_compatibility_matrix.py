"""Keep the 8.0.78/8.0.80 audit matrix aligned with FeatureRegistry."""
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
registry = (ROOT / "app/src/main/java/t/mma/hooks/core/FeatureRegistry.kt").read_text(encoding="utf-8")
audit = (ROOT / "docs/WECHAT_8080_COMPATIBILITY_AUDIT.md").read_text(encoding="utf-8")

factory = registry.split("fun createDefaultManager()", 1)[1]
registered = len(re.findall(r"\.register\(", factory))
assert registered == 127, f"FeatureRegistry count changed: {registered}; review and update audit"
assert f"当前注册表有 {registered} 个" in audit, "audit summary does not match registry"
assert f"另有 {registered - 2} 个功能项" in audit, "audit feature count excludes two base entries"

heading = re.search(r"^## (\d+) 项注册映射.*$", audit, re.MULTILINE)
assert heading and int(heading.group(1)) == registered, "audit heading does not match registry"
table = audit[heading.end():].split("## 注册表外的版本门控候选", 1)[0]
classes = re.findall(r"\.register\((?:\w+\.)*(\w+)\(\)\)", factory)
assert len(set(classes)) == registered, "duplicate or unrecognized FeatureRegistry entry"
entries = {}
for row in table.splitlines():
    number = re.match(r"^\| (\d+) ", row)
    if not number:
        continue
    index = int(number.group(1))
    assert index == len(entries) + 1, f"unexpected audit number: {index}"
    entry = re.match(r"`(hooks/[\w/]+)`", row.split("|", 4)[3].strip())
    assert entry, f"missing registration class: {row}"
    entries[index] = entry.group(1)
    assert any(category in row for category in (
        "本地", "设置/API", "双版 ABI", "80 静态 ABI", "共享 API", "需80 profile", "未核实"
    )), row
assert len(entries) == registered, f"expected {registered} audit rows, found {len(entries)}"
audited = {path.rsplit("/", 1)[-1] for path in entries.values()}
assert audited == set(classes), f"audit/registry differences: {audited ^ set(classes)}"

# Stable audit numbers are intentionally independent of installation order.
# The long-press entry belongs to the existing Quote AI row, not a new feature.
pinned_features = {
    11: "monetengine/MonetEngineFeature",
    65: "quoteai/QuoteAiFeature",
    118: "conversationlistbeauty/ConversationListBeautyFeature",
    119: "groupautomute/GroupAutoMuteFeature",
    120: "messagemenuaggregate/MessageMenuAggregateFeature",
    121: "chatinputmenu/ChatInputMenuFeature",
    122: "globalprioritypin/GlobalPriorityPinFeature",
    123: "sendcardvoice/SendCardVoiceFeature",
    124: "dpioverride/DpiOverrideFeature",
    125: "globalbackground/GlobalBackgroundFeature",
    126: "globalbackground/DisableChatBackgroundDimmingFeature",
    127: "floatingfooter/FloatingFooterFeature",
}
for number, feature in pinned_features.items():
    assert entries[number] == f"hooks/items/{feature}", f"wrong audit mapping for {feature}"
    assert (ROOT / f"app/src/main/java/t/mma/hooks/items/{feature}.kt").is_file(), feature

print(f"PASS compatibility audit covers all {registered} FeatureRegistry entries exactly once")
