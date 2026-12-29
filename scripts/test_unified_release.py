"""Guard the single main release and the settings shared by both host versions."""
from pathlib import Path
import re
import shlex

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "app/src/main/java/t/mma"
WORKFLOWS = ROOT / ".github/workflows"
APK = "Hchat-release-signed.apk"


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


def once(text: str, pattern: str) -> str:
    matches = list(re.finditer(pattern, text, re.MULTILINE))
    assert len(matches) == 1, f"expected one match for {pattern!r}, got {len(matches)}"
    return matches[0].group()


def verify_ci_build_budget(workflow: str) -> None:
    step = workflow.split("      - name: 构建当前频道 APK\n", 1)[1].split("\n      - name:", 1)[0]
    command = once(step, r"^        run: >-\n(?:          .+\n?)+")
    args = shlex.split(" ".join(command.splitlines()[1:]))
    assert args[:3] == ["sh", "./gradlew", ":app:assembleRelease"]
    for flag in ("--build-cache", "--parallel", "--max-workers=2", "--no-watch-fs",
                 "-Pkotlin.compiler.execution.strategy=in-process"):
        assert args.count(flag) == 1, flag
    assert [arg for arg in args if arg.startswith("-Dorg.gradle.jvmargs=")] == [
        "-Dorg.gradle.jvmargs=-Xmx4g -XX:MaxMetaspaceSize=1g -Dfile.encoding=UTF-8"]
    assert [arg for arg in args if arg.startswith("-Pkotlin.compiler.execution.strategy=")] == [
        "-Pkotlin.compiler.execution.strategy=in-process"]
    assert args[-2:] == ["-x", "lintVitalAnalyzeRelease"]


workflow = read(WORKFLOWS / "android-single.yml")
verify_ci_build_budget(workflow)
for old, new in (
    ("-Xmx4g", "-Xmx2g"),
    ("--max-workers=2", "--max-workers=8"),
    ("-Pkotlin.compiler.execution.strategy=in-process", "-Pkotlin.compiler.execution.strategy=daemon"),
    ("--build-cache --parallel", "--build-cache"),
):
    assert old in workflow, old
    try:
        verify_ci_build_budget(workflow.replace(old, new))
    except (AssertionError, IndexError):
        pass
    else:
        raise AssertionError("CI memory guard accepted mutation: " + new)
local_properties = read(ROOT / "gradle.properties")
once(local_properties, r"^org.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8$")
assert "kotlin.compiler.execution.strategy" not in local_properties
print("PASS CI-only shared 4GiB JVM, 1GiB metaspace, two workers; four negative mutations rejected; local 2GiB unchanged")
once(workflow, r"^  push:\n    branches:\n      - main\n(?=  workflow_dispatch:)")
once(workflow, r"^  build:\n    if: github\.ref == 'refs/heads/main'$")
once(workflow, r"^  group: android-single-release\n  cancel-in-progress: false$")
once(workflow, r"uses: gradle/actions/setup-gradle@v4")
once(workflow, r":app:assembleRelease\b")
once(workflow, r'gh release create "\$tag"')
once(workflow, r'"\$\{apk_path\}#\$\{HCAT_APK_NAME\}"')
assert re.findall(r'^\s*apk_name="([^"]+)"', workflow, re.MULTILINE) == [APK]
assert "github.event_name == 'workflow_dispatch' && inputs.notify_telegram" in workflow
assert 'Hchat-release-mapping-${GITHUB_SHA}.txt.gz' in workflow
gradle_build = read(ROOT / "app/build.gradle.kts")
once(gradle_build, r"isMinifyEnabled = true")
once(gradle_build, r"isShrinkResources = true")
once(gradle_build, r'abiFilters \+= listOf\("arm64-v8a", "armeabi-v7a"\)')
for abi in ("arm64-v8a", "armeabi-v7a"):
    once(workflow, rf"grep -Eq '\^lib/{abi}/\[\^/\]\+\\.so\$'")
for path in WORKFLOWS.glob("*.y*ml"):
    if path.name != "android-single.yml":
        other = read(path)
        assert "gh release create" not in other, path
        if re.search(r"^  push:", other, re.MULTILINE):
            assert ":app:assembleRelease" not in other, path

for suite in (
    "test_quote_ai_reference_metadata", "test_quote_ai_emoji_source",
    "test_quote_ai_image_records", "test_quote_ai_image_discovery", "test_quote_ai_image_source",
    "test_quote_ai_panel", "test_quote_ai_runtime", "test_quote_ai_feature",
    "test_quote_ai_native_backend", "test_quote_ai_original_resolver", "test_quote_ai_xiaowei_settings",
    "test_quote_ai_settings", "test_group_auto_mute", "test_dpi_override",
    "test_quote_ai_menu", "test_quote_ai_prompt", "test_chat_input_menu",
    "test_mention_highlight_capsule", "tests/config_backup/archive",
    "check_wechat_8080_compatibility_matrix", "test_unified_release", "test_monet_engine",
    "test_ui1970_integration", "test_superpin_1970", "test_group_bar", "test_grouping_1970",
    "test_listbeauty_1970", "test_globalbackground_1970", "check_background_tag_safety_static",
    "test_floatingfooter_1970", "test_navigation_1970", "test_custom_bottom_owner",
    "test_enabled_features", "test_home_title_quickread_scope", "test_mention_snapshot_bottom_scope",
    "test_chat_input_focus_1970", "test_mention_member_runtime", "test_mention_selection_ui_memory",
    "test_text_hidden_at_avatar_selection",
    "test_message_menu_icon", "test_message_menu_settings_ui", "test_superpin_native_menu", "test_settings_bottom_bar",
    "test_settings_switch_sdk", "test_home_side_panel_1970", "test_home_side_panel_sdk",
    "test_home_side_panel_hooks", "test_home_side_panel_lifecycle", "test_panel_data",
    "test_panel_layout", "test_panel_actions", "test_panel_editor",
):
    script = f"scripts/{suite}.py"
    assert (ROOT / script).is_file(), script
    once(workflow, rf"^ +python3 {re.escape(script)}$")

