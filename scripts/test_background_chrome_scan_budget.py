"""Execute production chrome traversal with a large native message tree."""
from pathlib import Path
import subprocess
import tempfile
root=Path(__file__).resolve().parents[1]
s=(root/'app/src/main/java/t/mma/hooks/items/backgroundbeauty/BackgroundBeautyFeature.kt').read_text()
a=s.index('    private fun applyChromeTransparency(');b=s.index('    private fun targetResourceIds(',a)
method=s[a:b].replace('private fun ','fun ')
files={
'View.kt':'''package fixture
open class View(var chrome:Boolean=false,var major:Boolean=false,var bottomBar:Boolean=false,var compose:Boolean=false){
 var parent:View?=null;var isAttachedToWindow=true
}
open class ViewGroup:View(){val children=mutableListOf<View>();val childCount get()=children.size
 fun getChildAt(i:Int)=children[i];fun add(v:View){children.add(v);v.parent=this}}
''',
'Linear.kt':'package android.widget\nclass LinearLayout:fixture.ViewGroup()',
'Main.kt':'''import fixture.*
import java.util.ArrayDeque
object BackgroundBeautySettings{enum class Slot{CHAT,WECHAT,CONTACTS}}
class Snapshot(var slot:BackgroundBeautySettings.Slot)
class Activity(val window:Window)
class Window(val decorView:View)
class HostState(val activity:Activity){val surfaces=linkedMapOf<View,Snapshot>()}
class Runtime(val chatHost:View?){
 val MAX_SCAN_NODES=5000;var visits=0;val painted=mutableSetOf<View>()
 fun resolveBackgroundHost(activity:Activity)=activity.window.decorView
 fun chatBackgroundHost(activity:Activity)=chatHost
 fun isChromeSurface(view:View)=view.chrome
 fun isSystemBarBackground(view:View)=false
 fun isMajorSurface(view:View)=view.major
 fun isBottomBar(view:View):Boolean{visits++;return view.bottomBar}
 fun isFloatingBottomBar(view:View)=false
 fun isComposeSurface(view:View)=view.compose
 fun hasClassName(view:View,name:String)=false
 fun setTransparentSurface(state:HostState,view:View,slot:BackgroundBeautySettings.Slot,clearForeground:Boolean=false,preserveFeedback:Boolean=false){painted.add(view)}
 fun isDescendantOf(view:View,root:View):Boolean{var v:View?=view;while(v!=null){if(v===root)return true;v=v.parent};return false}
METHOD
}
fun main(){
 val root=ViewGroup();val title=View(chrome=true);val list=ViewGroup().apply{major=true};root.add(title);root.add(list)
 val media=ViewGroup();list.add(media)
 repeat(10000){media.add(View(chrome=true))}
 val state=HostState(Activity(Window(root)));val runtime=Runtime(root)
 runtime.applyChromeTransparency(state,BackgroundBeautySettings.Slot.CHAT)
 check(title in runtime.painted && runtime.painted.size==1)
 check(runtime.visits==2)
 val before=runtime.visits
 repeat(1000){runtime.applyChromeTransparency(state,BackgroundBeautySettings.Slot.CHAT)}
 check(runtime.visits-before==2000)
 // Cached live chrome still repairs without a fresh subtree discovery.
 state.surfaces[title]=Snapshot(BackgroundBeautySettings.Slot.CHAT)
 runtime.painted.clear();runtime.applyChromeTransparency(state,BackgroundBeautySettings.Slot.CHAT)
 check(runtime.painted==setOf(title))
 // Homepage pass must avoid the embedded chat entirely while retaining its own toolbar.
 val decor=ViewGroup();val homeTitle=View(chrome=true);decor.add(homeTitle);decor.add(root)
 val homeState=HostState(Activity(Window(decor)));runtime.painted.clear()
 runtime.applyChromeTransparency(homeState,BackgroundBeautySettings.Slot.WECHAT)
 check(homeTitle in runtime.painted && title !in runtime.painted)
 println("PASS production chrome scan: 10000 media children excluded; only 2 branch nodes per pass; cached repair and embedded-chat exclusion preserved")
}
'''.replace('METHOD',method)}
lib=Path('/tmp/pl-kotlin-libs');std=next(lib.glob('kotlin-stdlib-[0-9]*.jar'))
with tempfile.TemporaryDirectory() as td:
 d=Path(td)
 for n,t in files.items():(d/n).write_text(t)
 jar=d/'test.jar'
 subprocess.run(['java','-Xmx256m','-cp',':'.join(map(str,lib.glob('*.jar'))),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(jar),*map(str,d.glob('*.kt'))],check=True,timeout=60)
 subprocess.run(['java','-cp',f'{jar}:{std}','MainKt'],check=True,timeout=20)
a=s.index('    private fun findActivity(owner: Any?): Activity?');b=s.index('    private fun findActivity(owner: Any?, visited:',a)
assert 'if (owner is View) return null' in s[a:b]
print('PASS contextless framework Views leave the hook before reflective field enumeration')
