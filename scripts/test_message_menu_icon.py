"""Execute the production resource-independent bitmap factory and native-row tint."""
from pathlib import Path
import os
import runpy
import subprocess
import tempfile
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
ICON = ROOT / "app/src/main/res/drawable/hchat_message_menu_plugin.xml"
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"


def production_factory_regression():
    tools = runpy.run_path(str(Path(__file__).with_name("test_quote_ai_runtime.py")))
    sdk = runpy.run_path(str(Path(__file__).with_name("test_quote_ai_sdk.py")))
    java, lib, std = tools["compiler_tools"]()
    sources = [ROOT / "app/src/main/java/t/mma/hooks/items/messagemenuaggregate" / name for name in
               ("MessageMenuAggregateSettings.kt", "MessageMenuAggregateIcon.kt", "MessageMenuAggregateTint.kt")]
    common = {
        "Storage.kt": '''package t.mma.preferences
import android.content.SharedPreferences
object HchatStorage {
 val prefs=Prefs();fun preferences(c:android.content.Context,n:String):SharedPreferences=prefs
 class Prefs:SharedPreferences {
  var value=true;var accepted=true;var commits=0
  override fun getAll():MutableMap<String,*> = mutableMapOf<String,Any>()
  override fun getString(k:String,d:String?)=d
  override fun getStringSet(k:String,d:MutableSet<String>?)=d
  override fun getInt(k:String,d:Int)=d
  override fun getLong(k:String,d:Long)=d
  override fun getFloat(k:String,d:Float)=d
  override fun getBoolean(k:String,d:Boolean)=value
  override fun contains(k:String)=false
  override fun registerOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener?){}
  override fun unregisterOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener?){}
  override fun edit()=Editor(this)
  class Editor(val p:Prefs):SharedPreferences.Editor {
   var next=p.value
   override fun putBoolean(k:String,v:Boolean):Editor{check(k=="message_menu_aggregate_enable");next=v;return this}
   override fun putString(k:String,v:String?)=this
   override fun putStringSet(k:String,v:MutableSet<String>?)=this
   override fun putInt(k:String,v:Int)=this
   override fun putLong(k:String,v:Long)=this
   override fun putFloat(k:String,v:Float)=this
   override fun remove(k:String)=this
   override fun clear()=this
   override fun apply(){commit()}
   override fun commit():Boolean{p.commits++;if(p.accepted)p.value=next;return p.accepted}
  }
 }
}
''',
        "Log.kt": '''package t.mma.utils
object HLog {fun e(message:String,error:Throwable?=null){}}
''',
        "Provider.kt": '''package t.mma.ui
open class FeatureSettingsProvider {companion object{const val CATEGORY_ENHANCE="enhance"}}
open class SimpleFeatureSettingsProvider(id:String,title:String,summary:String,category:String,enabled:Boolean):FeatureSettingsProvider()
''',
        "Api.kt": '''package t.mma.hooks.api.message
object SingleMessageMenuAggregateApi {const val GROUP_TITLE="Hchat"}
''',
    }
    jvm = {
        "Context.kt": '''package android.content
import android.content.res.TypedArray
interface SharedPreferences {
 fun getAll():MutableMap<String,*>
 fun getString(k:String,d:String?):String?;fun getStringSet(k:String,d:MutableSet<String>?):MutableSet<String>?
 fun getInt(k:String,d:Int):Int;fun getLong(k:String,d:Long):Long;fun getFloat(k:String,d:Float):Float
 fun getBoolean(k:String,d:Boolean):Boolean;fun contains(k:String):Boolean;fun edit():Editor
 interface OnSharedPreferenceChangeListener
 fun registerOnSharedPreferenceChangeListener(l:OnSharedPreferenceChangeListener?)
 fun unregisterOnSharedPreferenceChangeListener(l:OnSharedPreferenceChangeListener?)
 interface Editor {
  fun putBoolean(k:String,v:Boolean):Editor;fun putString(k:String,v:String?):Editor
  fun putStringSet(k:String,v:MutableSet<String>?):Editor
  fun putInt(k:String,v:Int):Editor;fun putLong(k:String,v:Long):Editor;fun putFloat(k:String,v:Float):Editor
  fun remove(k:String):Editor;fun clear():Editor;fun apply();fun commit():Boolean
 }
}
class Context {val packageManager=Manager();fun obtainStyledAttributes(a:IntArray)=TypedArray()}
class Manager {var name:String?="8.0.80";var code=3220;var fails=false
 fun getPackageInfo(p:String,f:Int):Info {check(p=="com.tencent.mm");if(fails)error("missing package");return Info(name,code)}}
class Info(val versionName:String?,val versionCode:Int)
''',
        "Graphics.kt": '''package android.graphics
object Color {const val BLACK:Int=-0x1000000;const val WHITE:Int=-1
 fun alpha(c:Int)=c ushr 24;fun red(c:Int)=c ushr 16 and 255;fun green(c:Int)=c ushr 8 and 255;fun blue(c:Int)=c and 255}
class Paint {var color=0}
class Path {val actual=java.awt.geom.Path2D.Float()
 fun moveTo(x:Float,y:Float){actual.moveTo(x.toDouble(),y.toDouble())}
 fun lineTo(x:Float,y:Float){actual.lineTo(x.toDouble(),y.toDouble())}
 fun cubicTo(a:Float,b:Float,c:Float,d:Float,e:Float,f:Float){actual.curveTo(a.toDouble(),b.toDouble(),c.toDouble(),d.toDouble(),e.toDouble(),f.toDouble())}
 fun close(){actual.closePath()}}
class Bitmap(val width:Int,val height:Int) {
 var density=0
 val actual=java.awt.image.BufferedImage(width,height,java.awt.image.BufferedImage.TYPE_INT_ARGB)
 enum class Config {ARGB_8888}
 fun pixel(x:Int,y:Int)=actual.getRGB(x,y)
 companion object {fun createBitmap(w:Int,h:Int,c:Config)=Bitmap(w,h)}
}
class Canvas(val bitmap:Bitmap)
''',
        "Drawables.kt": '''package android.graphics.drawable
import android.content.res.Resources
import android.content.res.ColorStateList
open class Drawable {open val constantState:ConstantState?=ConstantState();var tint:ColorStateList?=null;var alpha=255;var visible=true;var bounds=listOf(0,0,0,0);open fun mutate()=this;fun setTintList(v:ColorStateList?){tint=v}
 fun setBounds(a:Int,b:Int,c:Int,d:Int){bounds=listOf(a,b,c,d)};fun setVisible(v:Boolean,restart:Boolean){visible=v}
 open class ConstantState {open fun newDrawable(r:Resources)=Drawable()}}
 open class ShapeDrawable(val shape:android.graphics.drawable.shapes.PathShape):Drawable(){val paint=android.graphics.Paint()
  fun draw(canvas:android.graphics.Canvas){val g=canvas.bitmap.actual.createGraphics();try{g.scale((bounds[2]-bounds[0])/shape.width.toDouble(),(bounds[3]-bounds[1])/shape.height.toDouble());g.color=java.awt.Color(paint.color,true);g.fill(shape.path.actual)}finally{g.dispose()}}}
 class BitmapDrawable(val resources:Resources,val bitmap:android.graphics.Bitmap):Drawable(){
  override val constantState:ConstantState get()=object:ConstantState(){override fun newDrawable(r:Resources)=BitmapDrawable(r,bitmap)}
  fun getIntrinsicWidth()=bitmap.width;fun getIntrinsicHeight()=bitmap.height
  fun drawPixel():Int {val raw=bitmap.pixel(bitmap.width/2,bitmap.height/2);return if(raw ushr 24==0) raw else tint?.defaultColor?:raw}}
 class ColorDrawable(val color:Int):Drawable()
''',
        "Tint.kt": '''package android.content.res
class ColorStateList private constructor(val color:Int){val defaultColor get()=color;fun getColorForState(s:IntArray,d:Int)=color
 companion object{fun valueOf(c:Int)=ColorStateList(c)}}
class TypedArray {fun getColor(i:Int,d:Int)=d;fun recycle(){}}
class Resources {val displayMetrics=Metrics()}
class Metrics {var density=1f;var densityDpi=480}
''',
        "Android.kt": '''package android
object R {object attr {const val colorBackground=1}}
''',
        "Views.kt": '''package android.view
import android.content.Context
import android.content.res.Resources
import android.graphics.drawable.Drawable
open class View(val context:Context=Context()){open val resources=Resources();var background:Drawable?=null;var parent:ViewParent?=null;var visibility=VISIBLE;val drawableState=intArrayOf(0)
 companion object{const val VISIBLE=0}}
interface ViewParent
open class ViewGroup(c:Context=Context()):View(c),ViewParent{val children=mutableListOf<View>();val childCount get()=children.size;fun addView(v:View){children+=v;v.parent=this};fun getChildAt(i:Int)=children[i]}
''',
        "Text.kt": '''package android.widget
import android.content.Context
import android.content.res.ColorStateList
import android.view.View
class TextView(c:Context=Context()):View(c){var text:CharSequence="";var textColors=ColorStateList.valueOf(0xff000000.toInt())}
''',
        "Shapes.kt": '''package android.graphics.drawable.shapes
class PathShape(val path:android.graphics.Path,val width:Float,val height:Float)
''',
        "Main.kt": '''package t.mma.hooks.items.messagemenuaggregate
import t.mma.preferences.HchatStorage
import android.graphics.drawable.Drawable
import android.graphics.drawable.BitmapDrawable
fun main(){
 val c=android.content.Context();val p=HchatStorage.prefs
 check(MessageMenuAggregateSettings.savesImmediately(c))
 for(pair in listOf("8.0.78" to 3180,"8.0.80" to 3219,"8.0.81" to 3220,null to 3220)){
  c.packageManager.name=pair.first;c.packageManager.code=pair.second;check(!MessageMenuAggregateSettings.savesImmediately(c))}
 c.packageManager.fails=true;check(!MessageMenuAggregateSettings.savesImmediately(c));c.packageManager.fails=false
 check(MessageMenuAggregateSettings.setEnabled(c,false)&&!p.value&&p.commits==1)
 p.accepted=false;check(!MessageMenuAggregateSettings.setEnabled(c,true)&&!p.value&&p.commits==2)
 p.accepted=true;check(MessageMenuAggregateSettings.setEnabled(c,true)&&p.value&&p.commits==3)
  val resources=android.content.res.Resources().apply{displayMetrics.density=3f}
  val fallback=MessageMenuAggregateIcon.createHostBitmap(resources)
  check(fallback.resources===resources&&fallback.getIntrinsicWidth()==72&&fallback.getIntrinsicHeight()==72)
  check(fallback.bitmap.density==resources.displayMetrics.densityDpi)
  check(fallback.alpha==255&&fallback.visible&&fallback.bounds==listOf(0,0,72,72))
  var opaque=0;var transparent=0
  for(y in 0 until 72)for(x in 0 until 72){val pixel=fallback.bitmap.pixel(x,y)
   if(pixel ushr 24==0)transparent++ else {opaque++;check(pixel==0xff175921.toInt())}}
  check(opaque>1500&&transparent>500) { "Path must rasterize visible pixels, not only return a non-null Drawable: $opaque/$transparent" }
  check(fallback.bitmap.pixel(0,0)==0&&fallback.drawPixel()==0xff175921.toInt())
  for(density in listOf(1f,0f,-1f,Float.NaN,Float.POSITIVE_INFINITY)){
   resources.displayMetrics.density=density
   val next=MessageMenuAggregateIcon.createHostBitmap(resources)
   check(next!==fallback&&next.bitmap!==fallback.bitmap&&next.getIntrinsicWidth()==24&&next.getIntrinsicHeight()==24)}
  resources.displayMetrics.density=10000f;check(MessageMenuAggregateIcon.createHostBitmap(resources).getIntrinsicWidth()==384)
   val bright=android.view.ViewGroup();val brightText=android.widget.TextView().apply{text="native";textColors=android.content.res.ColorStateList.valueOf(0xfff7fff7.toInt())};bright.addView(brightText)
   val brightBound=MessageMenuAggregateTint.forNativeRow(fallback,bright) as BitmapDrawable
  check(brightBound!==fallback&&brightBound.tint?.defaultColor==0xfff7fff7.toInt())
  brightText.textColors=android.content.res.ColorStateList.valueOf(0xff202020.toInt())
   check((MessageMenuAggregateTint.forNativeRow(fallback,bright) as BitmapDrawable).tint?.defaultColor==0xff202020.toInt())
  val dark=android.view.ViewGroup().apply{background=android.graphics.drawable.ColorDrawable(0xff143b20.toInt())}
  val darkText=android.widget.TextView().apply{text="native";textColors=android.content.res.ColorStateList.valueOf(0xff175921.toInt())};dark.addView(darkText)
   val darkBound=MessageMenuAggregateTint.forNativeRow(fallback,dark) as BitmapDrawable
  check(darkBound.tint?.defaultColor==android.graphics.Color.WHITE&&contrast(darkBound.drawPixel(),0xff143b20.toInt())>=4.5)
  dark.background=android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE)
  darkText.textColors=android.content.res.ColorStateList.valueOf(0xfff7fff7.toInt())
   val lightBound=MessageMenuAggregateTint.forNativeRow(fallback,dark) as BitmapDrawable
  check(lightBound.tint?.defaultColor==android.graphics.Color.BLACK&&contrast(lightBound.drawPixel(),android.graphics.Color.WHITE)>=4.5)
  val nativeWhite=android.widget.TextView().apply{text="native";textColors=android.content.res.ColorStateList.valueOf(0xfff7fff7.toInt())}
  val nativeRow=android.view.ViewGroup().apply{background=android.graphics.drawable.ColorDrawable(0xff143b20.toInt());addView(nativeWhite)}
   val nativeBound=MessageMenuAggregateTint.forNativeRow(fallback,nativeRow) as BitmapDrawable
  check(nativeBound.drawPixel()==0xfff7fff7.toInt()&&contrast(nativeBound.drawPixel(),0xff143b20.toInt())>=4.5)
  nativeWhite.textColors=android.content.res.ColorStateList.valueOf(0xff202020.toInt())
   val rebind=MessageMenuAggregateTint.forNativeRow(fallback,nativeRow) as BitmapDrawable
  check(rebind.drawPixel()==android.graphics.Color.WHITE&&nativeBound.drawPixel()==0xfff7fff7.toInt())
  println("PASS 8.0.80 bind/draw fixture: same-row native foreground, deep-green/light background WCAG contrast, dynamic rebind and isolated Drawable clones")
 println("PASS production settings: exact 8.0.80/3220 gate, synchronous commit success/failure")
  println("PASS production icon factory: actual rasterized Path pixels, host BitmapDrawable, density bounds, fresh bitmaps, alpha/visibility")
}
 fun contrast(a:Int,b:Int):Double {fun lum(c:Int):Double {fun ch(v:Int):Double {val x=v/255.0;return if(x<=0.04045)x/12.92 else Math.pow((x+0.055)/1.055,2.4)};return 0.2126*ch(c ushr 16 and 255)+0.7152*ch(c ushr 8 and 255)+0.0722*ch(c and 255)};val x=lum(a);val y=lum(b);return (maxOf(x,y)+0.05)/(minOf(x,y)+0.05)}
''',
    }
    with tempfile.TemporaryDirectory(prefix="aggregate-icon-", dir=os.getenv("HCHAT_TEST_TMP")) as folder:
        root = Path(folder)
        for mode, fixtures in (("jvm", common | jvm), ("sdk", common)):
            (root / mode).mkdir()
            for name, text in fixtures.items():
                (root / name).write_text(text, encoding="utf-8")
            cp = [str(std)] + ([str(sdk["sdk_path"]())] if mode == "sdk" else [])
            subprocess.run([java, "-Dfile.encoding=UTF-8", "-Xmx512m", "-cp", str(lib / "*"),
                            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-jvm-target", "17", "-no-stdlib",
                            "-no-reflect", "-nowarn", "-classpath", os.pathsep.join(cp), "-d", mode,
                            *sources, *fixtures], cwd=root, check=True, timeout=180)
            if mode == "jvm":
                subprocess.run([java, "-cp", os.pathsep.join([mode, *cp]),
                                "t.mma.hooks.items.messagemenuaggregate.MainKt"], cwd=root, check=True, timeout=60)
            else:
                print("PASS production settings/icon/tint helpers compile against real Android 36 SDK")


