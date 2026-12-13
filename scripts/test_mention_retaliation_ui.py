"""Exercise the production mention-retaliation page/settings/storage/backup without Gradle.

The existing quote-AI harness supplies Compose/Android host doubles and compiler
lookup; this suite owns separate fixtures and does not execute its runtime tests.
No network is used: JSON_JAR or an already cached org.json JAR is required.
ContactPicker's real candidate/selection policy is checked in source; the host
fixture captures its request/return callbacks rather than simulating Android.
"""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

from test_quote_ai_ui import archive_stubs, ui_stubs, registry_stubs, aggregate_stubs
from test_quote_ai_runtime import compiler_tools

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / "app/src/main/java/t/mma"
PAGE = BASE / "ui/miuix/MentionRetaliationMiuixPage.kt"
PRODUCTION = [BASE / path for path in (
    "hooks/items/mentionretaliation/MentionRetaliationConfig.kt",
    "hooks/items/mentionretaliation/MentionRetaliationSettings.kt",
    "hooks/items/mentionretaliation/MentionRetaliationSettingsProvider.kt",
    "preferences/HchatStorage.kt", "preferences/ConversationGroupingExclusion.kt",
    "ui/FeatureSettingsProvider.kt", "ui/SimpleFeatureSettingsProvider.kt",
    "ui/UIRegistry.kt", "ui/FeatureToggleRegistry.kt", "hooks/core/FeatureRegistry.kt",
    "hooks/items/backgroundbeauty/MeEntryVisibility.kt",
    "hooks/items/backgroundbeauty/ExtraEntryVisibility.kt",
    "ui/miuix/HchatConfigBackup.kt", "ui/miuix/MentionRetaliationMiuixPage.kt",
)]


def static_checks() -> None:
    registry = (BASE / "hooks/core/FeatureRegistry.kt").read_text(encoding="utf-8")
    groups = (BASE / "ui/miuix/MiuixSettingsPagePart02.kt").read_text(encoding="utf-8")
    route = (BASE / "ui/miuix/MiuixSettingsPagePart03.kt").read_text(encoding="utf-8")
    picker = (BASE / "ui/miuix/MiuixSettingsPagePart20.kt").read_text(encoding="utf-8")
    loader = (BASE / "ui/miuix/MiuixSettingsPagePart22.kt").read_text(encoding="utf-8")
    page = PAGE.read_text(encoding="utf-8")
    assert registry.count(".register(MentionRetaliationFeature())") == 1
    assert "MentionRetaliationFeature.ID -> MentionRetaliationMiuixPage(context, provider, onBack)" in route
    assert 'FeatureGroupEntry(title = "增强", providers = enhanceProviders)' in groups
    terms = re.search(r"MentionRetaliationFeature\.ID -> listOf\((.*?)\n        \)", groups, re.S)[1]
    for term in ("恶意艾特反击", "固定回复内容", "AI 提示词", "API密钥", "隐藏艾特", "排除群聊", "排除好友"):
        assert term in terms, term
    assert page.count("ContactPickerPage(") == 1
    assert "ContactPickerMode.GROUPS else ContactPickerMode.FRIENDS" in page
    assert "existingValue = formatIds(" in page
    assert "selected.map { it.id }.toSet()" in page and "putStringSet(key, ids)" in page
    assert "listState = rememberLazyListState()" in page
    assert page.index("listState = rememberLazyListState()") < page.index("SettingsRouteTransition(")
    assert "padding.calculateBottomPadding() + 12.dp" in page
    assert "nestedScroll(scrollBehavior.nestedScrollConnection)" in page
    assert "Hchat_hidden_at_config" not in page and "HiddenAtSettings" not in page
    assert "Dialog(" not in page and "androidx.compose.material" not in page
    # Shared picker owns sorted saved selections, per-filter all/none, and real ID expansion.
    assert ".selectedFirst { initialSelectedIds.contains(it.id) }" in picker
    assert "val picked = contacts.filter { selectedIds.contains(it.id) }" in picker
    assert 'if (bottomVisibleAllSelected) "取消全选" else "全选"' in picker
    assert "label.groupIds" in picker and "selectedIds + label.groupIds" in picker
    assert "ContactPickerMode.FRIENDS" in loader and "ContactPickerMode.GROUPS" in loader
    print("PASS static wiring: single registration, enhance group, search terms, detail route, shared ContactPicker modes/policy, isolated hidden-at store")


