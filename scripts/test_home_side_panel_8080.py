from pathlib import Path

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
assert 'if (!installed.install()) {\n                stopRuntime()\n                return\n            }' in feature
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