def main():
    vector = ET.parse(ICON).getroot()
    assert vector.tag == "vector", "menu glyph must be a VectorDrawable"
    assert vector.attrib[ANDROID_NS + "width"] == "24dp"
    assert vector.attrib[ANDROID_NS + "height"] == "24dp"
    assert vector.attrib[ANDROID_NS + "viewportWidth"] == "24"
    assert vector.attrib[ANDROID_NS + "viewportHeight"] == "24"
    paths = vector.findall("path")
    assert len(paths) == 1, "plugin glyph must be a single, crisp silhouette"
    assert paths[0].attrib[ANDROID_NS + "fillColor"] == "#FF175921"
    path_data = paths[0].attrib[ANDROID_NS + "pathData"]
    assert path_data.startswith("M20.5,11H19V7") and "3.5" in path_data and "12.5" in path_data
    feature = (ROOT / "app/src/main/java/t/mma/hooks/items/messagemenuaggregate/MessageMenuAggregateFeature.kt").read_text(encoding="utf-8")
    api = (ROOT / "app/src/main/java/t/mma/hooks/api/message/SingleMessageMenuAggregateApi.kt").read_text(encoding="utf-8")
    assert "createGroupIcon = {" in feature
    assert "context.moduleContext().resources.getDrawable(t.mma.R.drawable.hchat_message_menu_plugin, null).mutate()" in feature
    assert "if (nativeBitmap80) {" in feature
    assert "MessageMenuAggregateIcon.createHostBitmap(context.hostContext().resources)" in feature
    assert "nativeBitmap80 = MessageMenuAggregateSettings.savesImmediately(context.hostContext())" in feature
    assert "standardIconAdd = nativeBitmap80" in feature
    page = (ROOT / "app/src/main/java/t/mma/ui/miuix/MessageMenuAggregateMiuixPage.kt").read_text(encoding="utf-8")
    assert "if (!savesImmediately) BottomActionBar(" in page
    assert "开关立即保存，下次长按消息时生效" in page and "onBack = onBack.takeIf { savesImmediately }" in page
    assert "MessageMenuAggregateSettings.setEnabled(context, checked)" in page
    assert "PreferenceRuntimeOwner(" in feature and "keys = setOf(MessageMenuAggregateSettings.KEY_ENABLE)" in feature
    assert "customIcon: Drawable?" in api
    assert "customIconForItemId(item: MenuItem)" in api
    assert "customIcons.entries.firstOrNull { it.key.itemId == item.itemId }?.value" in api
    assert "findDrawableAddMethod(menu)" in api
    assert "GROUP_ITEM_ID,\n                        GROUP_TITLE,\n                        customIcon" in api
    assert "this.icon = customIcon" in api

    assert "val icon = 0" in api and "customIcons[item] = icon" in api
    grid = (ROOT / "app/src/main/java/t/mma/hooks/items/messagemenuextension/MessageMenuGridRuntime.kt").read_text(encoding="utf-8")
    assert "applyAggregateIcon(view, item)" in grid and "current.setImageDrawable(" in grid
    assert 'profile.version == "8.0.80/3220"' in grid
    assert "setIconColor" in grid and "colorForNativeRow(row)" in grid
    assert "finalNativeDrawBindIcon" in grid
    assert "MessageMenuAggregateTint.forNativeRow(icon, row)" in grid
    assert "customIconForItemId(item)" in grid
    assert "object MessageMenuGridBindings" in grid and "fun acquireIcon(context: FeatureContext)" in grid
    aggregate = (ROOT / "app/src/main/java/t/mma/hooks/items/messagemenuaggregate/MessageMenuAggregateFeature.kt").read_text(encoding="utf-8")
    assert "MessageMenuGridBindings.acquireIcon(context)" in aggregate
    assert aggregate.count("return iconBinding != null") == 2, "icon lease failure must remain retryable"
    assert "MessageMenuGridBindings.acquireGrid(context)" in (ROOT / "app/src/main/java/t/mma/hooks/items/messagemenuextension/MessageMenuExtensionFeature.kt").read_text(encoding="utf-8")
    assert "if (!gridRequested || !prefs.getBoolean(MessageMenuExtensionSettings.KEY_ENABLE, false)) return" in grid

    # The old Python fixture invented a resource snapshot/clear-filter model.
    # Execute the production factory below instead; host drawing/binding is
    # exercised by test_message_menu_native_container.py, not asserted here.
    print("PASS legacy 24dp vector retained; 8.0.80/3220 uses host bitmap and standard Drawable insertion")
    production_factory_regression()


if __name__ == "__main__":
    main()
