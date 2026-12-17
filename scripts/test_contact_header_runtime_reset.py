"""Guard singleton contact header/profile hooks against stale runtime state."""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
header = (ROOT / "app/src/main/java/t/mma/hooks/api/contact/WeContactHeaderApi.kt").read_text(encoding="utf-8")
profile = (ROOT / "app/src/main/java/t/mma/hooks/items/profileid/ProfileIdFeature.kt").read_text(encoding="utf-8")
manager = (ROOT / "app/src/main/java/t/mma/hooks/core/FeatureManager.kt").read_text(encoding="utf-8")

assert "private var bindHook: XC_MethodHook.Unhook? = null" in header
reset = header.split("fun resetRuntimeState()", 1)[1].split("fun addProvider", 1)[0]
for state in (
    "installed = false",
    "providers.clear()",
    "currentActivity = null",
    "currentHeader = null",
    "currentRoot = null",
    "HookRegistry.get().unhook(hook)",
):
    assert state in reset, f"shared header reset is missing {state}"

assert "override fun onFeatureDestroy(context: FeatureContext)" in profile
assert "destroyProcessHooks()" in profile
process_reset = profile.split("fun destroyProcessHooks()", 1)[1].split("private fun hookContactProfile", 1)[0]
assert "processHooks.clear()" in process_reset
assert "installed = false" in process_reset
assert "HookRegistry.get().unhook(hook)" in process_reset
assert "processHooks += hook" in profile
assert 'release("联系人资料页共享Hook") { t.mma.hooks.api.contact.WeContactHeaderApi.resetRuntimeState() }' in manager

print("PASS contact header and profile hooks reset across runtime teardown")
