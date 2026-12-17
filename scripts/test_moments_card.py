"""Exercise MomentsCard profiles and production style/restore/draw; no Gradle/device.
Hook installation has static contract checks plus decoded-host evidence.
"""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / 'app/src/main/java/t/mma'
TOOLCHAIN = next((candidate for candidate in (ROOT / '.toolchain', ROOT.parent / '.toolchain') if (candidate / 'folded-kotlin').exists()), ROOT.parent / '.toolchain')
LIBS = Path(os.environ['PL_KOTLIN_LIBS']) if os.environ.get('PL_KOTLIN_LIBS') else TOOLCHAIN / 'folded-kotlin'
if not LIBS.is_dir() and Path('/tmp/pl-kotlin-libs').is_dir():
    LIBS = Path('/tmp/pl-kotlin-libs')
KOTLIN_JARS = sorted(LIBS.glob('*.jar'))
STD = next((jar for jar in KOTLIN_JARS if jar.name.startswith('kotlin-stdlib-')), None)
if STD is None:
    raise SystemExit(f'Kotlin stdlib jars not found in {LIBS}; set PL_KOTLIN_LIBS')
JAVA = os.environ.get('JAVA') or shutil.which('java')
if JAVA is None:
    java_name = 'java.exe' if os.name == 'nt' else 'java'
    bundled_java = TOOLCHAIN / 'jdk-21.0.13+9' / 'bin' / java_name
    if bundled_java.is_file():
        JAVA = str(bundled_java)
if JAVA is None:
    raise SystemExit('Java executable not found; set JAVA or install Java 21')
