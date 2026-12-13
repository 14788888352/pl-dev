"""Offline compile of settings-entry units and complete extracted host/owner/Main/Search/Group.
Run: python scripts/check_settings_entry_sdk.py --offline [--toolchain PATH]
No Gradle/network/APK/device execution. Android36, Kotlin2.4.0, Compose compiler,
Compose/Miuix/coroutines/navigation/lifecycle/savedstate are real cached artifacts.
Peripheral project details are explicit compile-only stubs with original signatures.
All output is confined to the requested report directory; source hashes are checked.
"""
from __future__ import annotations
import argparse, hashlib, json, os, re, subprocess, sys, tempfile
from pathlib import Path
sys.dont_write_bytecode = True

HERE = Path(__file__).resolve().parent
DEFAULT_ROOT = HERE.parent if (HERE.parent / 'app').is_dir() else HERE.parent / 'repo'
FULL = ['ui/SettingsOpenTrace.kt','ui/SettingsUI.kt','ui/UIRegistry.kt',
 'ui/SettingsEnabledLoader.kt','ui/miuix/SettingsEnabledMiuixState.kt',
 'ui/miuix/EmbeddedComposeRuntime.kt','ui/miuix/EmbeddedComposeOwnerInstaller.java',
 'ui/FeatureSettingsProvider.kt']
IMPORTS = '''package t.mma.ui.miuix
import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.graphics.Rect
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.KeyEvent
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.Backdrop
import t.mma.preferences.HchatStorage
import t.mma.hooks.items.script.ScriptPluginFeature
import t.mma.hooks.items.script.ScriptPluginManager
import t.mma.hooks.items.conversationgroup.ConversationGroupFeature
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.*
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.savedstate.*
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import t.mma.R
import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.UIRegistry
import t.mma.ui.SettingsOpenTrace
import t.mma.utils.HLog
import t.mma.hooks.items.script.ScriptPluginRuntime
import t.mma.preferences.TermsGate
import top.yukonga.miuix.kmp.theme.*
'''

def sha(p): return hashlib.sha256(p.read_bytes()).hexdigest()
def block(text, pattern):
 m=re.search(pattern,text,re.M)
 if m is None: raise ValueError('Missing declaration '+pattern)
 # Top-level declarations have an unindented closing brace.
 end=re.search(r'^}',text[m.end():],re.M)
 if end is None: raise ValueError('Missing closing brace '+pattern)
 return text[m.start():m.end()+end.end()]
def header(text,name,overload=0):
 matches=list(re.finditer(r'^(?:(?:internal|public|private)\s+)?fun (?:[A-Za-z]+\.)?'+re.escape(name)+r'\s*\(',text,re.M))
 if len(matches)<=overload: raise ValueError('Missing function '+name)
 m=matches[overload]
 pos=text.index('(',m.start()); depth=0
 # Headers selected here have no parenthesis characters inside string literals.
 for end in range(pos,len(text)):
  if text[end]=='(': depth+=1
  if text[end]==')':
   depth-=1
   if depth==0:
    end+=1
    tail=re.match(r'\s*(?::[^{]+)?\{',text[end:])
    if tail is None: raise ValueError('No peripheral signature body '+name)
    return text[m.start():end+tail.end()-1].rstrip()
 raise ValueError('Unclosed header '+name)