def json_jar() -> Path:
    if os.environ.get("JSON_JAR"):
        path = Path(os.environ["JSON_JAR"])
        if path.is_file():
            return path
    candidates = [Path("/tmp/backup-json.jar")]
    # The shared workspace may already contain this dependency from an earlier test.
    for ancestor in ROOT.parents:
        candidates.extend(ancestor.glob("*/deps/json-20240303.jar"))
    for path in candidates:
        if path.is_file():
            return path
    raise RuntimeError("Set JSON_JAR to an existing org.json:json:20240303 JAR; this suite is offline")


def stubs() -> dict[str, str]:
    shared = ui_stubs()
    shared.pop("QuoteClient.kt")
    shared["QuoteSettings.kt"] = """package t.mma.hooks.items.quoteai
object QuoteAiSettings {fun isEnabled(context:android.content.Context)=false}
"""
    shared["MentionFeature.kt"] = """package t.mma.hooks.items.mentionretaliation
class MentionRetaliationFeature {companion object {const val ID="mention_retaliation"}}
"""
    archive = archive_stubs()
    archive["Context.kt"] = archive["Context.kt"].replace(
        "fun getString(k:String,d:String?):String?=all[k] as? String?:d",
        """fun getString(k:String,d:String?):String?=all[k] as? String?:d
 @Suppress("UNCHECKED_CAST") fun getStringSet(k:String,d:Set<String>?):Set<String>?=all[k] as? Set<String>?:d""",
    )
    # Assert the page reuses the actual state object across both contact routes.
    shared["Lazy.kt"] = shared["Lazy.kt"].replace(
        "fun rememberLazyListState()=LazyListState()",
        "fun rememberLazyListState()=androidx.compose.runtime.remember{LazyListState()}",
    ).replace(
        "{LazyListScope().content()}",
        "{t.mma.ui.miuix.Picker.mainListState=state;LazyListScope().content()}",
    )
    shared["Page.kt"] = shared["Page.kt"].replace(
        'if(primaryText=="保存设置")Ui.primary=onPrimaryClick else Ui.back=onPrimaryClick',
        'if(primaryText=="保存设置")Ui.primary=onPrimaryClick else Ui.back=onPrimaryClick; if(secondaryText=="返回")Ui.back=onSecondaryClick',
    )
    dependencies = {name: code for name, code in registry_stubs().items()
                    if "package t.mma.hooks.items.mentionretaliation" not in code}
    shared["ContactPicker.kt"] = r'''package t.mma.ui.miuix
import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
internal enum class ContactPickerMode {FRIENDS,GROUPS}
internal data class ContactPickerRequest(val title:String,val mode:ContactPickerMode,val multiSelect:Boolean,
 val existingValue:String,val onValue:(String)->Unit,val enableLabels:Boolean=false)
internal data class ContactOption(val id:String)
internal object Picker {
 var request:ContactPickerRequest?=null;var confirm:((List<ContactOption>)->Unit)?=null
 var back:(()->Unit)?=null;var mainListState:LazyListState?=null
 var selected=emptySet<String>()
 fun toggle(id:String){selected=if(id in selected)selected-id else selected+id}
 fun save(){confirm!!(selected.map{ContactOption(it)})}
}
internal fun ContactPickerPage(context:Context,request:ContactPickerRequest,onBack:()->Unit,onConfirm:(List<ContactOption>)->Unit){
 if(Picker.request!==request)Picker.selected=parseIds(request.existingValue)
 Picker.request=request;Picker.confirm=onConfirm;Picker.back=onBack
 Ui.pageTitle=request.title
}
internal fun formatIds(ids:Iterable<String>)=ids.joinToString("|")
internal fun parseIds(value:String)=value.split('|').filter{it.isNotBlank()}.toSet()
'''
    return archive | shared | dependencies | {"Aggregation.kt": aggregate_stubs(), "Main.kt": MAIN}


