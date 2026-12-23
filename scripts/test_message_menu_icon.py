"""Verify the plugin glyph and the native drawable-first menu insertion path."""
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
object HchatStorage {
 val prefs=Prefs();fun preferences(c:android.content.Context,n:String)=prefs
 class Prefs {var value=true;var accepted=true;var commits=0;fun edit()=Editor(this)
  class Editor(val p:Prefs){var next=p.value;fun putBoolean(k:String,v:Boolean):Editor{check(k=="message_menu_aggregate_enable");next=v;return this}
   fun commit():Boolean{p.commits++;if(p.accepted)p.value=next;return p.accepted}}
 }
}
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
class Context {val packageManager=Manager();fun obtainStyledAttributes(a:IntArray)=TypedArray()}
class Manager {var name:String?="8.0.80";var code=3220;var fails=false
 fun getPackageInfo(p:String,f:Int):Info {check(p=="com.tencent.mm");if(fails)error("missing package");return Info(name,code)}}
class Info(val versionName:String?,val versionCode:Int)
''',
        "Graphics.kt": '''package android.graphics
object Color {const val BLACK:Int=-0x1000000;const val WHITE:Int=-1
 fun alpha(c:Int)=c ushr 24;fun red(c:Int)=c ushr 16 and 255;fun green(c:Int)=c ushr 8 and 255;fun blue(c:Int)=c and 255}
class Paint {var color=0}
class Path {val commands=mutableListOf<Pair<String,List<Float>>>()
 fun moveTo(x:Float,y:Float){commands+="M" to listOf(x,y)}
 fun lineTo(x:Float,y:Float){commands+="L" to listOf(x,y)}
 fun cubicTo(a:Float,b:Float,c:Float,d:Float,e:Float,f:Float){commands+="C" to listOf(a,b,c,d,e,f)}
 fun close(){commands+="Z" to emptyList<Float>()}}
''',
        "Drawables.kt": '''package android.graphics.drawable
import android.content.res.Resources
import android.content.res.ColorStateList
open class Drawable {open val constantState:ConstantState?=ConstantState();var tint:ColorStateList?=null;open fun mutate()=this;fun setTintList(v:ColorStateList?){tint=v}
 open class ConstantState {open fun newDrawable(r:Resources)=Drawable()}}
  open class ShapeDrawable(val shape:android.graphics.drawable.shapes.PathShape):Drawable(){val paint=android.graphics.Paint();override val constantState:ConstantState get()=object:ConstantState(){override fun newDrawable(r:Resources)=ShapeDrawable(shape)};open fun getIntrinsicWidth()=0;open fun getIntrinsicHeight()=0;fun drawPixel()=tint?.defaultColor?:paint.color}
 class ColorDrawable(val color:Int):Drawable()
''',
        "Tint.kt": '''package android.content.res
class ColorStateList private constructor(val color:Int){val defaultColor get()=color;fun getColorForState(s:IntArray,d:Int)=color
 companion object{fun valueOf(c:Int)=ColorStateList(c)}}
