"""Compile real enabled registry/aggregation/navigation with JVM storage/settings stubs.

Async refresh and loading-list separation are source contracts, not a Compose
rendering/scroll test. Navigation classes and Back functions execute verbatim.
No Gradle, downloads, Android runtime or live WeChat.
"""
from pathlib import Path
import hashlib, os, re, subprocess, sys, tempfile
sys.dont_write_bytecode = True
from test_quote_ai_runtime import compiler_tools
r=Path(__file__).resolve().parents[1];root=r/'app/src/main/java/t/mma';java,lib,std=compiler_tools()
reg=(root/'ui/FeatureToggleRegistry.kt').read_text(encoding='utf-8');page=(root/'ui/miuix/MiuixSettingsPagePart02.kt').read_text(encoding='utf-8')
# Settings referenced by the production registry retain their actual simple string/bool constants.
classes={}
for p in (root/'hooks/items').rglob('*.kt'):
 text=p.read_text(encoding='utf-8');pkg=re.search(r'^package (\S+)',text)
 if not pkg:continue
 for name in re.findall(r'(?:object|class) (\w+)',text):classes[pkg[1]+'.'+name]=text
refs=dict(re.findall(r'import ([\w.]+\.(\w+))',reg))
for full in classes:
 if full in reg:refs[full]=full.rsplit('.',1)[1]
used={}
for full,name in refs.items():
 if not full.startswith("t.mma.hooks.items.") or name in ('MeEntryVisibility','ExtraEntryVisibility'):continue
 attrs=set(re.findall(re.escape(name)+r'\.(\w+)',reg));text=classes.get(full,'');const=[]
 for attr in attrs:
  if attr in ['enabled','isEnabled']:const.append('fun '+attr+'(context:android.content.Context)=false');continue
  if attr=='Entry':continue
  m=re.search(r'const val '+attr+r'\s*=\s*("[^"]*"|true|false)',text)
  if m:const.append('const val '+attr+' = '+m[1])
  else:raise AssertionError((full,attr))
 if name in ('MeEntryVisibility','ExtraEntryVisibility'):continue
 used[full]='package '+full.rsplit('.',1)[0]+'\nobject '+name+' {\n'+'\n'.join(const)+'\n}\n'
def section(source,start,end):
 begin=source.index(start)
 return source[begin:source.index(end,begin+len(start))]

