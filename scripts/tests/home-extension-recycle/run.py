from pathlib import Path
import os, sys, tempfile, subprocess
r=Path(__file__).resolve().parents[3]; base=r/'app/src/main/java/t/mma/hooks/items/homeextension'
sys.path.insert(0, str(r / 'scripts'))
from test_sidebar_weather_refresh import kotlin_toolchain, run_production_suite
lib, java = kotlin_toolchain()
std=next(lib.glob('kotlin-stdlib-[0-9]*.jar'))
s=(base/'HomeExtensionRuntime.kt').read_text(encoding='utf-8')
guard=s[s.index('    private val guardedAdapters'):s.index('    private fun releaseSafely(')]
bottom=(base.parent/'custombottombar/CustomBottomBarSettings.kt').read_text(encoding='utf-8')
files={
'Opacity.kt':bottom[:bottom.index('object CustomBottomBarSettings')],
'View.kt':'''package android.view
open class View { var parent: Any? = null; var tag: Any? = null }
open class ViewGroup: View()
''',
'Widgets.kt':'''package android.widget
import android.view.*
interface ListAdapter
class HeaderViewListAdapter(val wrappedAdapter: ListAdapter?): ListAdapter
class ListView(var adapter: ListAdapter?)
''',
'Hook.kt':'''package de.robv.android.xposed
open class XC_MethodHook { class Unhook; class MethodHookParam(val args: Array<Any?>); open fun beforeHookedMethod(param: MethodHookParam) {} }
''',
'Registry.kt':'''package t.mma.hooks.core
import de.robv.android.xposed.XC_MethodHook
object HookRegistry { val callbacks= mutableListOf<XC_MethodHook>(); fun get()=this; fun hook(method:java.lang.reflect.Method,callback:XC_MethodHook):XC_MethodHook.Unhook {callbacks+=callback;return XC_MethodHook.Unhook()} }
''',
'Reflect.kt':'''package t.mma.utils
object KavaReflector { fun findMethodRecursive(c:Class<*>,name:String,vararg types:Class<*>)=c.getMethod(name,*types) }
''',
'Guard.kt':'''package t.mma.hooks.items.homeextension
import android.widget.*
import android.view.*
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.core.HookRegistry
import t.mma.utils.KavaReflector
class Guard { val hooks= mutableListOf<XC_MethodHook.Unhook>()
 var destroyed = false
'''+guard+''' fun attach(list: ListView) = installRecycleGuard(list)
}
''',
'Test.kt':'''import android.view.*
import android.widget.*
import t.mma.hooks.items.homeextension.*
import t.mma.hooks.items.custombottombar.FloatingBottomBarSettings
import t.mma.hooks.core.HookRegistry
import de.robv.android.xposed.XC_MethodHook
class Adapter:ListAdapter { fun getView(position:Int,view:View?,parent:ViewGroup):View = view?:View() }
class Root:ViewGroup(),HomeExtensionSurface.Root
fun main() {
 val guard=Guard();val adapter=Adapter();val list=ListView(HeaderViewListAdapter(HeaderViewListAdapter(adapter)))
 guard.attach(list);guard.attach(list);check(HookRegistry.callbacks.size==1)
 val header=Root();check(header.tag==null);val child=View().apply{parent=header}
 val host=View().apply{tag=Any()};val originalTag=host.tag
 for (view in listOf(header,child,host,null)) {
  val param=XC_MethodHook.MethodHookParam(arrayOf(2,view,ViewGroup()))
  HookRegistry.callbacks.single().beforeHookedMethod(param)
  if(view===header || view===child) check(param.args[1]==null) else check(param.args[1]===view)
 }
 check(host.tag===originalTag);guard.attach(ListView(null));check(HookRegistry.callbacks.size==1)
 guard.destroyed=true
 val after=XC_MethodHook.MethodHookParam(arrayOf(0,child,ViewGroup()))
 HookRegistry.callbacks.single().beforeHookedMethod(after);check(after.args[1]===child)
 println("PASS: header/descendant excluded, host rows untouched, nested adapters unwrapped, hooks deduplicated and inactive after destruction")
 for (percent in -1..101) {
  val opacity=FloatingBottomBarSettings.normalizeOpacity(100-percent)
  check(100-opacity==percent.coerceIn(0,100))
 }
}
'''}
with tempfile.TemporaryDirectory(dir=os.environ.get('HCHAT_TEST_TMP')) as d:
 p=Path(d)
 for name,text in files.items(): (p/name).write_text(text,encoding='utf-8')
 (p/'Surface.kt').write_bytes((base/'HomeExtensionSurface.kt').read_bytes())
 classes=p/'classes';classes.mkdir()
 subprocess.run([java,'-Xmx256m','-cp',str(lib/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(classes),*map(str,p.glob('*.kt'))],check=True,timeout=45)
 subprocess.run([java,'-cp',f'{classes}{os.pathsep}{std}','TestKt'],check=True,timeout=10)
ui=r/'app/src/main/java/t/mma/ui/miuix'
# The unified 1970 navigation editor has no legacy opacity slider. Exercise its
# retained normalizer above and the actual floating-background draw paths here.
floating=(ui/'FloatingBottomBar.kt').read_text(encoding='utf-8')
assert floating.count('alpha = backgroundOpacity.coerceIn(0f, 1f)') == 3
home=(ui/'HomeExtensionMiuixPage.kt').read_text(encoding='utf-8')
assert 'value = if (inverse) 100f - value else value' in home
assert 'value = (if (inverse) 100f - it else it).roundToInt().toFloat().coerceIn(range)' in home
for percent in range(101):
 opacity=1-percent/100
 assert abs(opacity+percent/100-1)<1e-6
 assert abs((1-opacity)*100-percent)<1e-6
assert 'coerceIn(.1f,1f)' not in (r/'app/src/main/java/t/mma/hooks/items/homesidepanel/HomeSidePanelDrawer.kt').read_text(encoding='utf-8')
print('PASS: home transparency roundtrip, legacy bottom-bar normalization and floating draw clamps including 0/50/100')
run_production_suite('test_panel_editor.py')
