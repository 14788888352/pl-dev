"""Keep the 8.0.78/8.0.80 audit matrix aligned with FeatureRegistry."""
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
registry = (ROOT / "app/src/main/java/t/mma/hooks/core/FeatureRegistry.kt").read_text(encoding="utf-8")
audit = (ROOT / "docs/WECHAT_8080_COMPATIBILITY_AUDIT.md").read_text(encoding="utf-8")

factory = registry.split("fun createDefaultManager()", 1)[1]
registered = len(re.findall(r"\.register\(", factory))
rows = [int(value) for value in re.findall(r"^\| (\d+) ", audit, re.MULTILINE)]
assert registered == 117, f"FeatureRegistry count changed: {registered}; review and update audit"
assert rows == list(range(1, registered + 1)), f"audit rows do not match registry: {rows}"

table = audit.split("## 117 项注册映射", 1)[1].split("## 优先级与限制", 1)[0]
for row in table.splitlines():
    if not re.match(r"^\| \d+ `", row):
        continue
    assert any(category in row for category in ("本地", "设置/API", "双版 ABI", "需80 profile", "未核实")), row

print(f"PASS compatibility audit covers all {registered} FeatureRegistry entries exactly once")
