from pathlib import Path
import re

repo = Path(__file__).resolve().parents[1]
profile = (repo / "app/src/main/java/t/mma/hooks/items/homesidepanel/HomeSidePanelHostProfile.kt").read_text(encoding="utf-8")
runtime = (repo / "app/src/main/java/t/mma/hooks/items/homesidepanel/HomeSidePanelRuntime.kt").read_text(encoding="utf-8")
feature = (repo / "app/src/main/java/t/mma/hooks/items/homesidepanel/HomeSidePanelFeature.kt").read_text(encoding="utf-8")
doc = (repo / "docs/HOME_SIDE_PANEL_8080.md").read_text(encoding="utf-8")

assert 'versionName = "8.0.78"' in profile
assert 'versionCode = 3180L' in profile
assert 'mainUiListField = "x"' in profile
assert 'mainUiListType = "com.tencent.mm.ui.conversation.r"' in profile
assert 'conversationListAdapterType = "com.tencent.mm.ui.conversation.v5"' in profile
assert 'versionName = "8.0.80"' in profile
assert 'versionCode = 3220L' in profile
assert 'mainUiListField = "w"' in profile
assert 'conversationListAdapterType = "com.tencent.mm.ui.conversation.b6"' in profile
assert 'HomeSidePanelHostProfile.from(packageInfo.versionName, packageInfo.versionCode.toLong())' in runtime
assert 'verifyHomeAbi(profile)' in runtime
assert 'fun install(): Boolean' in runtime
def mandatory_failure_contract(source):
    pattern = (r'if\s*\(!installed\.install\(\)\)\s*\{\s*'
               r'if\s*\(!isolateOptional \|\| runningResources === resources\) stopRuntime\(\) else resources\.close\(\)'
               r'\s*return\s*\}')
    assert len(re.findall(pattern, source)) == 1, 'Mandatory failure must preserve legacy stop and same-owner cleanup'

mandatory_failure_contract(feature)
for old, new in (('!isolateOptional || runningResources === resources', 'runningResources === resources'),
                 ('stopRuntime() else resources.close()', 'stopRuntime() else stopRuntime()'),
                 ('else resources.close()\n                return', 'else resources.close()')):
    changed = feature.replace(old, new, 1)
    assert changed != feature
    try:
        mandatory_failure_contract(changed)
    except AssertionError:
        pass
    else:
        raise AssertionError('Mandatory failure source mutation accepted: ' + old)
print('PASS mandatory failure ownership/legacy/return contract and 3 source negative controls')
assert 'hostProfile == null' in runtime
assert 'if (!active.get() || hostProfile == null || !isLauncher(activity)) return' in runtime
assert 'if (!active.get() || hostProfile == null) return' in runtime
assert 'com.tencent.mm.ui.conversation.MainUI' in runtime
assert 'findDeclaredField(mainUi, profile.mainUiListField)' in runtime
assert 'findDeclaredField(conversation, "n")' in runtime
assert '8.0.80 的 `MainUI.x` 是另一字段' in doc
assert '`x` | `com.tencent.mm.ui.conversation.r`' in doc
assert '`w` | `com.tencent.mm.ui.conversation.r`' in doc
assert '`com.tencent.mm.ui.conversation.b6`' in doc
print('PASS HomeSidePanel 8.0.78/3180 and 8.0.80/3220 profiles, MainUI field split, ConversationListView.n ABI validation')
