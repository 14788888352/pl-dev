"""Static ABI contract checks for the 8.0.80 auto-merge profile.

This test is deliberately source-only: APK reverse-engineering artifacts are inputs to
these exact contracts, while the production runtime remains covered by
``test_auto_merge.py``.  It does not run Gradle, build an APK, or access a device.
"""
from pathlib import Path

repo = Path(__file__).resolve().parents[1]
runtime = (repo / "app/src/main/java/t/mma/hooks/items/automerge/AutoMergeRuntime.kt").read_text(encoding="utf-8")
doc = (repo / "docs/AUTO_MERGE.md").read_text(encoding="utf-8")

# Both version profiles must remain explicit and independently named.
assert 'val packageInfo = host.packageManager.getPackageInfo(host.packageName, 0)' in runtime
assert 'val versionCode = packageInfo.versionCode.toLong()' in runtime
assert '"8.0.78/3180" to PROFILE_8078' in runtime
assert '"8.0.80/3220" to PROFILE_8080' in runtime
assert 'PROFILE_BY_VERSION["$version/$versionCode"]' in runtime
assert '8.0.78/3180、8.0.80/3220' in runtime
assert 'albumTask = "l93.c0\\$\\$f"' in runtime
assert 'previewTask = "l93.q3\\$\\$k"' in runtime
assert 'albumTask = "db3.e0\\$\\$e"' in runtime
assert 'previewTask = "db3.s3\\$\\$k"' in runtime

# 8.0.80 AlbumPreviewUI ABI.
assert 'albumContainer = "l2"' in runtime
assert 'albumCheckbox = "m2"' in runtime
assert 'albumState = "k2"' in runtime

# 8.0.80 ImagePreviewUI ABI.
assert 'previewContainer = "V1"' in runtime
assert 'previewCheckbox = "W1"' in runtime
assert 'previewState = "U1"' in runtime

# Resolution must select the profile by exact host version before either hook is installed.
assert 'val profile = PROFILE_BY_VERSION["$version/$versionCode"]' in runtime
assert 'val bindings = listOf(resolve(false, profile), resolve(true, profile))' in runtime
assert 'requiredField(task, "d").also { check(it.type == page) }' in runtime
assert '自动勾选合并尚未适配微信 $version/$versionCode' in runtime

# The compatibility boundary and test contract must be visible to maintainers.
assert "8.0.78/3180、8.0.80/3220双 profile" in doc
assert "db3.e0$$e" in doc
assert "db3.s3$$k" in doc
assert "l2:View" in doc and "m2:CheckBox" in doc and "k2:boolean" in doc
assert "JADX 输出将该 DEX 字段 `m2` 显示为 `f710m2`" in doc
assert "V1:View" in doc and "W1:CheckBox" in doc and "U1:boolean" in doc

print("PASS 8.0.80 auto-merge ABI profile: task classes, Album fields, Image fields, exact version gate and fail-closed resolution")