source = (BASE / 'hooks/items/moments/MomentsCardFeature.kt').read_text(encoding='utf-8')
profile_start = source.index('internal data class MomentsCardHostProfile')
profile_end = source.index('/** Hooks only the DEX-confirmed', profile_start)
profile_source = source[profile_start:profile_end]
# Execute the production style, restoration and drawable bodies unchanged.
start = source.index('internal class MomentsCardRuntime(')
body = source[start:]
a = body.index('    @Synchronized fun install()')
b = body.index('    private fun style(', a)
body = body[:a] + body[b:]
imports = '''package t.mma.hooks.items.moments
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.*
import android.graphics.drawable.*
import android.os.*
import android.view.*
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import t.mma.hooks.core.*
'''
SOURCES = {
    'Runtime.kt': imports + profile_source + body,
    'Resources.kt': '''package android.content.res
class Configuration { var uiMode=0; companion object { const val UI_MODE_NIGHT_MASK=48;const val UI_MODE_NIGHT_YES=32 } }
class Metrics { var density=2f }
class Resources { val configuration=Configuration();val displayMetrics=Metrics() }
''',
    'Graphics.kt': '''package android.graphics
object Color { const val WHITE=-1;const val TRANSPARENT=0 }
object PixelFormat { const val TRANSLUCENT=-3 }
class Rect(val left:Int,val top:Int,val right:Int,val bottom:Int)
class RectF {var left=0f;var top=0f;var right=0f;var bottom=0f
 fun set(l:Float,t:Float,r:Float,b:Float){left=l;top=t;right=r;bottom=b}
 fun width()=right-left; fun height()=bottom-top; val isEmpty get()=right<=left || bottom<=top
}
open class Shader { enum class TileMode {CLAMP} }
class LinearGradient(l:Float,t:Float,r:Float,b:Float,c:IntArray,p:FloatArray?,m:Shader.TileMode):Shader(){init{allocations++};companion object{var allocations=0}}
class ColorFilter
class Paint(f:Int) { var color=0
 set(v){field=v;alpha=v ushr 24}
 var style=Style.FILL;var strokeWidth=0f;var alpha=255;var colorFilter:ColorFilter?=null;var shader:Shader?=null
 enum class Style{FILL,STROKE};companion object{const val ANTI_ALIAS_FLAG=1}
}
class Canvas {var draws=0;var lastAlpha=255;var lastRadius=0f;var last:List<Float> = emptyList();val ops=mutableListOf<Pair<String,Int>>()
 fun drawRect(r:RectF,p:Paint){draws++;ops+="rect" to p.color}
 fun drawRoundRect(r:RectF,x:Float,y:Float,p:Paint){draws++;lastAlpha=p.alpha;lastRadius=x;ops+="round" to p.color;last=listOf(r.left,r.top,r.right,r.bottom)}}
''',
    'Drawable.kt': '''package android.graphics.drawable
import android.graphics.*
abstract class Drawable {var callback:Any?=null
 open fun onBoundsChange(b:Rect){};abstract fun draw(c:Canvas)
 open fun setAlpha(a:Int){};open fun setColorFilter(f:ColorFilter?){};open fun getOpacity()=0
 fun invalidateSelf(){};fun bounds(l:Int,t:Int,r:Int,b:Int){onBoundsChange(Rect(l,t,r,b))}
}
open class ColorDrawable(var color:Int):Drawable(){override fun draw(c:Canvas){}}
class LayerDrawable(val children:Array<Drawable>):Drawable(){override fun draw(c:Canvas){children.forEach{it.draw(c)}}}
class HostDrawable:Drawable(){override fun draw(c:Canvas){}}
''',
    'View.kt': '''package android.view
import android.content.res.Resources
import android.graphics.drawable.Drawable
open class View {val resources=Resources();var foreground:Drawable?=null
 private val tags=mutableMapOf<Int,Any>();fun setTag(k:Int,v:Any?){if(v==null)tags.remove(k) else tags[k]=v};fun getTag(k:Int):Any?=tags[k]
 var parent:View?=null
 interface OnAttachStateChangeListener{fun onViewAttachedToWindow(v:View);fun onViewDetachedFromWindow(v:View)}
 val attachListeners=mutableListOf<OnAttachStateChangeListener>()
 fun addOnAttachStateChangeListener(l:OnAttachStateChangeListener){attachListeners+=l}
 fun removeOnAttachStateChangeListener(l:OnAttachStateChangeListener){attachListeners-=l}
 var background:Drawable?=null
 set(v){field=v;v?.callback=this}
 var elevation=0f;var translationZ=0f
 var visibility=VISIBLE;var paddingLeft=0;var paddingTop=0;var paddingRight=0;var paddingBottom=0
 fun setPadding(l:Int,t:Int,r:Int,b:Int){paddingLeft=l;paddingTop=t;paddingRight=r;paddingBottom=b}
 companion object {const val GONE=8;const val VISIBLE=0}
}
open class ViewGroup:View()
''',
 'Widget.kt': '''package android.widget
open class AbsListView:android.view.ViewGroup()
open class LinearLayout:android.view.ViewGroup()
''',
 'Holder.kt': 'package qw5\nclass s0\n',
 'Item.kt': 'package el4\nclass b\n',
 'ImproveAbi.kt': '''package yk4
open class d2:android.widget.LinearLayout(){fun getDivider()=android.view.View()}
open class o2:d2(){open fun h(holder:qw5.s0,item:el4.b,index:Int)=true}
open class j2:o2()
open class d1:j2()
open class s2:d1()
abstract class f2:s2(){override fun h(holder:qw5.s0,item:el4.b,index:Int)=super.h(holder,item,index)}
class ConcreteF2:f2()
''',
    'Os.kt': '''package android.os
class Looper {companion object {private val main=Looper();var current:Looper?=main;fun getMainLooper()=main;fun myLooper()=current}}
class Handler(l:Looper) {fun post(r:Runnable):Boolean {queue+=r;return true};companion object{val queue=mutableListOf<Runnable>();fun drain(){val q=queue.toList();queue.clear();q.forEach{it.run()}}}}
''',
    'R.kt': 'package t.mma\nobject R {object id {const val hchat_moments_card_state=0x7f0a7a01}}',
    'Core.kt': '''package t.mma.hooks.core
class FeatureContext
class OwnedHooks(r:(Throwable)->Unit):AutoCloseable{var closed=false;override fun close(){closed=true}}
''',
    'Main.kt': '''package t.mma.hooks.items.moments
import android.view.*
import android.graphics.*
import android.graphics.drawable.*
import android.os.*
import qw5.s0
import el4.b
import java.lang.ref.WeakReference
import t.mma.hooks.core.FeatureContext
private fun runtime(border:Boolean=true)=MomentsCardRuntime(FeatureContext(),border,intArrayOf(1,2,3)){throw it}
private val style=MomentsCardRuntime::class.java.getDeclaredMethod("style",View::class.java,View::class.java).apply{isAccessible=true}
private fun apply(r:MomentsCardRuntime,v:View,d:View?=null){style.invoke(r,v,d)}
private fun padding(v:View)=listOf(v.paddingLeft,v.paddingTop,v.paddingRight,v.paddingBottom)
private fun abandoned(r:MomentsCardRuntime):WeakReference<View>{val v=View();v.background=HostDrawable();apply(r,v);return WeakReference(v)}
 fun main(){
  val legacyProfile=requireNotNull(MomentsCardHostProfile.resolve("8.0.78",3180))
  check(legacyProfile.versionName=="8.0.78" && legacyProfile.versionCode==3180L)
  check(listOf(legacyProfile.legacyMediaClass,legacyProfile.legacyAuxiliaryClass,
   legacyProfile.improveTargetClass,legacyProfile.improveDispatchOwner,
   legacyProfile.improveHolderClass,legacyProfile.improveItemClass)==listOf(
   "com.tencent.mm.plugin.sns.ui.et","com.tencent.mm.plugin.sns.ui.rt",
   "fk4.m2","fk4.m2","vv5.s0","lk4.b"))
  val modernProfile=requireNotNull(MomentsCardHostProfile.resolve("8.0.80",3220))
  check(modernProfile.versionName=="8.0.80" && modernProfile.versionCode==3220L)
  check(listOf(modernProfile.legacyMediaClass,modernProfile.legacyAuxiliaryClass,
   modernProfile.improveTargetClass,modernProfile.improveDispatchOwner,
   modernProfile.improveHolderClass,modernProfile.improveItemClass)==listOf(
   "com.tencent.mm.plugin.sns.ui.bu","com.tencent.mm.plugin.sns.ui.ou",
   "yk4.o2","yk4.f2","qw5.s0","el4.b"))
  val improveTarget=Class.forName(modernProfile.improveTargetClass)
  val improveOwner=Class.forName(modernProfile.improveDispatchOwner)
  check(improveTarget.isAssignableFrom(improveOwner))
  check(ViewGroup::class.java.isAssignableFrom(improveOwner))
  val dividerMethod=improveTarget.getMethod("getDivider")
  check(dividerMethod.declaringClass.name=="yk4.d2" && dividerMethod.declaringClass.isAssignableFrom(improveTarget))
  val improveBind=improveOwner.getDeclaredMethod("h",s0::class.java,b::class.java,Integer.TYPE)
  check(improveBind.declaringClass==improveOwner && improveBind.returnType==java.lang.Boolean.TYPE)
  check(!java.lang.reflect.Modifier.isAbstract(improveBind.modifiers) && !java.lang.reflect.Modifier.isStatic(improveBind.modifiers))
  val improveRow=yk4.ConcreteF2()
  check(improveTarget.isInstance(improveRow) && improveOwner.isInstance(improveRow))
  check(improveBind.invoke(improveRow,s0(),b(),0)==true)
  check(MomentsCardHostProfile.resolve("8.0.78",3220)==null)
  check(MomentsCardHostProfile.resolve("8.0.80",3180)==null)
  check(MomentsCardHostProfile.resolve("8.0.81",3230)==null)
  val r=runtime();val v=View();val bg=HostDrawable();val fg=HostDrawable();val divider=View()
 v.background=bg;v.foreground=fg;v.elevation=7f;v.translationZ=3f;v.setPadding(1,2,3,4)
 apply(r,v,divider);val card=v.background
 check(card is MomentsCardDrawable && v.foreground is LayerDrawable)
 check(v.elevation==0f && v.translationZ==0f)
 check(padding(v)==listOf(37,26,39,40) && divider.visibility==View.GONE)
 repeat(1000){apply(r,v,divider)}
 check(v.background===card && padding(v)==listOf(37,26,39,40))
 repeat(200){
  v.background=HostDrawable();v.foreground=HostDrawable()
  if(it%20==0){System.gc();Thread.sleep(2)}
  apply(r,v,divider)
  check(padding(v)==listOf(37,26,39,40)) {"padding compounded on host rebind"}
 }
 r.close();r.close();check(v.background===bg && v.foreground===fg)
 check(v.elevation==7f && v.translationZ==3f && v.attachListeners.isEmpty())
 check(padding(v)==listOf(1,2,3,4) && divider.visibility==View.VISIBLE)
 apply(r,v);check(v.background===bg)
 val next=runtime(false);apply(next,v);check(v.foreground===fg);next.close();check(v.background===bg && padding(v)==listOf(1,2,3,4))
 val offMain=runtime();apply(offMain,v);Looper.current=Looper();offMain.close();check(Handler.queue.size==1)
 Looper.current=Looper.getMainLooper();Handler.drain();check(v.background===bg && padding(v)==listOf(1,2,3,4))
 val oldGeneration=runtime();apply(oldGeneration,v)
 Looper.current=Looper();oldGeneration.close();Looper.current=Looper.getMainLooper()
 val newGeneration=runtime();apply(newGeneration,v);val currentCard=v.background
 Handler.drain();check(v.background===currentCard);newGeneration.close();check(padding(v)==listOf(1,2,3,4))
 val guarded=runtime();apply(guarded,v);val replacement=HostDrawable();v.background=replacement;guarded.close();check(v.background===replacement && padding(v)==listOf(1,2,3,4) && v.getTag(t.mma.R.id.hchat_moments_card_state)==null)
 val bounded=runtime(false);val many=List(193){View()};many.forEach{apply(bounded,it)}
 check(many.take(192).all{it.background is MomentsCardDrawable} && many.last().background==null);bounded.close();check(many.all{it.background==null})
 val gc=runtime();val weak=abandoned(gc)
 repeat(60){if(weak.get()!=null){System.gc();Thread.sleep(10)}}
 check(weak.get()==null){"Card index retained host Drawable.Callback/View cycle"};gc.close()
 // No border is required to distinguish the card from its gutters/gap.
 val surface=Canvas();val outlined=MomentsCardDrawable(2f,12,12,0xFFF3F3F3.toInt(),null,surround=Color.WHITE)
 outlined.bounds(0,0,200,100);outlined.draw(surface)
 check(surface.ops==listOf("rect" to Color.WHITE,"round" to 0xFFF3F3F3.toInt()))
 val theme=android.content.res.Resources();theme.configuration.uiMode=32
 val dark=Canvas();val darkCard=MomentsCardDrawable(2f,12,12,0xFFF3F3F3.toInt(),null,surround=Color.WHITE,themeResources=theme)
 darkCard.bounds(0,0,200,100);darkCard.draw(dark)
 check(dark.ops==listOf("rect" to 0xFF191919.toInt(),"round" to 0xFF232323.toInt()))
 darkCard.setAlpha(128);theme.configuration.uiMode=16
 val switched=Canvas();darkCard.draw(switched)
 check(switched.ops==listOf("rect" to Color.WHITE,"round" to 0xFFF3F3F3.toInt()) && switched.lastAlpha==128)
 theme.configuration.uiMode=32;val switchedBack=Canvas();darkCard.draw(switchedBack)
 check(switchedBack.ops==listOf("rect" to 0xFF191919.toInt(),"round" to 0xFF232323.toInt()) && switchedBack.lastAlpha==128)
 val list=android.widget.AbsListView();val listOriginal=HostDrawable();list.background=listOriginal
 val row=View();row.parent=list;val owner=runtime(false);apply(owner,row)
 check(list.background is ColorDrawable);owner.close();check(list.background===listOriginal && row.attachListeners.isEmpty())
 val late=View();val lateOwner=runtime(false);apply(lateOwner,late);late.parent=list
 late.attachListeners.toList().forEach{it.onViewAttachedToWindow(late)}
 check(list.background is ColorDrawable);val hostReplacement=HostDrawable();list.background=hostReplacement
 lateOwner.close();check(list.background===hostReplacement && late.attachListeners.isEmpty())
 val canvas=Canvas();val fill=MomentsCardDrawable(2f,12,12,-1,null)
 fill.bounds(0,0,200,100);fill.draw(canvas);check(canvas.last==listOf(12f,0f,188f,88f))
 val stroke=MomentsCardDrawable(2f,12,12,0,intArrayOf(1,2,3));val before=LinearGradient.allocations
 stroke.bounds(0,0,200,100);check(LinearGradient.allocations==before+1)
 repeat(1000){stroke.draw(canvas)};check(LinearGradient.allocations==before+1)
 check(canvas.last==listOf(14f,2f,186f,86f))
 check(canvas.lastAlpha==255 && canvas.lastRadius==42f)
 stroke.setAlpha(128);stroke.draw(canvas);check(canvas.lastAlpha==128)
 stroke.setAlpha(255)
 stroke.bounds(0,0,220,100);check(LinearGradient.allocations==before+2)
 println("PASS production style/restore/draw bodies: 6dp gap, 2dp inset stroke, repeated bind, off/on, stale guard, main-thread cleanup, host replacement, 192-view cap, collectible callback cycle, no gradient allocations during draw")
}
''',
}
# Integration checks complement execution; they do not establish live WeChat compatibility.
registry = (BASE / 'hooks/core/FeatureRegistry.kt').read_text(encoding='utf-8')
groups = (BASE / 'ui/miuix/MiuixSettingsPagePart02.kt').read_text(encoding='utf-8')
route = (BASE / 'ui/miuix/MiuixSettingsPagePart03.kt').read_text(encoding='utf-8')
toggles = (BASE / 'ui/FeatureToggleRegistry.kt').read_text(encoding='utf-8')
assert 'MomentsCardFeature()' in registry
assert 't.mma.hooks.items.moments.MomentsCardFeature.ID' in groups
assert 'MomentsCardMiuixPage' in route
assert '"moments_card_mode" to Toggle("Hchat_moments_card_config", "enable")' in toggles
assert 'FeatureSettingsProvider.CATEGORY_PRACTICAL, true' in source
assert 'PreferenceRuntimeOwner(' in source and 'trackResource { owner.close() }' in source
assert 'restartOnChange = true' in source and 'private val hooks = OwnedHooks(report)' in source
assert 'WeChatVersionApi.build(context.hostContext(), loader)' in source
assert 'target.isAssignableFrom(dispatchOwner)' in source
assert '"yk4.o2", "yk4.f2", "qw5.s0", "el4.b"' in source
assert 'KavaReflector.findMethod(target, "getDivider")' in source
assert 'method.returnType == java.lang.Boolean.TYPE' in source
assert 'confirmed target set incomplete:' in source
assert 'fun install(): Boolean' in source
assert 'if (!runtime.install())' in source
assert '将在 DexReady 时重试' in source
assert source.index('if (createHandle == null)') < source.index('legacyCreateInstalled = true')
assert source.index('if (bindHandle == null)') < source.index('legacyBindInstalled = true')
assert source.rindex('if (bindHandle == null)') < source.index('improveInstalled = true')
assert 'OnScrollListener' not in source and 'ValueAnimator' not in source
tmp_root = TOOLCHAIN / 'ct-tmp'
tmp_root.mkdir(parents=True, exist_ok=True)
with tempfile.TemporaryDirectory(prefix='pl-moments-card-behavior-', dir=tmp_root) as td:
    path = Path(td)
    for name, value in SOURCES.items():
        (path / name).write_text(value, encoding='utf-8')
    classes = path / 'classes'
    classes.mkdir()
    subprocess.run([JAVA, '-Xmx256m', '-cp', os.pathsep.join(map(str, KOTLIN_JARS)),
                    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                    '-classpath', str(STD), '-d', str(classes), *map(str, path.glob('*.kt')),
                    str(BASE / 'hooks/items/moments/MomentsCardSettings.kt')], check=True, timeout=60)
    subprocess.run([JAVA, '-cp', os.pathsep.join((str(classes), str(STD))),
                    't.mma.hooks.items.moments.MainKt'], check=True, timeout=20)
print('PASS profiles: exact 8.0.78/3180 and 8.0.80/3220 pairs; mismatches fail closed')
print('PASS 8.0.80 DEX-shaped inheritance fixture: f2 -> s2 -> d1 -> j2 -> o2 -> d2 -> LinearLayout; f2.h dispatches through o2.h and inherits d2.getDivider')
print('PASS static integration: profile-driven Hook signatures, verified ViewGroup/target assignability, inherited divider lookup, success-only installed state; no scroll listener/animation')