hot_update_script = "scripts/test_hot_update.py"
assert (ROOT / hot_update_script).is_file(), hot_update_script
once(workflow, rf"^ +python3 {re.escape(hot_update_script)}$")
abi_suite = workflow.split("          - suite: abi\n", 1)[1].split("          - suite:", 1)[0]
once(abi_suite, rf"^ +python3 {re.escape(hot_update_script)}$")

download = read(ROOT / "scripts/download_release_apk.sh")
assert 'repo="14788888352/pl-dev"' in download and f'apk="{APK}"' in download
once(download, r'gh release download "\$tag" --repo "\$repo" --pattern "\$apk"')
assert "alt-entry" not in workflow + download and "release/6.1.9" not in workflow + download
print("PASS single main build, release, download and required regression steps")

registry = read(SRC / "hooks/core/FeatureRegistry.kt")
for feature in (
    "DpiOverride", "GroupAutoMute", "QuoteAi", "MentionHighlight", "GroupBar",
    "MessageMenuAggregate", "ChatInputMenu", "ConversationListBeauty", "GlobalPriorityPin",
    "SendCardVoice", "HchatExtra", "FinderMediaDownload", "ScriptPlugin", "MonetEngine",
):
    once(registry, rf"\.register\((?:\w+\.)*{feature}Feature\(\)\)")
once(registry, r"\.register\((?:\w+\.)*Monet\w*Feature\(\)\)")

extra = read(SRC / "hooks/items/hchatextra/HchatExtraFeature.kt")
for provider in ("MessageDetails", "GroupMemberHistory", "RedPacketDetails", "SkipWebRisk"):
    once(extra, rf"registerSettingsProvider\({provider}SettingsProvider\(\)\)")

search = read(SRC / "ui/miuix/MiuixSettingsPagePart02.kt")
routes = read(SRC / "ui/miuix/MiuixSettingsPagePart03.kt")
for feature, page, terms in (
    ("DpiOverrideFeature", "DpiOverride", ("微信 DPI 修改", "显示密度")),
    ("GroupAutoMuteFeature", "GroupAutoMute", ("入群免打扰",)),
    ("MonetEngineFeature", "MonetEngine", ("莫奈引擎", "壁纸取色", "种子颜色", "资源绑定", "重新分析微信资源", "现代圆角气泡", "经典微信气泡", "Pro 圆角气泡", "输入栏、引用与支付键盘圆角")),
    ("MessageMenuAggregateSettings", "MessageMenuAggregate", ("消息长按菜单项合并展示", "菜单对话框")),
    ("ChatInputMenuSettings", "ChatInputMenu", ("发送卡片消息", "发送语音文件", "加号菜单", "发送按钮菜单")),
    ("QuoteAiFeature", "QuoteAi", ("引用问 AI", "聊天触发关键词", "图片触发关键词", "长按问豆包", "问豆包")),
    ("MentionExtensionSettingsProvider", "MentionExtension", ("昵称胶囊", "艾特高亮")),
):
    once(routes, rf"\b{feature}\.ID -> {page}MiuixPage\(context, provider, onBack\)")
    assert (SRC / f"ui/miuix/{page}MiuixPage.kt").is_file(), page
    keywords = once(search, rf"\b{feature}\.ID -> listOf\([^)]*\)")
    assert all(f'"{term}"' in keywords for term in terms), keywords

toggles = read(SRC / "ui/FeatureToggleRegistry.kt")
assert "AskXiaowei" not in registry + routes + search + toggles
once(toggles, r"MonetEngineFeature\.ID to Toggle\(MonetEngineSettings\.PREFS_NAME, MonetEngineSettings\.KEY_ENABLED\)")
for name in ("GroupAutoMute", "DpiOverride"):
    once(toggles, rf"{name}Feature\.ID to Toggle\({name}Settings\.PREFS_NAME, {name}Settings\.KEY_ENABLE,")
for name in ("QuoteAi", "DpiOverride", "MonetEngine"):
    once(toggles, rf"{name}Feature\.ID -> {name}Settings\.isEnabled\(context\)")
print("PASS unified feature registration, settings pages, search and toggles")

# The engine replaces the independent RRO tool rather than keeping a second entry.
assert not list((SRC / "hooks/items/monetgenerator").rglob("*.kt"))
assert not (SRC / "ui/miuix/MonetModuleGeneratorMiuixPage.kt").exists()
assert not (ROOT / "scripts/test_monet_export_lifecycle.py").exists()
for legacy in ("MonetModuleGenerator", "monetgenerator", "KEY_APPLY_TO_WECHAT"):
    assert legacy not in registry + routes + search + toggles, legacy
gradle = read(ROOT / "app/build.gradle.kts")
for dependency in ("com.android.tools.build:apksig", "org.bouncycastle:"):
    assert dependency not in gradle, dependency
once(gradle, r'implementation\("com\.materialkolor:material-kolor:5\.0\.0"\)')
print("PASS obsolete RRO sources, settings, export suite and signing dependencies removed; Material Kolor 5.0.0 retained")
