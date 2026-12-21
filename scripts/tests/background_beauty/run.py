#!/usr/bin/env python3
"""Execute production background drawables and the replacement 1970 host gesture.

All original screen alignment, clipping, opacity and ripple assertions stay here.
The deleted edge-only API is redirected to the production Host/Drawer JVM suite.
"""
from pathlib import Path
import os
import subprocess
import sys
import tempfile

repo = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(repo / 'scripts'))
from test_sidebar_weather_refresh import kotlin_toolchain, regression_environment, run_production_suite

lib, java_command = kotlin_toolchain()
environment = regression_environment()
java_path = Path(java_command)
javac_command = os.environ.get('JAVAC') or str(java_path.with_name('javac.exe' if os.name == 'nt' else 'javac'))
stdlib = next(lib.glob('kotlin-stdlib-*.jar'))
feature = repo / 'app/src/main/java/t/mma/hooks/items/backgroundbeauty/BackgroundBeautyFeature.kt'
text = feature.read_text(encoding='utf-8')
start = text.index('private class BackgroundBeautyFeedbackDrawable')
end = text.index('private class ScreenAlignedBitmapDrawable', start)
stubs = {
    'R.kt': '''package android
object R { object attr { const val state_enabled=4; const val state_pressed=1; const val state_focused=2; const val state_selected=3 } }
''',
    'Test.kt': '''import android.graphics.*
import android.graphics.drawable.*
import java.lang.ref.WeakReference
import android.view.View
import kotlin.math.max
object BackgroundBeautySettings { fun opacity(v:Float)=v.coerceIn(.1f,1f) }
object HLog {fun i(s:String){} }

class PaintDrawable:Drawable() {
 var draws=0
 override fun draw(c:Canvas){draws++}
 override fun setAlpha(a:Int){}
 override fun setColorFilter(c:ColorFilter?){}
 override fun getOpacity()=0
}
fun main(){
 val renderCanvas=Canvas()
 val anchor=View()
 val render=ScreenAlignedBitmapDrawable(Bitmap(),anchor,.5f,0xffeeeeee.toInt())
 render.bounds=Rect()
 render.onBoundsForTest()
 render.draw(renderCanvas)
 check(renderCanvas.operations=="base,image,")
 check(renderCanvas.imageAlpha==127)
 check(render.opacity==PixelFormat.OPAQUE)
 renderCanvas.operations=""
 render.draw(renderCanvas)
 check(renderCanvas.operations=="base,image,")
 // The anchor moves without onBoundsChange: the image must remain aligned to the window.
 anchor.x=12;anchor.y=30
 val window=View();anchor.window=window
 render.draw(renderCanvas)
 check(renderCanvas.left == -12f && renderCanvas.top == -30f)
 window.height=300
 render.draw(renderCanvas)
 check(renderCanvas.top == -30f && renderCanvas.bottom == 270f)
 check(render.invalidations == 0)
 val chatRender=ScreenAlignedBitmapDrawable(Bitmap(),View(),.5f)
 chatRender.onBoundsForTest();renderCanvas.operations="";chatRender.draw(renderCanvas)
 check(renderCanvas.operations=="image," && chatRender.opacity==PixelFormat.TRANSLUCENT)
 // Incoming chat surface can be one full screen to the right. Bitmap must stay in its clip.
 window.height=200
 val moving=View();moving.window=window;moving.x=100;moving.y=30
 val incoming=ScreenAlignedBitmapDrawable(Bitmap(),moving,.5f,null,true)
 incoming.onBoundsForTest();incoming.draw(renderCanvas)
 check(renderCanvas.left==0f && renderCanvas.top == -30f)
 moving.x=50;incoming.draw(renderCanvas);check(renderCanvas.left==0f)
 moving.x=0;incoming.draw(renderCanvas);check(renderCanvas.left==0f)
 moving.x=80;incoming.draw(renderCanvas);check(renderCanvas.left==0f)
 val native=PaintDrawable();val wrapper=BackgroundBeautyFeedbackDrawable();val canvas=Canvas()
 wrapper.draw(canvas);check(native.draws==0)
 wrapper.state=intArrayOf(android.R.attr.state_pressed);wrapper.draw(canvas);check(native.draws==0)
 wrapper.state=intArrayOf(android.R.attr.state_focused,android.R.attr.state_selected);wrapper.draw(canvas);check(native.draws==0)
 wrapper.state=intArrayOf();wrapper.draw(canvas);check(native.draws==0)
 check(wrapper.isStateful())
 wrapper.setTouchPressed(true)
 val field=wrapper.javaClass.getDeclaredField("ripple");field.isAccessible=true
 val inner=field.get(wrapper) as Drawable
 check(inner.state.contains(android.R.attr.state_pressed) && inner.state.contains(android.R.attr.state_enabled))
 wrapper.state=intArrayOf(android.R.attr.state_enabled)
 check(inner.state.contains(android.R.attr.state_pressed))
 wrapper.setTouchPressed(false)
 check(!inner.state.contains(android.R.attr.state_pressed))
  println("PASS production background: original solid background never drawn; ripple-only content and state forwarding; screen alignment follows anchor movement/window resize, incoming chat clip and alpha/opacity retained without self-invalidating")
}
'''
}
# Java Drawable stub avoids JVM setter collisions and matches Android's Java API.
with tempfile.TemporaryDirectory(prefix='background-regression-', dir=environment['HCHAT_TEST_TMP']) as directory:
    work=Path(directory)
    java=work/'android/graphics/drawable/Drawable.java'
    java.parent.mkdir(parents=True)
    java.write_text('''package android.graphics.drawable;
public abstract class Drawable {
 public interface Callback {void invalidateDrawable(Drawable who);void scheduleDrawable(Drawable who,Runnable what,long when);void unscheduleDrawable(Drawable who,Runnable what);}
 public Callback callback; public android.graphics.Rect bounds=new android.graphics.Rect(); public int[] state=new int[0];
 public abstract void draw(android.graphics.Canvas c); public abstract void setAlpha(int a);public abstract void setColorFilter(android.graphics.ColorFilter c);public abstract int getOpacity();
 public boolean isStateful(){return false;} protected boolean onStateChange(int[] s){return false;}
 public Callback getCallback(){return callback;} public void setCallback(Callback c){callback=c;}
 public android.graphics.Rect getBounds(){return bounds;} public void setBounds(android.graphics.Rect r){bounds=r;}
 public int[] getState(){return state;} public boolean setState(int[] s){state=s;return onStateChange(s);}
 public void setHotspot(float x,float y){}public void setHotspotBounds(int l,int t,int r,int b){}public void jumpToCurrentState(){}protected void onBoundsChange(android.graphics.Rect r){}
 public int invalidations=0;public void invalidateSelf(){invalidations++;}public void scheduleSelf(Runnable r,long t){}public void unscheduleSelf(Runnable r){}
}
''', encoding='utf-8')
    for name in ['Canvas','ColorFilter','Rect']:
        p=work/('android/graphics/'+name+'.java');p.parent.mkdir(parents=True,exist_ok=True);p.write_text('package android.graphics; public class '+name+' {}', encoding='utf-8')
    render_stubs = {
      'android/graphics/Canvas.java': 'package android.graphics; public class Canvas {public int save(){return 1;}public void clipRect(Rect r){}public void restoreToCount(int s){}public String operations="";public int imageAlpha;public float left,top,bottom; public void drawColor(int c){operations+="base,";}public void drawBitmap(Bitmap b,Rect src,RectF dst,Paint p){operations+="image,";imageAlpha=p.alpha;left=dst.left;top=dst.top;bottom=dst.bottom;}public Rect getClipBounds(){return new Rect();}public boolean isHardwareAccelerated(){return true;}}',
      'android/graphics/Bitmap.java': 'package android.graphics;public class Bitmap {public int getWidth(){return 100;}public int getHeight(){return 200;}public boolean isRecycled(){return false;}}',
      'android/graphics/Rect.java': 'package android.graphics;public class Rect {public int left=0,top=0,right=100,bottom=200;public Rect(){}public Rect(Rect r){left=r.left;top=r.top;right=r.right;bottom=r.bottom;}public Rect(int l,int t,int r,int b){left=l;top=t;right=r;bottom=b;}public int width(){return right-left;}public int height(){return bottom-top;}}',
      'android/graphics/RectF.java': 'package android.graphics;public class RectF {boolean empty=true;public float left,top,right,bottom;public void set(float l,float t,float r,float b){left=l;top=t;right=r;bottom=b;empty=false;}public boolean isEmpty(){return empty;}}',
      'android/graphics/Paint.java': 'package android.graphics;public class Paint {public static final int ANTI_ALIAS_FLAG=1,FILTER_BITMAP_FLAG=2,DITHER_FLAG=4;public int alpha;public ColorFilter colorFilter;public Paint(int f){}public int getAlpha(){return alpha;}public void setAlpha(int a){alpha=a;}public ColorFilter getColorFilter(){return colorFilter;}public void setColorFilter(ColorFilter c){colorFilter=c;}}',
      'android/view/View.java': 'package android.view;public class View {public int x=0,y=0,height=200;public View window;public int getWidth(){return 100;}public int getHeight(){return height;}public View getRootView(){return window==null?this:window;}public void getLocationOnScreen(int[] a){a[0]=x;a[1]=y;}}'
    }
    for path, content in render_stubs.items():
        target=work/path;target.parent.mkdir(parents=True,exist_ok=True);target.write_text(content, encoding='utf-8')
    # Production calls setters via Kotlin Java synthetic properties.
    j=java.read_text(encoding='utf-8').replace('public abstract int getOpacity();','public abstract int getOpacity(); public int getAlpha(){return 255;}public android.graphics.ColorFilter getColorFilter(){return null;}')
    java.write_text(j, encoding='utf-8')
    extra = {
      'android/content/res/ColorStateList.java': 'package android.content.res; public class ColorStateList {public static ColorStateList valueOf(int c){return new ColorStateList();}}',
      'android/graphics/Color.java': 'package android.graphics; public class Color {public static final int WHITE=-1;}',
      'android/graphics/drawable/ColorDrawable.java': 'package android.graphics.drawable; public class ColorDrawable extends Drawable {public ColorDrawable(int c){} public void draw(android.graphics.Canvas c){}public void setAlpha(int a){}public void setColorFilter(android.graphics.ColorFilter c){}public int getOpacity(){return 0;}}',
      'android/graphics/drawable/RippleDrawable.java': 'package android.graphics.drawable; public class RippleDrawable extends ColorDrawable {public RippleDrawable(android.content.res.ColorStateList c,Drawable content,Drawable mask){super(0);if(content!=null)throw new AssertionError("solid ripple content");}}'
    }
    for path, content in extra.items():
        target=work/path;target.parent.mkdir(parents=True,exist_ok=True);target.write_text(content, encoding='utf-8')
    subprocess.run([javac_command,'-encoding','UTF-8','-d',str(work/'classes'),*map(str,work.rglob('*.java'))],env=environment,check=True,timeout=45)
    files=[]
    for name in ['R.kt','Test.kt']:
        p=work/name;p.write_text(stubs[name] + (chr(10) + text[start:end].replace('ColorStateList.valueOf', 'android.content.res.ColorStateList.valueOf') + chr(10) + text[text.index('private class ScreenAlignedBitmapDrawable'):text.index('private class BackgroundBeautyRuntime')].replace('    override fun onBoundsChange(bounds: Rect) {', '    fun onBoundsForTest() { updateDestination() }\n    override fun onBoundsChange(bounds: Rect) {') if name == 'Test.kt' else ''), encoding='utf-8');files.append(str(p))
    (work/'PixelFormat.kt').write_text('package android.graphics\nobject PixelFormat { const val TRANSLUCENT=-3;const val OPAQUE=-1 }', encoding='utf-8')

    compiler=[java_command,'-Dfile.encoding=UTF-8','-Xmx256m','-cp',str(lib/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect','-classpath',os.pathsep.join(map(str,(stdlib,work/'classes'))),'-d',str(work/'tests.jar')]
    subprocess.run(compiler+files+[str(work/'PixelFormat.kt')],env=environment,check=True,timeout=75)
    subprocess.run([java_command,'-Dfile.encoding=UTF-8','-cp',os.pathsep.join(map(str,(work/'tests.jar',work/'classes',stdlib))),'TestKt'],env=environment,check=True,timeout=15)

run_production_suite('test_home_side_panel_1970.py')
print('PASS obsolete edge-only background subtest redirects to production 1970 Host/Drawer/Gesture behavior suite')