MAIN = r'''package t.mma.ui.miuix
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Memory
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import t.mma.hooks.items.mentionretaliation.*
import t.mma.preferences.HchatStorage as Store
import t.mma.ui.*

fun main(args:Array<String>)=runBlocking {
 Memory.scope=this
 val base=File(args[0]);val context=Context(File(base,"source"),"com.mention.ui")
 val prefs=Store.preferences(context,MentionRetaliationSettings.PREFS)
 prefs.edit().putStringSet(MentionRetaliationSettings.EXCLUDED_GROUPS,setOf("saved@chatroom"))
  .putStringSet(MentionRetaliationSettings.EXCLUDED_FRIENDS,setOf("saved-friend")).commit()
 val global=Store.preferences(context,"Hchat_hidden_at_config")
 global.edit().putBoolean("enable",true).putBoolean("text_enable",false).commit()
 val globalBefore=global.all
 val provider=MentionRetaliationSettingsProvider()
 check(provider.featureId()=="mention_retaliation" && provider.title()=="恶意艾特反击")
 check(provider.category()==FeatureSettingsProvider.CATEGORY_ENHANCE && provider.isNewFeature())
 check(t.mma.hooks.core.FeatureRegistry.createDefaultManager().features.count{it is MentionRetaliationFeature}==1)
 UIRegistry.get().registerProvider(provider){FeatureToggleRegistry.isEnabled(context,provider.featureId())}
 val enabledGroup=FeatureGroupEntry("已开启功能",emptyList())
 check(refreshedFeatureGroup(enabledGroup,UIRegistry.get().getEnabledProviders()).providers.isEmpty())
 fun render(){Memory.begin();Ui.clear();MentionRetaliationMiuixPage(context,provider,{});Memory.end()}
 fun toggle(title:String,value:Boolean){Ui.switches.getValue(title)(value);render()}
 fun input(title:String,value:String){Ui.inputs.getValue(title)(value);render()}
 fun action(title:String){Ui.actions.getValue(title)();render()}
 fun save(){Ui.primary!!.invoke();render()}
 render()
 check(Ui.inputs.isEmpty() && Ui.actions.isEmpty() && Ui.primary==null)
 check(Ui.switches.keys==setOf("恶意艾特反击"))
 io.fastkv.FastKV.failName=MentionRetaliationSettings.PREFS;io.fastkv.FastKV.failOnce=true
 toggle("恶意艾特反击",true)
 check(!MentionRetaliationSettings.load(context).enabled && Ui.inputs.isEmpty())
 toggle("恶意艾特反击",true)
 check(MentionRetaliationSettings.load(context).enabled)
 check(FeatureToggleRegistry.isEnabled(context,provider.featureId()))
 check(refreshedFeatureGroup(enabledGroup,UIRegistry.get().getEnabledProviders()).providers.single()===provider)
 check(Ui.inputs.keys==setOf("固定回复内容") && "AI API 密钥" !in Ui.masked)
 check(Ui.values.getValue("固定回复内容")==MentionRetaliationSettings.DEFAULT_REPLY_TEXT)
 input("固定回复内容","  测试固定回复。  ")
 check(MentionRetaliationSettings.load(context).replyText==MentionRetaliationSettings.DEFAULT_REPLY_TEXT)
 save();check(MentionRetaliationSettings.load(context).replyText=="测试固定回复。")
 toggle("隐藏艾特",true)
 check(MentionRetaliationSettings.load(context).hiddenAt && global.all==globalBefore)
 check(Ui.summaries.getValue("隐藏艾特").contains("仅本功能自动回复"))
 toggle("启用 AI 回复",true)
 check(Ui.inputs.keys==setOf("固定回复内容","AI API 地址","AI API 密钥","AI 模型","AI 提示词"))
 check(Ui.masked.getValue("AI API 密钥"))
 check(Ui.values.getValue("AI 提示词")==MentionRetaliationSettings.DEFAULT_AI_PROMPT)
 toggle("显示 API 密钥",true);check(!Ui.masked.getValue("AI API 密钥"))
 val beforeInvalid=prefs.all
 input("AI API 地址","https://api.example.com/v1?api_key=secret")
 input("AI 模型","model-one");save()
 check(prefs.all==beforeInvalid && Toast.shown.last().contains("HTTP(S)"))
 input("AI API 地址","  https://api.example.com/custom/v3  ")
 input("AI API 密钥","  mention-secret  ");input("AI 模型","  model-one  ")
 input("AI 提示词","  自定义提示词\n只回复一句。  ")
 save()
 check(MentionRetaliationSettings.load(context).let{
  it.aiEnabled && it.aiBaseUrl=="https://api.example.com/custom/v3" && it.aiApiKey=="mention-secret" &&
   it.aiModel=="model-one" && it.aiPrompt=="自定义提示词\n只回复一句。"})
 val beforeFailure=prefs.all
 input("AI 模型","model-two")
 io.fastkv.FastKV.failName=MentionRetaliationSettings.PREFS;io.fastkv.FastKV.failOnce=true
 save();check(prefs.all==beforeFailure && Toast.shown.last().contains("保存失败"))
 save();check(MentionRetaliationSettings.load(context).aiModel=="model-two")
 val state=Picker.mainListState
 action("排除群聊")
 check(Picker.request!!.mode==ContactPickerMode.GROUPS && Picker.request!!.multiSelect)
 check(Picker.selected==setOf("saved@chatroom") && Ui.pageTitle=="排除群聊")
 Picker.toggle("new@chatroom");render()
 check(Ui.pageTitle=="排除群聊")
 check(MentionRetaliationSettings.load(context).excludedGroups==setOf("saved@chatroom"))
 Picker.save();render()
 check(Ui.pageTitle=="排除群聊")
 check(MentionRetaliationSettings.load(context).excludedGroups==setOf("saved@chatroom","new@chatroom"))
 Picker.back!!.invoke();render()
 check(Picker.mainListState===state && Ui.pageTitle==provider.title())
 action("排除好友")
 check(Picker.request!!.mode==ContactPickerMode.FRIENDS && Picker.request!!.enableLabels)
 check(Picker.selected==setOf("saved-friend"))
 Picker.toggle("new-friend");Picker.save();render()
 check(Ui.pageTitle=="排除好友")
 check(MentionRetaliationSettings.load(context).excludedFriends==setOf("saved-friend","new-friend"))
 Picker.back!!.invoke();render();check(Picker.mainListState===state)
 action("排除群聊");Picker.selected=emptySet();Picker.save();render()
 check(Ui.pageTitle=="排除群聊" && MentionRetaliationSettings.load(context).excludedGroups.isEmpty())
 Picker.back!!.invoke();render()
 action("排除好友");Picker.toggle("unsaved-friend");Picker.back!!.invoke();render()
 check(MentionRetaliationSettings.load(context).excludedFriends==setOf("saved-friend","new-friend"))
 check(Picker.mainListState===state)
 val aiSaved=MentionRetaliationSettings.load(context)
 toggle("启用 AI 回复",false)
 check(Ui.inputs.keys==setOf("固定回复内容") && Ui.masked.isEmpty())
 check(MentionRetaliationSettings.load(context)==aiSaved.copy(aiEnabled=false))
 toggle("启用 AI 回复",true);check(Ui.masked.getValue("AI API 密钥"))
 for(url in listOf("http://127.0.0.1:8080","https://host/v1","https://host/custom/v3","https://host/v1/chat/completions")) {
  check(mentionRetaliationAiValidationError(url,"model")==null)
 }
 for(url in listOf("", "https://", "ftp://host", "https://user:secret@host", "https://host/path?key=x", "https://host/#fragment", "https://host:99999")) {
  check(mentionRetaliationAiValidationError(url,"model")!=null)
 }
 check(mentionRetaliationAiValidationError("https://host"," ")!=null)
 input("AI API 密钥","");input("AI 提示词","  ");input("固定回复内容"," ");save()
 check(MentionRetaliationSettings.load(context).let{
  it.aiApiKey=="" && it.replyText==MentionRetaliationSettings.DEFAULT_REPLY_TEXT && it.aiPrompt==MentionRetaliationSettings.DEFAULT_AI_PROMPT})
 // Both enabled and disabled settings, StringSets and independent AI fields use the real ZIP backup path.
 val restored=Context(File(base,"restored"),"com.mention.restored")
 Store.runtimePreferences(context,"Hchat_mention_retaliation_test_runtime").edit().putString("pending","ignored").commit()
 for(enabled in listOf(true,false)) {
  toggle("恶意艾特反击",enabled)
  val snapshot=MentionRetaliationSettings.load(context)
  if(!enabled) {
   check(Ui.inputs.isEmpty() && Ui.actions.isEmpty() && Ui.primary==null)
   check(refreshedFeatureGroup(enabledGroup,UIRegistry.get().getEnabledProviders()).providers.isEmpty())
  }
  val archive=File(base,"mention-$enabled.zip")
  val result=HchatConfigBackup.exportToUri(context,Uri(archive))
  check(result.stores==2)
  ZipFile(archive).use {zip ->
   val json=JSONObject(zip.getInputStream(zip.getEntry("config.json")).reader().readText())
   val stores=json.getJSONObject("prefs")
   check(!stores.has("Hchat_mention_retaliation_test_runtime"))
   val fields=stores.getJSONObject(MentionRetaliationSettings.PREFS)
   check(fields.length()==10 && fields.getJSONObject("excluded_groups").getString("type")=="string_set")
   check(fields.getJSONObject("excluded_friends").getString("type")=="string_set")
  }
  HchatConfigBackup.importFromUri(restored,Uri(archive))
  check(MentionRetaliationSettings.load(restored)==snapshot)
  check(global.all==globalBefore)
 }
 Memory.reset()
 println("PASS real page: main/AI dependent visibility, independent URL/key/model/prompt, masked key/reset, draft/save/failure/defaults, isolated hidden-at")
 println("PASS picker callbacks: separate groups/friends, existing selection, no auto-return on save, explicit Back, cancelled edits, empty exclusion, retained scroll state")
 println("PASS production Settings/Storage/Backup/registries: 10 fields, StringSet lists, enabled aggregation, enabled+disabled ZIP round trips, runtime exclusion")
}
'''