helpers=section(page,'internal fun enabledFeatureProviders(','internal fun practicalFeatureGroups(')
refresh=section(page,'internal fun refreshedFeatureGroup(','internal data class FeatureSearchResult(')
group_model=section(page,'internal data class FeatureGroupEntry(','internal fun refreshedFeatureGroup(')
navigation=section(page,'internal sealed class DetailPage {','internal fun filterFeatureSearchResults(')
tabs=section(page,'internal enum class MainTab {','internal fun MainTab.offset(')
main='''package t.mma.ui.miuix
import t.mma.ui.*
import android.content.Context
'''+group_model+helpers+refresh+navigation+tabs+'''
private fun navigationRegression(){
 val registry=UIRegistry.get()
 registry.clear()
 var enabledCalls=0
 val item=object:FeatureSettingsProvider{
  override fun featureId()="nav-item";override fun title()="Navigation item";override fun subtitle()=""
 }
 registry.registerProvider(item){enabledCalls++;error("Back must never read enable state")}
 val source=FeatureGroupEntry("已开启功能",listOf(item),loading=true)
 val sourceToken=source.refreshToken
 val tokens=java.util.IdentityHashMap<Any,Boolean>()
 repeat(1000){
  // No animation/disposal delay: every Back must refresh even from the same source object.
  val destination=previousDetailPage(DetailPage.Feature(item,source)) as DetailPage.FeatureGroup
  check(destination.group.refreshToken !== sourceToken)
  check(tokens.put(destination.group.refreshToken,true)==null)
  check(destination.group != source)
  check(destination.group.title==source.title)
  check(destination.group.providers === source.providers)
  check(destination.group.loading==source.loading)
  check(detailPageDepth(destination)==1)
 }
 check(enabledCalls==0)
 check(source.refreshToken === sourceToken)
 val returned=previousDetailPage(DetailPage.Feature(item,source)) as DetailPage.FeatureGroup
 val ready=refreshedFeatureGroup(returned.group,listOf(item))
 check(!ready.loading && ready.providers==listOf(item))
 check(ready.refreshToken === returned.group.refreshToken)
 val emptyReady=refreshedFeatureGroup(source,emptyList())
 check(!emptyReady.loading && emptyReady.providers.isEmpty())
 check(previousDetailPage(null)==null)
 check(previousDetailPage(DetailPage.Search)==null)
 check(previousDetailPage(DetailPage.RuntimeLog)==null)
 check(previousDetailPage(DetailPage.FeatureGroup(source))==null)
 check(previousDetailPage(DetailPage.Feature(item))==null)
 check(previousDetailPage(DetailPage.Feature(item,source,true))===DetailPage.Search)
 val parent=DetailPage.Feature(item,source)
 check(previousDetailPage(DetailPage.ScriptPluginAgent(parent))===parent)
 check(previousDetailPage(DetailPage.ScriptPluginMarket(parent))===parent)
 check(previousDetailPage(DetailPage.ScriptPluginManager(parent))===parent)
 check(previousDetailPage(DetailPage.ScriptPluginAgent())==null)
 check(enabledCalls==0)
 check(MainTab.entries.map{it.name}==listOf("PRACTICAL","ENTERTAINMENT","PLUGIN","SETTINGS"))
 registry.clear()
 println("PASS real navigation: 1000 immediate Back calls yield distinct refresh tokens; group identity fields retained; zero enable callbacks; loading/ready-empty and route branches")
}
fun main(){
 navigationRegression()
 val context=Context()
 val registry=UIRegistry.get()
 fun provider(id:String,category:String=FeatureSettingsProvider.CATEGORY_PRACTICAL)=object:FeatureSettingsProvider{
  override fun featureId()=id;override fun title()=id;override fun subtitle()="";override fun category()=category
 }
 fun put(p:String,k:String,v:Boolean){t.mma.preferences.HchatStorage.booleans[p+":"+k]=v}
'''
mappings=re.findall(r'"([^"]+)" to Toggle\("([^"]+)", "([^"]+)"(?:, (true|false))?\)',reg)
for fid,pref,key,default in mappings:
 if '"'+fid+'" ->' in reg:continue
 main+=f'check(FeatureToggleRegistry.isEnabled(context,"{fid}")=={default or "false"})\n'
 main+=f'put("{pref}","{key}",true);check(FeatureToggleRegistry.isEnabled(context,"{fid}"));put("{pref}","{key}",false);check(!FeatureToggleRegistry.isEnabled(context,"{fid}"))\n'