class TypedArray {fun getColor(i:Int,d:Int)=d;fun recycle(){}}
class Resources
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
import android.graphics.drawable.ShapeDrawable
fun main(){
 val c=android.content.Context();val p=HchatStorage.prefs
 check(MessageMenuAggregateSettings.savesImmediately(c))
 for(pair in listOf("8.0.78" to 3180,"8.0.80" to 3219,"8.0.81" to 3220,null to 3220)){
  c.packageManager.name=pair.first;c.packageManager.code=pair.second;check(!MessageMenuAggregateSettings.savesImmediately(c))}
 c.packageManager.fails=true;check(!MessageMenuAggregateSettings.savesImmediately(c));c.packageManager.fails=false
 check(MessageMenuAggregateSettings.setEnabled(c,false)&&!p.value&&p.commits==1)
 p.accepted=false;check(!MessageMenuAggregateSettings.setEnabled(c,true)&&!p.value&&p.commits==2)
 p.accepted=true;check(MessageMenuAggregateSettings.setEnabled(c,true)&&p.value&&p.commits==3)
 val logs=mutableListOf<Pair<String,Throwable?>>()
 val logger:(String,Throwable?)->Unit={m,t->logs+=m to t}
 val real=Drawable();check(MessageMenuAggregateIcon.load(3f,{real},logger)===real&&logs.isEmpty())
 val original=IllegalStateException("resource missing")
 val fallback=MessageMenuAggregateIcon.load(3f,{throw original},logger) as ShapeDrawable
  check(fallback.paint.color==0xff175921.toInt()&&fallback.getIntrinsicWidth()==72&&fallback.getIntrinsicHeight()==72)
 check(fallback.shape.width==24f&&fallback.shape.height==24f&&fallback.shape.path.commands.first()==("M" to listOf(20.5f,11f)))
  check(fallback.shape.path.commands.last().first=="Z"&&fallback.shape.path.commands.size==30)
  check(fallback.shape.path.commands[28]==("C" to listOf(23f,10.12f,21.88f,11f,20.5f,11f)))
 check(logs.size==1&&logs.single().second===original&&logs.single().first.contains("version=8.0.80/3220 stage=iconResource"))
 for(density in listOf(1f,0f,-1f,Float.NaN,Float.POSITIVE_INFINITY)){
  val next=MessageMenuAggregateIcon.load(density,{null},logger) as ShapeDrawable
  check(next!==fallback&&next.getIntrinsicWidth()==24&&next.getIntrinsicHeight()==24)}
   check(logs.size==1);check(MessageMenuAggregateIcon.load(1f,{real},logger)===real)
   val bright=android.view.ViewGroup();val brightText=android.widget.TextView().apply{text="native";textColors=android.content.res.ColorStateList.valueOf(0xfff7fff7.toInt())};bright.addView(brightText)
  val brightBound=MessageMenuAggregateTint.forNativeRow(fallback,bright) as ShapeDrawable
  check(brightBound!==fallback&&brightBound.tint?.defaultColor==0xfff7fff7.toInt())
  brightText.textColors=android.content.res.ColorStateList.valueOf(0xff202020.toInt())
  check((MessageMenuAggregateTint.forNativeRow(fallback,bright) as ShapeDrawable).tint?.defaultColor==0xff202020.toInt())
  val dark=android.view.ViewGroup().apply{background=android.graphics.drawable.ColorDrawable(0xff143b20.toInt())}
  val darkText=android.widget.TextView().apply{text="native";textColors=android.content.res.ColorStateList.valueOf(0xff175921.toInt())};dark.addView(darkText)
  val darkBound=MessageMenuAggregateTint.forNativeRow(fallback,dark) as ShapeDrawable
  check(darkBound.tint?.defaultColor==android.graphics.Color.WHITE&&contrast(darkBound.drawPixel(),0xff143b20.toInt())>=4.5)
  dark.background=android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE)
  darkText.textColors=android.content.res.ColorStateList.valueOf(0xfff7fff7.toInt())
  val lightBound=MessageMenuAggregateTint.forNativeRow(fallback,dark) as ShapeDrawable
  check(lightBound.tint?.defaultColor==android.graphics.Color.BLACK&&contrast(lightBound.drawPixel(),android.graphics.Color.WHITE)>=4.5)
  val nativeWhite=android.widget.TextView().apply{text="native";textColors=android.content.res.ColorStateList.valueOf(0xfff7fff7.toInt())}
  val nativeRow=android.view.ViewGroup().apply{background=android.graphics.drawable.ColorDrawable(0xff143b20.toInt());addView(nativeWhite)}
  val nativeBound=MessageMenuAggregateTint.forNativeRow(fallback,nativeRow) as ShapeDrawable
  check(nativeBound.drawPixel()==0xfff7fff7.toInt()&&contrast(nativeBound.drawPixel(),0xff143b20.toInt())>=4.5)
  nativeWhite.textColors=android.content.res.ColorStateList.valueOf(0xff202020.toInt())
  val rebind=MessageMenuAggregateTint.forNativeRow(fallback,nativeRow) as ShapeDrawable
  check(rebind.drawPixel()==android.graphics.Color.WHITE&&nativeBound.drawPixel()==0xfff7fff7.toInt())
  println("PASS 8.0.80 bind/draw fixture: same-row native foreground, deep-green/light background WCAG contrast, dynamic rebind and isolated Drawable clones")
 println("PASS production settings: exact 8.0.80/3220 gate, synchronous commit success/failure")
 println("PASS production icon factory: resource success, exception/null fallback, shape/color/density, bounded log")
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
    assert "if (resourceFallback80) MessageMenuAggregateIcon.load(" in feature
    assert "resourceFallback80 = MessageMenuAggregateSettings.savesImmediately(context.hostContext())" in feature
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

    # Reproduce the host's relevant behavior: an adapter may snapshot a resource
    # ID before a later Drawable assignment, so bind-time replacement is required.
    class NativeItem:
        def __init__(self, icon_res=0, drawable=None):
            self.icon_res = icon_res
            self.drawable = drawable

        def set_icon_res(self, icon_res):
            self.icon_res = icon_res

        def set_icon_drawable(self, drawable):
            self.drawable = drawable

        def adapter_icon(self):
            return self.drawable if self.drawable is not None else self.icon_res

    wrench = "android.R.drawable.ic_menu_manage"
    plugin = "hchat_message_menu_plugin.xml"
    late = NativeItem(icon_res=wrench)
    # The old route can be snapshotted by a native adapter before the late write.
    old_snapshot = late.adapter_icon()
    late.set_icon_drawable(plugin)
    assert old_snapshot == wrench and late.adapter_icon() == plugin

    native = NativeItem()
    native.set_icon_drawable(plugin)
    assert native.icon_res == 0 and native.adapter_icon() == plugin
    bound = NativeItem(icon_res=wrench)
    pre_bind_snapshot = bound.adapter_icon()
    bound.set_icon_drawable(plugin)
    assert pre_bind_snapshot == wrench and bound.adapter_icon() == plugin

    # 8.0.80 WeImageView applies its cached tint after native binding; the
    # host-specific clear request must leave the replacement drawable untinted.
    class WeImageItem(NativeItem):
        def __init__(self, *args, **kwargs):
            super().__init__(*args, **kwargs)
            self.tinted = True
            self.clear_filter_requests = 0

        def clear_color_filter(self):
            self.tinted = False

        def set_clear_color_filter(self, enabled):
            if enabled:
                self.clear_filter_requests += 1
                self.tinted = False

    bound80 = WeImageItem(icon_res=wrench)
    bound80.set_icon_drawable(plugin)
    bound80.clear_color_filter()
    bound80.set_clear_color_filter(True)
    assert bound80.adapter_icon() == plugin and not bound80.tinted and bound80.clear_filter_requests == 1
    print("PASS 24dp green plugin/puzzle VectorDrawable and menu resource wiring")
    print("PASS native menu fixture: late drawable replacement reproduces wrench snapshot; plugin glyph binds on native rows")
    print("PASS 8.0.80/3220 WeImageView fixture: filter, alpha, visibility and clear-on-draw reset")
    production_factory_regression()


if __name__ == "__main__":
    main()
