"""Keep the 8.0.78/8.0.80 audit matrix aligned with FeatureRegistry."""
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
registry = (ROOT / "app/src/main/java/t/mma/hooks/core/FeatureRegistry.kt").read_text(encoding="utf-8")
audit = (ROOT / "docs/WECHAT_8080_COMPATIBILITY_AUDIT.md").read_text(encoding="utf-8")

factory = registry.split("fun createDefaultManager()", 1)[1]
registered = len(re.findall(r"\.register\(", factory))
rows = [int(value) for value in re.findall(r"^\| (\d+) ", audit, re.MULTILINE)]
assert registered == 125, f"FeatureRegistry count changed: {registered}; review and update audit"
assert rows == list(range(1, registered + 1)), f"audit rows do not match registry: {rows}"

heading = re.search(r"^## (\d+) 项注册映射.*$", audit, re.MULTILINE)
assert heading and int(heading.group(1)) == registered, "audit heading does not match registry"
table = audit[heading.end():].split("## 注册表外的版本门控候选", 1)[0]
for row in table.splitlines():
    if not re.match(r"^\| \d+ `", row):
        continue
    assert any(category in row for category in (
        "本地", "设置/API", "双版 ABI", "80 静态 ABI", "共享 API", "需80 profile", "未核实"
    )), row

# Stable audit numbers are intentionally independent of installation order.
# Check each newly added row against both its actual class and registration.
new_features = {
    118: "conversationlistbeauty/ConversationListBeautyFeature",
    119: "groupautomute/GroupAutoMuteFeature",
    120: "messagemenuaggregate/MessageMenuAggregateFeature",
    121: "chatinputmenu/ChatInputMenuFeature",
    122: "globalprioritypin/GlobalPriorityPinFeature",
    123: "sendcardvoice/SendCardVoiceFeature",
    124: "dpioverride/DpiOverrideFeature",
    125: "askxiaowei/AskXiaoweiFeature",
}
for number, feature in new_features.items():
    feature_class = feature.rsplit("/", 1)[1]
    registrations = re.findall(r"\.register\((?:[\w]+\.)*" + feature_class + r"\(\)\)", factory)
    assert len(registrations) == 1, f"expected one registration for {feature_class}"
    row = next(line for line in table.splitlines() if line.startswith(f"| {number} `"))
    assert f"hooks/items/{feature}`" in row, f"wrong audit mapping for {feature_class}"
    assert (ROOT / f"app/src/main/java/t/mma/hooks/items/{feature}.kt").is_file(), feature

print(f"PASS compatibility audit covers all {registered} FeatureRegistry entries exactly once")