main+='''
 put("Hchat_global_config","monet_module_generator_enabled",true)
 check(!FeatureToggleRegistry.isEnabled(context,"monet_module_generator"))
 val items=listOf(provider("chat_toolbar"),provider("member_title",FeatureSettingsProvider.CATEGORY_ENTERTAINMENT),provider("script_plugin",FeatureSettingsProvider.CATEGORY_ENHANCE))
 for(p in items)registry.registerProvider(p){FeatureToggleRegistry.isEnabled(context,p.featureId())}
 registry.registerProvider(provider("tool"))
 val old=FeatureGroupEntry("已开启功能",emptyList())
 check(refreshedFeatureGroup(old,registry.getEnabledProviders()).providers.isEmpty())
 put("Hchat_chat_toolbar_config","enable",true)
 put("Hchat_member_title_config","enable",true)
 put("Hchat_script_plugin_config","script_plugin_enable",true)
 val current=refreshedFeatureGroup(old,registry.getEnabledProviders())
 check(current.providers.map{it.featureId()}.toSet()==setOf("chat_toolbar","member_title","script_plugin"))
 check(enabledFeatureProviders(current.providers+current.providers,registry.getEnabledProviders()).size==3)
 put("Hchat_member_title_config","enable",false)
 check(refreshedFeatureGroup(current,registry.getEnabledProviders()).providers.size==2)
 val normal=FeatureGroupEntry("美化",items);check(refreshedFeatureGroup(normal,registry.getEnabledProviders())===normal)
 put("Hchat_background_beauty_config","me_hide_favorite",true)
 check(FeatureToggleRegistry.isEnabled(context,"me_entry_visibility"))
 put("Hchat_background_beauty_config","me_hide_favorite",false)
 check(!FeatureToggleRegistry.isEnabled(context,"me_entry_visibility"))
 put("Hchat_text_voice_config","text_voice_play_enable",true)
 check(FeatureToggleRegistry.isEnabled(context,"text_voice"))
 put("Hchat_text_voice_config","text_voice_send_enable",true)
 check(FeatureToggleRegistry.isEnabled(context,"text_voice"))
 println("PASS real toggle mappings/default/on/off; cross-category/script aggregation; dedup; return refresh; composite toggles; unknown tools excluded")
}
'''
def source_contracts(source):
 main_page=section(source,'internal fun MainSettingsPage(','internal fun List<FeatureSettingsProvider>.filterByIds(')
 assert re.search(r'rememberSettingsEnabledProviders\(\s*refreshKey\s*=\s*configVersion\s+to\s+selectedTab\s*,\s*enabled\s*=\s*selectedTab\s*==\s*MainTab\.PRACTICAL',main_page)
 search_page=section(source,'internal fun SettingsSearchPage(','internal fun SearchPageTopBar(')
 assert 'val enabledProviders by rememberSettingsEnabledProviders()' in search_page
 group_page=section(source,'internal fun FeatureGroupSettingsPage(','internal enum class MainTab {')
 assert 'val enabledProviders by rememberSettingsEnabledProviders(group, group.title == "已开启功能")' in group_page
 assert 'group.copy(providers = enabledProviders.orEmpty(), loading = enabledProviders == null)' in group_page
 loading=section(group_page,'if (currentGroup.loading) {','} else LazyColumn(')
 loading_code=re.sub(r'//[^\n]*','',loading)
 assert 'listState' not in loading_code, 'Loading must not measure or reset the saved list state'
 assert 'LazyColumn' not in loading_code, 'Loading uses a separate non-lazy layout'
 assert 'Column(' in loading_code
 assert '正在读取已开启功能，可随时返回' in loading_code
 ready=group_page[group_page.index('} else LazyColumn('):]
 assert re.search(r'state\s*=\s*listState',ready), 'Ready list must rebind the saved state'
 back=section(source,'internal fun previousDetailPage(','internal fun filterFeatureSearchResults(')
 assert 'page.sourceGroup.copy(refreshToken = Any())' in back
 assert 'refreshedFeatureGroup(' not in back and 'getEnabledProviders(' not in back
 model=section(source,'internal data class FeatureGroupEntry(','internal fun refreshedFeatureGroup(')
 assert 'val loading: Boolean = false' in model and 'val refreshToken: Any = Unit' in model
 groups=section(source,'internal fun practicalFeatureGroups(','internal fun entertainmentFeatureGroups(')
 enabled_group=section(groups,'title = "已开启功能"','FeatureGroupEntry(')
 assert 'providers = enabledProviders.orEmpty()' in enabled_group and 'loading = enabledProviders == null' in enabled_group
 assert 'getEnabledProviders(' not in source
 assert 'val groups = remember(practicalProviders' not in source

source_contracts(page)
# Negative controls prove the source contracts reject the three precise regressions.
for name,broken in (
 ('stale tab key',page.replace('refreshKey = configVersion to selectedTab','refreshKey = configVersion',1)),
 ('lost return token',page.replace('page.sourceGroup.copy(refreshToken = Any())','page.sourceGroup',1)),
 ('loading state clamp',page.replace('if (currentGroup.loading) {','if (currentGroup.loading) {\n            val lostPosition = listState',1)),
):
 try:source_contracts(broken)
 except AssertionError:pass
 else:raise AssertionError('Negative source control was accepted: '+name)
