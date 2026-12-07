"""Remote fixture compiles complete production read-only probe; no measure/layout emulation."""
from pathlib import Path
import subprocess
import tempfile
ROOT=Path(__file__).resolve().parents[1]
LIB=Path('/tmp/pl-kotlin-libs')
PROBE=ROOT/'app/src/main/java/t/mma/hooks/items/hchatextra/MessageMediaGeometryProbe.kt'
files={
'Os.kt':'''package android.os
object Looper {var main=true;private val token=Any();fun myLooper():Any?=if(main) token else null;fun getMainLooper()=token}
''',
'View.kt':'''package android.view
class Context
class Drawable {val intrinsicWidth=20;val intrinsicHeight=40}
open class View {
 val context=Context();var isAttachedToWindow=true
 var layoutParams:ViewGroup.LayoutParams?=ViewGroup.LayoutParams(120,240)
 val left=0;val top=0;val right=120;val bottom=240;val measuredWidth=120;val measuredHeight=240
 val scaleX=1f;val scaleY=1f;val translationX=0f;val translationY=0f
 val paddingLeft=1;val paddingTop=2;val paddingRight=3;val paddingBottom=4;val minimumWidth=0;val minimumHeight=0
 open val background:Drawable?=null
 fun postOnAnimation(r:Runnable){jobs.add(r)}
 companion object {val jobs=mutableListOf<Runnable>();fun flush(){val pending=jobs.toList();jobs.clear();pending.forEach{it.run()}}}
}
open class ViewGroup:View(){
 open class LayoutParams(val width:Int,val height:Int)
 class MarginLayoutParams:LayoutParams(120,240){val leftMargin=1;val topMargin=2;val rightMargin=3;val bottomMargin=4;val marginStart=5;val marginEnd=6}
 val children=mutableListOf<View>();val childCount get()=children.size
 fun getChildAt(i:Int)=children[i]
}
''',
'Widget.kt':'''package android.widget
import android.view.*
class Matrix {fun toShortString()="identity"}
class ImageView:View(){val drawable:Drawable?=Drawable();val scaleType="FIT_CENTER";val imageMatrix=Matrix()}
class LinearLayout:ViewGroup(){class LayoutParams:ViewGroup.LayoutParams(120,240){val weight=1f;val gravity=5}}
''',
'Log.kt':'''package t.mma.utils
import android.view.Context
object RuntimeLogStore {var enabled=false;val lines=mutableListOf<String>();fun isEnabled(c:Context)=enabled;fun log(l:String,m:String){lines.add(m)}}
object HLog {var errors=0;fun e(m:String,e:Throwable){errors++}}
''',
'Main.kt':'''package t.mma.hooks.items.hchatextra
import android.view.*
import android.widget.*
import android.os.Looper
import t.mma.utils.*
fun main(){
 val row=ViewGroup();repeat(60){row.children.add(ImageView())};val msg=Any()
 MessageMediaGeometryProbe.capture(row,true,msg);check(RuntimeLogStore.lines.isEmpty() && View.jobs.isEmpty())
 RuntimeLogStore.enabled=true;Looper.main=false
 MessageMediaGeometryProbe.capture(row,true,msg);check(View.jobs.isEmpty());Looper.main=true
 MessageMediaGeometryProbe.capture(row,true,msg);repeat(100){MessageMediaGeometryProbe.capture(row,true,msg)}
 check(RuntimeLogStore.lines.size==1 && View.jobs.size==1)
 check(RuntimeLogStore.lines.last().count{it=='#'}==24)
 check(RuntimeLogStore.lines.last().contains("row="+System.identityHashCode(row)))
 MessageMediaGeometryProbe.capture(row,false,Any());View.flush();check(RuntimeLogStore.lines.size==1)
 val one=Any();val two=Any()
 MessageMediaGeometryProbe.capture(row,true,one);MessageMediaGeometryProbe.capture(row,true,two)
 View.flush();check(RuntimeLogStore.lines.size==4)
 val detached=View();MessageMediaGeometryProbe.capture(detached,true,Any());detached.isAttachedToWindow=false
 View.flush();check(RuntimeLogStore.lines.size==5)
 val broken=object:View(){override val background:Drawable? get()=error("getter failed")}
 MessageMediaGeometryProbe.capture(broken,true,Any());View.flush();check(HLog.errors==1)
 repeat(40){MessageMediaGeometryProbe.capture(View(),true,Any());View.flush()}
 check(RuntimeLogStore.lines.size<=24 && View.jobs.isEmpty())
 println("PASS complete production probe: off/main guards, repeated same-message dedup, nonimage/rebind token cancellation, detach, getter isolation, 24 nodes, total <=24 logs")
}
'''
}
with tempfile.TemporaryDirectory(prefix='media-probe-') as directory:
 out=Path(directory)
 for name,text in files.items():(out/name).write_text(text)
 std=next(LIB.glob('kotlin-stdlib-[0-9]*.jar'));jar=out/'test.jar'
 subprocess.run(['java','-Xmx256m','-cp',str(LIB/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(jar),*map(str,out.glob('*.kt')),str(PROBE)],check=True,timeout=60)
 subprocess.run(['java','-ea','-cp',str(jar)+':'+str(std),'t.mma.hooks.items.hchatextra.MainKt'],check=True,timeout=20)