def main():
 for stream in (sys.stdout, sys.stderr):
  if hasattr(stream, 'reconfigure'): stream.reconfigure(encoding='utf-8', errors='replace')
 ap=argparse.ArgumentParser(description=__doc__); ap.add_argument('--repo',type=Path,default=DEFAULT_ROOT)
 ap.add_argument('--toolchain',type=Path,help='Existing cached toolchain; otherwise discover .toolchain in repository ancestors')
 ap.add_argument('--report-dir',type=Path); ap.add_argument('--offline',action='store_true',default=True); ap.add_argument('--timeout',type=int,default=180)
 args=ap.parse_args()
 if args.timeout <= 0: ap.error('--timeout must be positive')
 root=args.repo.resolve(); main_dir=root/'app/src/main/java/t/mma'; report=(args.report_dir or root/'build/reports/settings-entry-sdk').resolve(); report.mkdir(parents=True,exist_ok=True)
 sys.path.insert(0,str(root/'scripts'))
 import check_voice_panel_ui_sdk as sdk
 import check_mention_selection_sdk as libraries
 import check_native_jump_bar_sdk as native
 import check_screenshot_forward_sdk as screenshot
 ui=main_dir/'ui/miuix'
 extra=['MiuixSettingsPage.kt','MiuixSettingsPagePart02.kt','MiuixSettingsPagePart03.kt','MiuixSettingsPagePart14.kt','MiuixSettingsPagePart20.kt','MiuixSettingsPagePart21.kt','MiuixSettingsPagePart16.kt','MiuixSettingsPagePart17.kt','MiuixSettingsPagePart18.kt','MiuixSettingsPagePart22.kt','MiuixSettingsPagePart23.kt','RuntimeLogMiuixPage.kt']
 abi_origins=['preferences/HchatStorage.kt','hooks/items/script/ScriptPluginRuntime.kt','hooks/items/script/ScriptPluginManager.kt','hooks/items/script/ScriptPluginFeature.kt','hooks/items/conversationgroup/ConversationGroupFeature.kt']
 inputs=[main_dir/p for p in FULL]+[ui/p for p in extra]+[root/'app/src/modern/java/de/robv/android/xposed/XC_MethodHook.java',root/'app/src/modern/java/de/robv/android/xposed/XposedBridge.java',main_dir/'utils/HLog.java',main_dir/'preferences/TermsGate.kt']+[main_dir/p for p in abi_origins]
 before={str(p.relative_to(root)):sha(p) for p in inputs}; copies={}; summary={'status':'setup','offline':True,'gradle_invoked':False,'apk_built':False,'device_tested':False,'full_units':FULL,'whole_MiuixSettingsPage_object':True,'whole_EmbeddedComposeOwner':True,'project_peripherals_stubbed':True,'behavior_test':False}; code=2
 run=Path(tempfile.mkdtemp(prefix='run-',dir=report)); prod=run/'production'; stubs=run/'project-abi-stubs'; stubs.mkdir(); out=run/'classes';out.mkdir()
 try:
  for p in inputs:
   dst=prod/p.relative_to(root);dst.parent.mkdir(parents=True,exist_ok=True);dst.write_bytes(p.read_bytes());copies[str(p.relative_to(root))]=sha(dst)
  def text(name):return (prod/(ui/name).relative_to(root)).read_text(encoding='utf-8')
  expected_abi={
   'preferences/HchatStorage.kt':['fun preferences(context: Context, name: String): SharedPreferences'],
   'preferences/TermsGate.kt':['fun isAccepted(context: Context): Boolean'],
   'hooks/items/script/ScriptPluginRuntime.kt':['data class ScriptPlugin(', 'class PluginCatalogSubscription internal constructor(', 'fun unsubscribe()', 'fun subscribePluginCatalog(context: Context, listener: () -> Unit): PluginCatalogSubscription'],
   'hooks/items/script/ScriptPluginManager.kt':['data class ManagedPlugin(', 'val plugin: ScriptPluginRuntime.ScriptPlugin', 'fun listForDisplay(context: Context): List<ManagedPlugin>'],
   'hooks/items/script/ScriptPluginFeature.kt':['const val ID = "script_plugin"'],
   'hooks/items/conversationgroup/ConversationGroupFeature.kt':['const val ID = "conversation_group"'],
   'utils/HLog.java':['public static void e(String message, Throwable throwable)']}
  verified=[]
  for origin,signatures in expected_abi.items():
   source=prod/(main_dir/origin).relative_to(root);tokens=re.sub(r'\s+','',source.read_text(encoding='utf-8'))
   for signature in signatures:
    if re.sub(r'\s+','',signature) not in tokens:raise ValueError('Peripheral ABI changed: '+origin+': '+signature)
   verified.append({'source':origin,'sha256':sha(source),'signatures':signatures,'stubbed':True})
  bridge=prod/'app/src/modern/java/de/robv/android/xposed/XposedBridge.java'
  signature='public static Set<XC_MethodHook.Unhook> hookAllMethods(Class<?> clazz, String methodName, XC_MethodHook callback)'
  if re.sub(r'\s+','',signature) not in re.sub(r'\s+','',bridge.read_text(encoding='utf-8')):raise ValueError('XposedBridge peripheral ABI changed')
  verified.append({'source':str(bridge.relative_to(prod)),'sha256':sha(bridge),'signatures':[signature],'stubbed':True})
  summary['verified_project_abi_origins']=verified
  summary['checker_sha256']=sha(Path(__file__))
  entry=text('MiuixSettingsPage.kt');part2=text('MiuixSettingsPagePart02.kt');part22=text('MiuixSettingsPagePart22.kt')
  extracts=[]
  def extract(origin,pattern):
   src=text(origin);b=block(src,pattern);extracts.append({'origin':origin,'pattern':pattern,'line':src[:src.index(b)].count('\n')+1,'sha256':hashlib.sha256(b.encode()).hexdigest(),'body_unchanged':True});return b
  host=extract('MiuixSettingsPage.kt',r'^object MiuixSettingsPage\s*\{')
  owner=extract('MiuixSettingsPagePart22.kt',r'^class EmbeddedComposeOwner\s*:')
  registry=extract('MiuixSettingsPage.kt',r'^internal class SettingsBackHandlerRegistry\s*\{')
  models=[extract('MiuixSettingsPagePart02.kt',r'^internal enum class MainTab\s*\{'),extract('MiuixSettingsPagePart02.kt',r'^internal sealed class DetailPage\s*\{'),extract('MiuixSettingsPagePart02.kt',r'^internal fun detailPageDepth\('),extract('MiuixSettingsPagePart02.kt',r'^internal fun previousDetailPage\(')]
  model=re.search(r'^internal data class FeatureGroupEntry\(.*?^\)',part2,re.M|re.S)
  if model is None:raise ValueError('FeatureGroupEntry absent')
  models.append(model.group(0));extracts.append({'origin':'MiuixSettingsPagePart02.kt','model':'FeatureGroupEntry','body_unchanged':True})
  theme=extract('MiuixSettingsPagePart02.kt',r'^@Composable\ninternal fun HchatMiuixTheme\(')
  dark=extract('MiuixSettingsPagePart23.kt',r'^internal fun isDarkMode\(')
  local=re.search(r'^internal val LocalSettingsBackHandlerRegistry = .*$',entry,re.M).group(0)
  hostfile=stubs/'ExtractedSettingsHost.kt';hostfile.write_text(IMPORTS+'\n\n'.join([host,owner,registry,local,*models,theme,dark])+'\n',encoding='utf-8')
  boundaries=[];headers=[]
  for name in ['MainSettingsPage','SettingsSearchPage','FeatureGroupSettingsPage']:
   models.append(extract('MiuixSettingsPagePart02.kt',r'^@Composable\ninternal fun '+name+r'\('))
  hostfile.write_text(IMPORTS+'\n\n'.join([host,owner,registry,local,*models,theme,dark])+'\n',encoding='utf-8')
  summary['entire_Main_Search_FeatureGroup_compiled']=True
  for origin,name in [('MiuixSettingsPagePart03.kt','FeatureSettingsPage'),('RuntimeLogMiuixPage.kt','RuntimeLogMiuixPage')]:
   sig=header(text(origin),name);headers.append('@Composable\n'+sig+' { }');boundaries.append({'origin':origin,'signature':sig,'stub':True})
  for obj,origin,names in [('ScriptPluginSettingsMiuixContent','MiuixSettingsPagePart18.kt',['ScriptPluginReadmeDialog','FirstUseAgreementDialog','ScriptPluginManagerPage','ScriptPluginSettingsContent']),('ScriptPluginAgentUi','MiuixSettingsPagePart17.kt',['ScriptPluginAgentWorkspacePage']),('PluginMarketUi','MiuixSettingsPagePart16.kt',['ScriptPluginMarketPage'])]:
   group=[]
   for name in names:
    sig=header(text(origin),name);group.append('@Composable\n'+sig+' { }');boundaries.append({'origin':origin,'signature':sig,'stub':True})
   headers.append('internal object '+obj+' {\n'+'\n'.join(group)+'\n}')
  for origin,name,overload,composable in [
   ('MiuixSettingsPagePart20.kt','PageScaffold',0,True),('MiuixSettingsPagePart20.kt','SettingsCard',0,True),('MiuixSettingsPagePart20.kt','SwitchRow',1,True),
   ('MiuixSettingsPagePart21.kt','ActionRow',0,True),('MiuixSettingsPagePart21.kt','BottomActionBar',0,True),('MiuixSettingsPagePart21.kt','AboutCard',0,True),
   ('MiuixSettingsPagePart22.kt','InsetDivider',0,True),('MiuixSettingsPagePart22.kt','ConfigBackupCard',0,True),('MiuixSettingsPagePart22.kt','GroupLinksCard',0,True),('MiuixSettingsPagePart22.kt','ThanksCard',0,True),
   ('MiuixSettingsPagePart14.kt','FeatureListCard',0,True),('MiuixSettingsPagePart03.kt','MainNavigationBar',0,True),
   ('MiuixSettingsPagePart02.kt','SettingsSearchEntry',0,True),('MiuixSettingsPagePart02.kt','SearchHistorySection',0,True),('MiuixSettingsPagePart02.kt','FeatureSearchResultCard',0,True),('MiuixSettingsPagePart02.kt','PluginSearchResultCard',0,True),('MiuixSettingsPagePart02.kt','SearchPageTopBar',0,True),
   ('MiuixSettingsPagePart02.kt','mainTabSwipe',0,False),('MiuixSettingsPagePart02.kt','featureGroupMenu',0,False),('MiuixSettingsPagePart02.kt','practicalFeatureGroups',0,False),('MiuixSettingsPagePart02.kt','entertainmentFeatureGroups',0,False),('MiuixSettingsPagePart02.kt','filterFeatureSearchResults',0,False),
   ('MiuixSettingsPagePart03.kt','filterPluginSearchResults',0,False),('MiuixSettingsPagePart03.kt','readSearchHistory',0,False),('MiuixSettingsPagePart03.kt','saveSearchHistory',0,False),('MiuixSettingsPagePart03.kt','rememberSearchKeyword',0,False),('MiuixSettingsPagePart21.kt','navigationButtonBottomInset',0,True)]:
   sig=header(text(origin),name,overload);headers.append(('@Composable\n' if composable else '')+sig+' { error("compile-only peripheral") }');boundaries.append({'origin':origin,'signature':sig,'stub':True})
  model=re.search(r'^internal data class FeatureSearchResult\(.*?^\)',part2,re.M|re.S)
  if model is None:raise ValueError('FeatureSearchResult absent')
  headers.append(model.group(0))
  for name in ['UI_PREFS_NAME','KEY_FLOATING_NAV','KEY_GLASS_NAV','NAVIGATION_BUTTON_EXTRA_GAP']:
   declaration=re.search(r'^internal (?:const )?val '+name+r' = .*$',entry,re.M)
   if declaration is None:raise ValueError('Missing UI constant '+name)
   headers.append(declaration.group(0))
  headers.append('internal fun isLiquidGlassSupported(): Boolean = Build.VERSION.SDK_INT >= 33')
  periph=stubs/'PeripheralUi.kt';periph.write_text(IMPORTS+'\n'.join(headers)+'\n',encoding='utf-8')
  others={'ProjectScript.kt':'''package t.mma.hooks.items.script
import android.content.Context
object ScriptPluginRuntime {
 class ScriptPlugin
 class PluginCatalogSubscription { fun unsubscribe() { error("compile-only") } }
 fun subscribePluginCatalog(context: Context, listener: () -> Unit): PluginCatalogSubscription = error("compile-only")
}
object ScriptPluginFeature { const val ID = "script_plugin" }
object ScriptPluginManager {
 data class ManagedPlugin(val plugin: ScriptPluginRuntime.ScriptPlugin)
 fun listForDisplay(context: Context): List<ManagedPlugin> = error("compile-only")
}
''','ProjectStorage.kt':'package t.mma.preferences\nobject HchatStorage { fun preferences(context: android.content.Context, name: String): android.content.SharedPreferences = error("compile-only") }\n','ProjectConversation.kt':'package t.mma.hooks.items.conversationgroup\nobject ConversationGroupFeature { const val ID = "conversation_group" }\n','ProjectTerms.kt':'package t.mma.preferences\nobject TermsGate { fun isAccepted(context: android.content.Context): Boolean = error("compile-only") }\n','ProjectR.kt':'package t.mma\nobject R { object id { const val hchat_settings_page_host = 1 } }\n'}
  kotlin_stubs=[]
  for n,s in others.items():
   p=stubs/n;p.write_text(s,encoding='utf-8');kotlin_stubs.append(p)
  java_stubs={'HLog.java':'''package t.mma.utils; public final class HLog { public static void e(String message, Throwable throwable) { throw new AssertionError("compile-only"); } }''','XposedBridge.java':'''package de.robv.android.xposed; public final class XposedBridge { public static java.util.Set<XC_MethodHook.Unhook> hookAllMethods(Class<?> clazz, String methodName, XC_MethodHook callback) { throw new AssertionError("compile-only"); } }'''}
  java_sources=[]
  for n,s in java_stubs.items():
   p=stubs/n;p.write_text(s,encoding='utf-8');java_sources.append(p)
  summary.update({'run_dir':str(run),'extracted_sources':extracts,'project_ui_boundaries':boundaries,'other_project_stubs':list(others)+list(java_stubs)})
  tc=(args.toolchain or sdk.discover_toolchain()).resolve();java,_,version,plugin,cp=libraries.dependencies(tc,report);cj,compiler,cv,stdlib,_=native.discover_compiler([tc]);jf,javac=native.discover_jdk([tc]);android,api=native.discover_android([tc],None)
  if version!='2.4.0' or cv!=version or api!=36:raise ValueError(f'Expected real SDK36/Kotlin2.4.0, got {api}/{version}/{cv}')
  summary.update({'kotlin_version':version,'compose_plugin':str(plugin),'compose_plugin_sha256':sha(plugin),'android_sdk':api,'android_jar':str(android),'android_sha256':sha(android),'compiler':str(compiler),'compiler_sha256':sha(compiler),'classpath':[str(p) for p in cp]})
  jcp=os.pathsep.join(map(str,cp));javas=java_sources+[prod/(main_dir/'ui/miuix/EmbeddedComposeOwnerInstaller.java').relative_to(root),prod/'app/src/modern/java/de/robv/android/xposed/XC_MethodHook.java']
  options=['--release','17','-encoding','UTF-8','-classpath',jcp,'-d',str(out),*map(str,javas)];argfile=run/'javac.args';argfile.write_text('\n'.join(sdk.arg_quote(v) for v in options)+'\n',encoding='utf-8')
  command=[str(javac),'@'+str(argfile)];(run/'javac-command.json').write_text(json.dumps(command,indent=2),encoding='utf-8');rc=screenshot.run_logged(command,run/'javac.log',args.timeout);summary['javac_exit_code']=rc
  if rc:raise ValueError('javac failed: '+str(run/'javac.log'))
  sources=[prod/(main_dir/p).relative_to(root) for p in FULL if p.endswith('.kt')]+[hostfile,periph,*kotlin_stubs]
  options=['-jvm-target','17','-no-stdlib','-no-reflect','-nowarn','-classpath',os.pathsep.join(map(str,[*cp,out])),'-d',str(out),'-Xplugin='+str(plugin),*map(str,sources)]
  argfile=run/'production.args';argfile.write_text('\n'.join(sdk.arg_quote(v) for v in options)+'\n',encoding='utf-8');ccp=os.pathsep.join(str(p/'*') for p in dict.fromkeys(p.parent for p in cj));command=[str(java),'-Xmx1g','-Dfile.encoding=UTF-8','-cp',ccp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','@'+str(argfile)];(run/'production-command.json').write_text(json.dumps(command,indent=2),encoding='utf-8');summary['status']='compiling';print('Compiling entire new settings files + verbatim full host/owner with real SDK36/Kotlin2.4/Compose',flush=True);rc=screenshot.run_logged(command,run/'production.log',args.timeout);summary['production_exit_code']=rc
  if rc:raise ValueError('Kotlin production compile failed: '+str(run/'production.log'))
  expected=['t/mma/ui/SettingsOpenTrace.class','t/mma/ui/SettingsUI.class','t/mma/ui/UIRegistry.class','t/mma/ui/SettingsEnabledLoader.class','t/mma/ui/miuix/SettingsEnabledMiuixStateKt.class','t/mma/ui/miuix/MiuixSettingsPage.class','t/mma/ui/miuix/EmbeddedComposeOwner.class','t/mma/ui/miuix/EmbeddedComposeRuntime.class','t/mma/ui/miuix/EmbeddedComposeOwnerInstaller.class'];missing=[p for p in expected if not (out/p).is_file()];summary.update({'expected_classes':expected,'missing_classes':missing,'compiled_class_count':len(list(out.rglob('*.class')))})
  if missing:raise ValueError('Missing emitted classes: '+str(missing))
  code=0;summary['status']='passed'
 except (OSError,ValueError,StopIteration,subprocess.TimeoutExpired) as e:
  summary.update({'status':'check_error','error':str(e)});print(str(e),file=sys.stderr)
 finally:
  after={str(p.relative_to(root)):sha(p) for p in inputs};same=before==copies==after;summary.update({'source_sha256_before':before,'compiled_copy_sha256':copies,'source_sha256_after':after,'production_sources_unchanged':same,'exit_code':code})
  if not same:summary.update({'status':'sources_changed','exit_code':2});code=2
  (report/'result.json').write_text(json.dumps(summary,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
 print(f'{summary["status"].upper()}: {report/"result.json"}',flush=True);return code
if __name__=='__main__':raise SystemExit(main())