def main() -> None:
    sys.stdout.reconfigure(encoding="utf-8")
    sys.stderr.reconfigure(encoding="utf-8")
    static_checks()
    if "--static-only" in sys.argv:
        return
    before = {str(p): hashlib.sha256(p.read_bytes()).hexdigest() for p in PRODUCTION}
    java, lib, std = compiler_tools()
    coroutines = next(lib.glob("kotlinx-coroutines-core-jvm-*.jar"))
    json = json_jar()
    utf8 = ["-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8"]
    with tempfile.TemporaryDirectory(prefix=".mention-ui-", dir=ROOT / "scripts") as td:
        temp = Path(td)
        sources = stubs()
        for name, source in sources.items():
            (temp / name).write_text(source, encoding="utf-8")
        cp = os.pathsep.join(map(str, [std, coroutines, json]))
        arguments = ["-nowarn", "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", cp,
                     "-d", str(temp / "classes"), *map(str, PRODUCTION), *[str(temp / n) for n in sources]]
        argfile = temp / "compile.args"
        argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"' for arg in arguments), encoding="utf-8")
        subprocess.run([java, *utf8, "-Xmx384m", "-cp", str(lib / "*"),
                        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True, timeout=90)
        subprocess.run([java, *utf8, "-cp", os.pathsep.join([str(temp / "classes"), cp]),
                        "t.mma.ui.miuix.MainKt", str(temp / "data")], check=True, timeout=35)
    after = {str(p): hashlib.sha256(p.read_bytes()).hexdigest() for p in PRODUCTION}
    assert after == before, "Production sources changed during test; rerun required"
    print(f"PASS unchanged production source SHA256 ({len(PRODUCTION)} files)")


if __name__ == "__main__":
    main()
