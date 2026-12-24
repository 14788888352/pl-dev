"""Execute the complete production capsule dialog with observable native-view ports.

No Gradle, device or screenshot claims. The real Android SDK ABI is checked by
test_quote_ai_menu.py; the real ownership classifier is exercised there too.
Canvas/Bitmap ports below record draw calls, not Android raster pixels or layout.
"""
from pathlib import Path
import os
import runpy
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / "app/src/main/java/t/mma/hooks/items/messagemenuaggregate"
tools = runpy.run_path(str(Path(__file__).with_name("test_message_menu_settings_ui.py")))
STUBS = {name: tools["STUBS"][name] for name in ("Context.kt", "Storage.kt", "FeatureSettings.kt", "Log.kt")}
STUBS["Context.kt"] = STUBS["Context.kt"].replace(
    "open class Context { val packageManager=PackageManager() }",
    "open class Context { val packageManager=PackageManager(); val resources=android.content.res.Resources() }")
STUBS |= {
    "Resources.kt": r'''package android.content.res
class Configuration {var uiMode=0;companion object {const val UI_MODE_NIGHT_MASK=48;const val UI_MODE_NIGHT_YES=32}}
class Metrics {var density=1f;var widthPixels=400;var heightPixels=800}
class Resources {val displayMetrics=Metrics();val configuration=Configuration()}
class ColorStateList(val color:Int) {companion object{fun valueOf(c:Int)=ColorStateList(c)}}
''',
    "Os.kt": '''package android.os
object Build {object VERSION {var SDK_INT=36}}
''',
    "Graphics.kt": r'''package android.graphics
object Color {
 const val TRANSPARENT=0;const val WHITE=-1
 fun parseColor(v:String):Int {val n=v.removePrefix("#").toLong(16);return if(v.length==7)(n or 0xff000000L).toInt() else n.toInt()}
}
data class Rect(var left:Int=0,var top:Int=0,var right:Int=0,var bottom:Int=0) {
 constructor(other:Rect):this(other.left,other.top,other.right,other.bottom)
 fun set(a:Int,b:Int,c:Int,d:Int){left=a;top=b;right=c;bottom=d}
}
data class DrawRecord(val bounds:Rect,val tint:Int?,val alpha:Int)
class Bitmap private constructor(val width:Int,val height:Int) {
 enum class Config {ARGB_8888}
 val draws=mutableListOf<DrawRecord>();var recycled=false
 fun recycle(){recycled=true}
 companion object {
  val created=mutableListOf<Bitmap>()
  fun createBitmap(w:Int,h:Int,config:Config)=Bitmap(w,h).also{created+=it}
 }
}
class Canvas(val bitmap:Bitmap) {
 fun record(bounds:Rect,tint:Int?,alpha:Int){bitmap.draws+=DrawRecord(Rect(bounds),tint,alpha)}
}
class Typeface {companion object {const val NORMAL=0;fun create(name:String,style:Int)=Typeface()}}
''',
    "Drawables.kt": r'''package android.graphics.drawable
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
open class Drawable {
 var tint:Int?=null;var alpha=255
 var bounds=Rect()
  set(value){field.set(value.left,value.top,value.right,value.bottom)}
 // Android Drawable's default ConstantState is null, including custom drawables.
 open val constantState:ConstantState?=null
 open class ConstantState {open fun newDrawable(r:Resources)=Drawable()}
 fun mutate()=this
 fun setTint(c:Int){tint=c}
 fun setBounds(a:Int,b:Int,c:Int,d:Int){bounds.set(a,b,c,d)}
 open fun draw(canvas:Canvas){}
}
class BitmapDrawable(val resources:Resources,val bitmap:Bitmap):Drawable()
class ColorDrawable(val color:Int):Drawable()
class GradientDrawable:Drawable() {var fill=0;var cornerRadius=0f;fun setColor(c:Int){fill=c}}
class RippleDrawable(val color:android.content.res.ColorStateList,val content:GradientDrawable,val mask:GradientDrawable):Drawable()
''',
    "Text.kt": '''package android.text
object TextUtils {enum class TruncateAt {END}}
''',
    "View.kt": r'''package android.view
import android.content.Context
import android.graphics.drawable.Drawable
open class View(val context:Context) {
 val resources get()=context.resources
 var width=0;var height=0;var minimumHeight=0
 var background:Drawable?=null;var isEnabled=true;var alpha=1f
 var contentDescription:CharSequence?=null;var importantForAccessibility=0
 var isAccessibilityHeading=false;var clipToOutline=false
 var layoutParams:ViewGroup.LayoutParams?=null
 var padding=listOf(0,0,0,0)
 var click:(()->Unit)?=null;var isClickable=false;var isFocusable=false
 private var pressed=false
 fun setOnClickListener(f:()->Unit){click=f;isClickable=true}
 fun performClick(){if(isEnabled)click?.invoke()}
 open fun dispatchTouchEvent(event:MotionEvent)=onTouchEvent(event)
 open fun onTouchEvent(event:MotionEvent):Boolean {
  if(!isClickable)return false
  when(event.actionMasked){
   MotionEvent.ACTION_DOWN -> pressed=isEnabled
   MotionEvent.ACTION_MOVE -> if(event.x !in 0f..width.toFloat()||event.y !in 0f..height.toFloat())pressed=false
   MotionEvent.ACTION_CANCEL -> pressed=false
   MotionEvent.ACTION_UP -> {if(pressed&&event.x in 0f..width.toFloat()&&event.y in 0f..height.toFloat())performClick();pressed=false}
  };return true
 }
 fun setPadding(a:Int,b:Int,c:Int,d:Int){padding=listOf(a,b,c,d)}
 fun setPaddingRelative(a:Int,b:Int,c:Int,d:Int)=setPadding(a,b,c,d)
 fun setBackgroundColor(c:Int){background=android.graphics.drawable.ColorDrawable(c)}
 companion object {const val IMPORTANT_FOR_ACCESSIBILITY_NO=2}
 object MeasureSpec {
  const val UNSPECIFIED=0;const val AT_MOST=Int.MIN_VALUE;const val EXACTLY=1073741824
  fun getMode(s:Int)=s and -1073741824
  fun getSize(s:Int)=s and 1073741823
  fun makeMeasureSpec(s:Int,mode:Int)=(s and 1073741823) or mode
 }
}
open class ViewGroup(c:Context):View(c) {
 open class LayoutParams(var width:Int,var height:Int)
 val children=mutableListOf<View>()
 var descendantFocusability=0
 open fun onInterceptTouchEvent(event:MotionEvent)=false
 override fun dispatchTouchEvent(event:MotionEvent):Boolean {
  if(!onInterceptTouchEvent(event))for(child in children.asReversed())
   if(child.dispatchTouchEvent(event))return true
  return onTouchEvent(event)
 }
 fun addView(v:View){children+=v}
 fun addView(v:View,p:LayoutParams){v.layoutParams=p;children+=v}
 companion object {const val FOCUS_BLOCK_DESCENDANTS=393216}
}
class MotionEvent(val actionMasked:Int,val x:Float,val y:Float) {
 companion object {const val ACTION_DOWN=0;const val ACTION_UP=1;const val ACTION_MOVE=2;const val ACTION_CANCEL=3}
}
object Gravity {const val START=1;const val CENTER_VERTICAL=2;const val CENTER=4;const val END=8}
class Window(c:Context) {
 val decorView=View(c).apply{width=400;height=800}
 var layout=0 to 0;var appliedGravity=0;var dim=0f
 fun setBackgroundDrawable(d:Drawable){}
 fun setLayout(w:Int,h:Int){layout=w to h}
 fun setGravity(g:Int){appliedGravity=g}
 fun addFlags(f:Int){}
 fun setDimAmount(v:Float){dim=v}
 companion object {const val FEATURE_NO_TITLE=1}
}
object WindowManager {object LayoutParams {const val WRAP_CONTENT=-2;const val FLAG_DIM_BEHIND=2}}
class MenuItem(val itemId:Int,val title:CharSequence) {
 var isEnabled=true;var isVisible=true;var icon:Drawable?=null
}
''',
    "Widgets.kt": r'''package android.widget
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
open class LinearLayout(c:Context):ViewGroup(c) {
 var orientation=VERTICAL;var gravity=0
 class LayoutParams(w:Int,h:Int,var weight:Float=0f):ViewGroup.LayoutParams(w,h) {
  var topMargin=0;var bottomMargin=0;var marginStart=0;var marginEnd=0;var gravity=0
 }
 companion object {const val HORIZONTAL=0;const val VERTICAL=1}
}
open class FrameLayout(c:Context):ViewGroup(c) {
 class LayoutParams(w:Int,h:Int,val gravity:Int):ViewGroup.LayoutParams(w,h)
}
class TextView(c:Context):View(c) {
 var text:CharSequence?=null;var textSize=0f;var gravity=0;var minHeight=0
 var typeface:Typeface?=null;var ink=0;var maxLines=Int.MAX_VALUE
 var ellipsize:android.text.TextUtils.TruncateAt?=null
 var compoundDrawablePadding=0;var compound:Drawable?=null
 fun setTextColor(c:Int){ink=c}
 fun setCompoundDrawablesRelative(a:Drawable?,b:Drawable?,c:Drawable?,d:Drawable?){compound=a}
}
class ImageView(c:Context):View(c) {
 enum class ScaleType {FIT_CENTER}
 var scaleType=ScaleType.FIT_CENTER;var drawable:Drawable?=null
 fun setImageDrawable(d:Drawable){drawable=d}
}
open class ScrollView(c:Context):ViewGroup(c) {
 var measuredWidth=0;var measuredHeight=0
 open fun onMeasure(w:Int,h:Int){measuredWidth=w;measuredHeight=h}
}
''',
    "Activity.kt": r'''package android.app
class Activity:android.content.Context() {val window=android.view.Window(this)}
class Dialog(c:android.content.Context) {
 companion object {lateinit var last:Dialog}
 init {last=this}
 val window=android.view.Window(c)
 lateinit var root:android.view.View
 var showing=false;var outside=false;var callback:(()->Unit)?=null
 fun requestWindowFeature(f:Int){}
 fun setCanceledOnTouchOutside(v:Boolean){outside=v}
 fun setContentView(v:android.view.View){root=v}
 fun setOnDismissListener(f:(()->Unit)?){callback=f}
 fun show(){showing=true}
 fun dismiss(){if(showing){showing=false;callback?.invoke()}}
}
''',
    "Apis.kt": r'''package t.mma.hooks.api.message
object SingleMessageMenuLocator {const val HCHAT_REPEAT_MENU_ITEM_ID=0x48435250}
object SingleMessageMenuAggregateApi {
 const val GROUP_TITLE="Hchat"
 // Dialog input is already verified by the production aggregate API. That
 // classifier's real IDs/identity checks are covered in test_quote_ai_menu.py.
  fun isModuleAction(item:android.view.MenuItem)=item.itemId in setOf(0x48435250,0x48434544,0x48435141,0x4843414E)
}
''',
    "Monet.kt": r'''package t.mma.hooks.items.monetengine
data class SurfaceColors(val surface:Int,val surfaceHigh:Int,val divider:Int,val primary:Int,val primaryContainer:Int)
object MonetSurfaces {var colors:SurfaceColors?=null;fun current(dark:Boolean)=colors}
''',
    "Main.kt": r'''package t.mma.hooks.items.messagemenuaggregate
import android.app.Activity
import android.app.Dialog
import android.graphics.*
import android.graphics.drawable.*
import android.view.*
import android.widget.*
import t.mma.preferences.HchatStorage
import t.mma.hooks.items.monetengine.*
import t.mma.utils.HLog
private class CloneableDrawable:Drawable() {
 override val constantState=object:ConstantState(){override fun newDrawable(r:android.content.res.Resources)=CloneableDrawable()}
 override fun draw(canvas:Canvas){error("cloneable icons must use their independent ConstantState copy")}
}
private class SelfDrawn(private val fail:Boolean=false):Drawable() {
 var drawCalls=0
 override fun draw(canvas:Canvas){
  drawCalls++;canvas.record(bounds,tint,alpha)
  if(fail)error("self-drawn icon failed")
 }
}
private fun root()=Dialog.last.root as LinearLayout
private fun scroll()=root().children[1] as ScrollView
private fun list()=scroll().children.single() as LinearLayout
private fun rows()=list().children.filterIsInstance<LinearLayout>()
private fun heading()=list().children.filterIsInstance<TextView>().map{it.text.toString()}
private fun fill(v:View)=((v.background as RippleDrawable).content).fill
private fun titles(row:LinearLayout)=row.children.filterIsInstance<FrameLayout>().map{tile ->
 (tile.children.last() as TextView).text.toString()}
fun main(){
 val c=Activity();val p=HchatStorage.prefs
 val repeat=MenuItem(0x48435250,"复读")
 val edit=MenuItem(0x48434544,"编辑消息").also{it.isEnabled=false}
  val quote=MenuItem(0x48435141,"一个很长的模块功能标题").also{it.icon=CloneableDrawable()}
  val a=MenuItem(0x48486001,"问豆包").also{it.icon=CloneableDrawable()}
 val b=MenuItem(0x48486002,"第二个插件");val d=MenuItem(0x48486003,"第三个插件")
 val actions=listOf(a,repeat,b,edit,quote,d)
 var calls=0;var selected:MenuItem?=null
 fun show(items:List<MenuItem> = actions)=MessageMenuAggregateDialog.show(c,items){calls++;selected=it}
 var lease=show()
 check(Dialog.last.showing&&Dialog.last.outside)
 check(heading()==listOf("模块功能 · 3","插件功能 · 3"))
 check(rows().map(::titles)==listOf(listOf("复读","编辑消息"),listOf("一个很长的模块功能标题"),listOf("问豆包","第二个插件"),listOf("第三个插件")))
 check(list().children.count{it.javaClass==View::class.java}==1)
 for(row in rows()){
  check(row.children.size==2)
  for((index,tile) in row.children.withIndex()){
   val lp=tile.layoutParams as LinearLayout.LayoutParams
   check(lp.width==0&&lp.weight==1f&&lp.marginStart==(if(index==0)0 else 8))
   if(tile is FrameLayout){
    check(lp.height==-2) { "weighted row must measure real content, including an odd final item" }
    check(tile.minimumHeight==48&&tile.padding==listOf(10,8,10,8)&&(tile.background as RippleDrawable).content.cornerRadius>=1000f)
    val text=tile.children.last() as TextView
    check(text.maxLines==2&&text.ellipsize==android.text.TextUtils.TruncateAt.END)
    check(text.gravity==Gravity.CENTER)
    val textLayout=text.layoutParams as FrameLayout.LayoutParams
    check(textLayout.width==-1&&textLayout.height==-2&&textLayout.gravity==Gravity.CENTER)
    check(text.padding[0]==text.padding[2]&&text.padding[0]==if(tile.children.size>1)30 else 0)
    check(tile.children.all{!it.isClickable&&!it.isFocusable})
    check(tile.descendantFocusability==ViewGroup.FOCUS_BLOCK_DESCENDANTS)
    check(tile.contentDescription==text.text)
   } else check(lp.height==0)
  }
 }
 check(fill(rows()[0].children[0])!=fill(rows()[2].children[0]))
 val disabled=rows()[0].children[1];check(!disabled.isEnabled&&disabled.alpha==.45f)
 disabled.performClick();check(calls==0&&Dialog.last.showing)
 val limit=(800*.55f).toInt();scroll().onMeasure(400,View.MeasureSpec.makeMeasureSpec(800,View.MeasureSpec.EXACTLY))
 check(View.MeasureSpec.getMode(scroll().measuredHeight)==View.MeasureSpec.AT_MOST&&View.MeasureSpec.getSize(scroll().measuredHeight)==limit)
 check(Dialog.last.window.layout.first==360)
 // Cloning before resize/tint leaves native MenuItem icons untouched.
 val shownIcon=(rows()[2].children[0] as FrameLayout).children.first() as ImageView
  check(shownIcon.drawable!==a.icon&&a.icon!!.tint==null&&a.icon!!.bounds==Rect())
  check(shownIcon.drawable is CloneableDrawable)
 val pluginTile=rows()[2].children[0];pluginTile.performClick();pluginTile.performClick()
 check(calls==1&&selected===a&&!Dialog.last.showing);lease.close();check(calls==1)
 lease=show();(root().children.last() as TextView).performClick();check(calls==2&&selected==null);lease.close()
 lease=show();val stale=rows()[0].children[0];lease.close();stale.click!!.invoke();check(calls==2)
 lease=show();a.isVisible=false;rows()[2].children[0].performClick();check(calls==2);a.isVisible=true
 Dialog.last.dismiss();check(calls==3&&selected==null);lease.close()
 // Exercise DOWN/UP through the production capsule's ViewGroup boundary, including
 // a hostile clickable child. These are touch-routing ports, not Android layout.
 var childClicks=0
 val plain=FrameLayout(c).apply{width=170;height=48;setOnClickListener{error("plain parent stole child tap")}}
 plain.addView(TextView(c).apply{width=170;height=48;setOnClickListener{childClicks++}})
 plain.dispatchTouchEvent(MotionEvent(0,85f,24f));plain.dispatchTouchEvent(MotionEvent(1,85f,24f))
 check(childClicks==1) { "negative control must allow a clickable child to consume input" }
 for(item in actions.filter{it.isEnabled})for(point in listOf(2f to 24f,168f to 24f,85f to 2f,85f to 46f,21f to 24f,85f to 24f)){
  val before=calls;lease=show(listOf(item))
  val tile=rows().single().children.first() as FrameLayout
  tile.width=170;tile.height=48
  tile.children.forEach{it.width=170;it.height=48;it.setOnClickListener{childClicks++}}
  tile.dispatchTouchEvent(MotionEvent(0,point.first,point.second))
  check(calls==before&&Dialog.last.showing)
  tile.dispatchTouchEvent(MotionEvent(1,point.first,point.second))
  tile.dispatchTouchEvent(MotionEvent(1,point.first,point.second))
  check(calls==before+1&&selected===item&&childClicks==1&&!Dialog.last.showing)
  lease.close()
 }
 lease=show(listOf(edit));val disabledTile=rows().single().children.first() as FrameLayout
 disabledTile.width=170;disabledTile.height=48
 val beforeDisabled=calls
 disabledTile.dispatchTouchEvent(MotionEvent(0,85f,24f));disabledTile.dispatchTouchEvent(MotionEvent(1,85f,24f))
 check(calls==beforeDisabled&&Dialog.last.showing);lease.close()
 for(end in listOf(MotionEvent(3,85f,24f),MotionEvent(1,190f,24f))){
  lease=show(listOf(a));val tile=rows().single().children.first() as FrameLayout
  tile.width=170;tile.height=48;val before=calls
  tile.dispatchTouchEvent(MotionEvent(0,85f,24f));tile.dispatchTouchEvent(end)
  if(end.actionMasked==3)tile.dispatchTouchEvent(MotionEvent(1,85f,24f))
  check(calls==before&&Dialog.last.showing);lease.close()
 }
 // A single section has no empty header/divider; an odd item stays half-width.
 lease=show(listOf(a));check(heading()==listOf("插件功能 · 1")&&rows().single().children.size==2)
 check(list().children.none{it.javaClass==View::class.java});lease.close()
 p.strings[MessageMenuAggregateSettings.KEY_PANEL_COLOR]="#80112233"
 p.strings[MessageMenuAggregateSettings.KEY_MODULE_CAPSULE_COLOR]="#FFEEDD"
 p.strings[MessageMenuAggregateSettings.KEY_PLUGIN_CAPSULE_COLOR]="#112244"
 p.strings[MessageMenuAggregateSettings.KEY_FOREGROUND_COLOR]="#CCFFAA"
 lease=show()
 check((root().background as GradientDrawable).fill==0x80112233.toInt())
 check(fill(rows()[0].children[0])==0xffffeedd.toInt()&&fill(rows()[2].children[0])==0xff112244.toInt())
  check(((rows()[2].children[0] as FrameLayout).children.first() as ImageView).drawable!!.tint==0xffccffaa.toInt())
  check(a.icon!!.tint==null&&(root().children.last() as TextView).ink==0xffccffaa.toInt());lease.close()
  // Real custom Drawable default: no ConstantState. Exercise draw and inspect
  // the independent bitmap's recorded commands; these are not pixel evidence.
  check(Drawable().constantState==null)
  val analysis=SelfDrawn().apply{setBounds(3,-7,41,29);tint=0xff123456.toInt();alpha=137}
  val scripted=SelfDrawn().apply{setBounds(-2,5,17,53);tint=0xff654321.toInt();alpha=89}
  val analysisBounds=Rect(analysis.bounds);val scriptBounds=Rect(scripted.bounds)
  val analysisItem=MenuItem(0x4843414E,"分析").also{it.icon=analysis}
  val scriptItem=MenuItem(0x48486004,"脚本自绘").also{it.icon=scripted}
  val errorsBefore=HLog.errors.size
  lease=show(listOf(analysisItem,scriptItem))
  check(heading()==listOf("模块功能 · 1","插件功能 · 1"))
  for((index,source) in listOf(analysis,scripted).withIndex()){
   val tile=rows()[index].children.first() as FrameLayout
   val copy=(tile.children.first() as ImageView).drawable as BitmapDrawable
   check((copy as Drawable)!==source&&copy.bitmap.width==22&&copy.bitmap.height==22&&!copy.bitmap.recycled)
   check(copy.bitmap.draws==listOf(DrawRecord(Rect(0,0,22,22),source.tint,source.alpha)))
   check(source.drawCalls==1&&copy.tint==0xffccffaa.toInt()&&copy.alpha==255)
  }
  check(analysis.bounds==analysisBounds&&scripted.bounds==scriptBounds)
  check(analysis.tint==0xff123456.toInt()&&analysis.alpha==137&&scripted.tint==0xff654321.toInt()&&scripted.alpha==89)
  check(HLog.errors.size==errorsBefore);lease.close()
  p.strings[MessageMenuAggregateSettings.KEY_FOREGROUND_COLOR]=""
  lease=show(listOf(scriptItem))
  val untinted=((rows().single().children.first() as FrameLayout).children.first() as ImageView).drawable as BitmapDrawable
  check(untinted.tint==null&&untinted.bitmap.draws.single().tint==scripted.tint&&scripted.bounds==scriptBounds);lease.close()
  val broken=SelfDrawn(true).apply{setBounds(-3,-5,19,27);tint=0xff778899.toInt();alpha=53}
  val brokenBounds=Rect(broken.bounds)
  val brokenItem=MenuItem(0x48486005,"绘制失败仍可操作").also{it.icon=broken}
  val createdBefore=Bitmap.created.size
  lease=show(listOf(brokenItem))
  val textOnly=rows().single().children.first() as FrameLayout
  check(Dialog.last.showing&&textOnly.children.filterIsInstance<ImageView>().isEmpty())
  check((textOnly.children.single() as TextView).text==brokenItem.title)
  check(broken.drawCalls==1&&broken.bounds==brokenBounds&&broken.tint==0xff778899.toInt()&&broken.alpha==53)
  check(Bitmap.created.size==createdBefore+1&&Bitmap.created.last().recycled)
  check(HLog.errors.size==errorsBefore+1&&HLog.errors.last().first.contains("绘制菜单图标快照失败")&&
   HLog.errors.last().second?.message=="self-drawn icon failed")
  textOnly.performClick();check(selected===brokenItem);lease.close()
  p.strings.clear();c.resources.configuration.uiMode=32
 lease=show();check((root().background as GradientDrawable).fill==0xff25362b.toInt());lease.close()
 MonetSurfaces.colors=SurfaceColors(101,102,103,104,105)
 lease=show();check((root().background as GradientDrawable).fill==102&&fill(rows()[0].children[0])==101&&fill(rows()[2].children[0])==105);lease.close()
 // Exact host isolation: even configured colors must not affect other builds.
 for(pair in listOf("8.0.78" to 3180,"8.0.80" to 3219,"8.0.81" to 3220)){
  c.packageManager.versionName=pair.first;c.packageManager.versionCode=pair.second
  p.strings[MessageMenuAggregateSettings.KEY_PANEL_COLOR]="#FF0000"
  lease=show();check(heading()==actions.map{if(it===repeat)"+1    复读" else it.title.toString()})
   check(rows().isEmpty()&&Dialog.last.window.layout.first==294&&(root().background as GradientDrawable).fill==102);lease.close()
   val drawsBefore=scripted.drawCalls
   lease=show(listOf(scriptItem))
   check((list().children.single() as TextView).compound==null&&scripted.drawCalls==drawsBefore&&scripted.bounds==scriptBounds);lease.close()
  }
 println("PASS production capsule dialog: two equal columns, stable origin sections, odd spacer, divider, long text, disabled state and scroll cap")
 println("PASS compact 48dp capsules: name centred in the whole capsule, symmetric icon allowance, capsule-owned DOWN/UP on edges/icon/label, child interception negative control, disabled/cancel/outside and single dispatch")
  println("PASS original MenuItem identity, one-shot dispatch, cancel/outside/lifecycle, icon clone/tint isolation, four colors, dark/Monet and exact-host legacy path")
  println("PASS null-ConstantState module/script draw snapshots: recorded draw commands, precise source bounds/tint/alpha preservation, copy-only tint and draw-failure cleanup; no Android pixel claim")
}
''',
}


def main():
    java, lib, std = tools["compiler_tools"]()
    with tempfile.TemporaryDirectory(prefix="menu-capsule-dialog-", dir=os.getenv("HCHAT_TEST_TMP")) as folder:
        root = Path(folder)
        for name, text in STUBS.items():
            (root / name).write_text(text, encoding="utf-8")
        subprocess.run([java, "-Xmx384m", "-cp", str(lib / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                        "-no-stdlib", "-no-reflect", "-nowarn", "-classpath", str(std), "-d", str(root / "classes"),
                        *[str(root / name) for name in STUBS], str(BASE / "MessageMenuAggregateSettings.kt"),
                        str(BASE / "MessageMenuAggregateDialog.kt")], check=True, timeout=120)
        subprocess.run([java, "-cp", os.pathsep.join((str(root / "classes"), str(std))),
                        "t.mma.hooks.items.messagemenuaggregate.MainKt"], check=True, timeout=30)


if __name__ == "__main__":
    main()