host=(root/'ui/miuix/MiuixSettingsPage.kt').read_text(encoding='utf-8')
assert 'featureGroupListStates.getOrPut(targetPage.group.title)' in host
state=(root/'ui/miuix/SettingsEnabledMiuixState.kt').read_text(encoding='utf-8')
assert 'key1 = refreshKey' in state and 'key2 = enabled' in state
assert re.search(r'value\s*=\s*null\s+if\s*\(enabled\)\s*value\s*=\s*SettingsEnabledLoader.load\(\)',state)
print('PASS source contracts: async tab/config keys; search/group loaders; new Back token; loading avoids saved listState; ready rebinds; null differs from empty; 3 rejected negative controls',flush=True)
checked=[root/name for name in ('ui/FeatureToggleRegistry.kt','ui/UIRegistry.kt','ui/FeatureSettingsProvider.kt','ui/miuix/MiuixSettingsPage.kt','ui/miuix/MiuixSettingsPagePart02.kt','ui/miuix/SettingsEnabledMiuixState.kt','hooks/items/backgroundbeauty/MeEntryVisibility.kt','hooks/items/backgroundbeauty/ExtraEntryVisibility.kt')]+[Path(__file__).resolve()]
before={str(path.relative_to(r)):hashlib.sha256(path.read_bytes()).hexdigest() for path in checked}
temp_root=Path(os.environ.get('HCHAT_TEST_TMP',str(r.parent.parent))).resolve()
if not temp_root.is_relative_to(r.parent.parent.resolve()):raise RuntimeError('HCHAT_TEST_TMP must remain inside workspace')
with tempfile.TemporaryDirectory(prefix='.enabled-features-',dir=temp_root) as td:
 p=Path(td);sources=[]
 def write(name,text):
  path=p/name;path.write_text(text,encoding='utf-8');sources.append(str(path))
 write('Context.kt','package android.content\nclass Context')
 write('Storage.kt','''package t.mma.preferences
object HchatStorage {
 val booleans=mutableMapOf<String,Boolean>();val strings=mutableMapOf<String,String>()
 fun preferences(c:android.content.Context,n:String)=Prefs(n)
 class Prefs(val n:String){fun getBoolean(k:String,d:Boolean)=booleans[n+":"+k]?:d;fun getString(k:String,d:String?)=strings[n+":"+k]?:d}
}
''')
 for i,text in enumerate(used.values()):write(f'Dep{i}.kt',text)
 write('Main.kt',main)
 sources += [str(root/'ui/FeatureToggleRegistry.kt'),str(root/'ui/UIRegistry.kt'),str(root/'ui/FeatureSettingsProvider.kt'),str(root/'hooks/items/backgroundbeauty/MeEntryVisibility.kt'),str(root/'hooks/items/backgroundbeauty/ExtraEntryVisibility.kt')]
 jar=p/'test.jar'
 environment={**os.environ,'TMP':str(p),'TEMP':str(p),'TMPDIR':str(p),'PYTHONDONTWRITEBYTECODE':'1'}
 subprocess.run([java,'-Dfile.encoding=UTF-8','-Dsun.stdout.encoding=UTF-8','-Dsun.stderr.encoding=UTF-8','-Xmx256m','-cp',str(lib/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-jvm-target','17','-nowarn','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(jar),*sources],check=True,timeout=60,cwd=r,env=environment)
 subprocess.run([java,'-Dfile.encoding=UTF-8','-Dsun.stdout.encoding=UTF-8','-Dsun.stderr.encoding=UTF-8','-cp',os.pathsep.join([str(jar),str(std)]),'t.mma.ui.miuix.MainKt'],check=True,timeout=20,cwd=r,env=environment)
after={str(path.relative_to(r)):hashlib.sha256(path.read_bytes()).hexdigest() for path in checked}
assert before==after, 'Production/test source changed during regression; rerun required'
digest=hashlib.sha256('\n'.join(f'{name}:{value}' for name,value in sorted(after.items())).encode()).hexdigest()
print(f'PASS production/test SHA256 unchanged: {digest} ({len(after)} files)',flush=True)
print('Boundary: real registry/toggle aggregation and verbatim navigation JVM execution; map storage/settings enable stubs; async keys and loading scroll separation statically checked; no Compose timing/scroll/device ANR reproduction',flush=True)
