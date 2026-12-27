"""Count production homepage UI work with JVM fixtures; compile music against API 36.

No Gradle, network, APK or device execution. The fixtures execute extracted production
methods; legacy controls demonstrate that redundant work is observable by counters.
"""
from pathlib import Path
import os
import subprocess
import tempfile

from test_sidebar_weather_refresh import kotlin_toolchain, regression_environment

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / 'app/src/main/java/t/mma'
HOME = MAIN / 'hooks/items/homeextension'
PANEL = MAIN / 'hooks/items/homesidepanel'


def between(text, start, end):
    begin = text.index(start)
    return text[begin:text.index(end, begin)]


def jvm_sources():
    runtime = (HOME / 'HomeExtensionRuntime.kt').read_text(encoding='utf-8')
    side = (PANEL / 'HomeSidePanelRuntime.kt').read_text(encoding='utf-8')
    music = (HOME / 'HomeMusicPaintedView.kt').read_text(encoding='utf-8')
    resize = between(runtime, '        private fun resizeHeader(', '        fun safeRender()')
    resource_ids = between(side, '        private val hostResourceIds', '        // The chat ENTER')
    finder = between(side, '        private fun findActionBarContent(', '        private fun isWechatTab()')
    avatar = between(side, '        private fun bindAvatar(', '        private fun findActionBarContent(')
    post_active = between(side, '    private fun postActive(', '    private val HOME_TITLE')
    text_fields = between(music, '    private data class FittedText', '    private val changed:')
    text_draw = between(music, '    private fun text(', '    private fun spectrum(')
    icon_draw = between(music, '    private fun icon(', '    private fun playIcon(')
    time_text = between(music, '    private fun time(', '    companion object{')
    # Time hits use primitive slots and the existing arrays, rather than per-frame keys/arrays.
    assert 'private val timeSeconds=IntArray(4)' in text_fields
    assert 'private val timeValues=arrayOfNulls<String>(4)' in text_fields
    for allocation in ('IntArray(', 'arrayOf', 'Pair(', 'listOf(', 'mapOf('):
        assert allocation not in time_text, allocation
    cleanup = 'fittedTexts.clear();clearTimeCache();textConfiguration=null;textDirection=-1'
    assert cleanup in between(music, '    override fun onDetachedFromWindow()', '    override fun onLayout(')
    assert 'resetTextCacheIfNeeded()' in between(music, '    override fun onDraw(', '    private fun styleTwoHome(')
    # The optimization leaves playback cadence and visibility/lifetime ownership intact.
    assert 'if(snapshot.playing){scheduled=true;postDelayed(this,33)}' in music
    assert 'isAttachedToWindow&&isShown&&windowVisibility==VISIBLE&&hasWindowFocus()' in music
    assert 'if (list is ListView) list.removeHeaderView(session.root) else session.nativeHeader?.close()' in runtime
    assert 'HomeExtension8080Host.supports(hostInfo.versionName, hostCode)' in runtime

    sources = {
        'Configuration.kt': '''package android.content.res
class Configuration() {
 var locale="zh";var fontScale=1f;var densityDpi=160;var orientation=1
 constructor(other:Configuration):this(){locale=other.locale;fontScale=other.fontScale;densityDpi=other.densityDpi;orientation=other.orientation}
 override fun equals(other:Any?)=other is Configuration&&locale==other.locale&&fontScale==other.fontScale&&densityDpi==other.densityDpi&&orientation==other.orientation
 override fun hashCode()=locale.hashCode()
}
class Resources {
 val configuration=Configuration();var lookups=0
 fun getIdentifier(name:String,type:String,pkg:String):Int{lookups++;return mapOf("hb" to 11,"ih" to 12,"ez" to 13)[name]?:0}
}
''',
        'Context.kt': '''package android.content
open class Context(val cacheRoot:java.io.File=java.io.File(".")){val resources=android.content.res.Resources();val packageName="wechat"}
''',
        'Activity.kt': 'package android.app\nclass Activity(root:java.io.File):android.content.Context(root)\n',
        'View.kt': '''package android.view
open class View(var id:Int=0){
 var parent:ViewGroup?=null;var layoutWrites=0
 var layoutParams:ViewGroup.LayoutParams?=null
  set(value){field=value;layoutWrites++}
 @Suppress("UNCHECKED_CAST") fun <T:View> findViewById(target:Int):T?{
  if(id==target)return this as T
  if(this is ViewGroup)for(child in children)child.findViewById<T>(target)?.let{return it}
  return null
 }
}
open class ViewGroup(id:Int=0):View(id){
 open class LayoutParams(var width:Int,var height:Int)
 val children=mutableListOf<View>();val childCount get()=children.size
 fun getChildAt(i:Int)=children[i]
 fun add(child:View){children+=child;child.parent=this}
 fun remove(child:View){children.remove(child);child.parent=null}
}
class Toolbar:ViewGroup()
''',
        'Widgets.kt': '''package android.widget
class AbsListView {class LayoutParams(width:Int,height:Int):android.view.ViewGroup.LayoutParams(width,height)}
class RelativeLayout(id:Int=0):android.view.ViewGroup(id)
class ImageView:android.view.View(){
 var drawable:android.graphics.drawable.Drawable?=null;var binds=0
 fun setImageBitmap(bitmap:android.graphics.Bitmap?){binds++;drawable=bitmap?.let{android.graphics.drawable.BitmapDrawable(it)}}
}
''',
        'Drawable.kt': '''package android.graphics.drawable
open class Drawable
class BitmapDrawable(val bitmap:android.graphics.Bitmap):Drawable()
''',
        'Graphics.kt': '''package android.graphics
class Bitmap(val key:String){var isRecycled=false;enum class CompressFormat{PNG};fun compress(f:CompressFormat,q:Int,out:java.io.OutputStream):Boolean{out.write(1);return true}}
object BitmapFactory{
 val files=mutableMapOf<String,Bitmap>();var decoded=0;var streamBitmap=Bitmap("download")
 fun decodeFile(path:String):Bitmap?{decoded++;return files[path]}
 fun decodeStream(input:java.io.InputStream):Bitmap?=streamBitmap
}
class Typeface(val family:String,val style:Int){companion object{const val BOLD=1;fun create(f:String,s:Int)=Typeface(f,s)}}
open class Paint{
 var shader:Any?=null;var color=0;var typeface:Typeface?=null;var textSize=12f
 fun set(other:Paint){shader=other.shader;color=other.color;typeface=other.typeface;textSize=other.textSize}
 fun measureText(s:String):Float{measurements++;return s.length*textSize*.5f}
 companion object{var measurements=0}
}
class RectF(var left:Float=0f,var top:Float=0f,var right:Float=0f,var bottom:Float=0f){fun set(l:Float,t:Float,r:Float,b:Float){left=l;top=t;right=r;bottom=b}}
data class Draw(val text:String,val x:Float,val y:Float,val color:Int,val size:Float,val font:Typeface?)
class Canvas{
 val draws=mutableListOf<Draw>()
 fun drawText(s:String,x:Float,y:Float,p:Paint){draws+=Draw(s,x,y,p.color,p.textSize,p.typeface)}
 fun save()=1;fun translate(x:Float,y:Float){};fun restoreToCount(n:Int){}
}
''',
        'Text.kt': '''package android.text
class TextPaint:android.graphics.Paint()
object TextUtils{
 var calls=0;enum class TruncateAt{END}
 fun ellipsize(s:String,p:TextPaint,max:Float,end:TruncateAt):CharSequence{
  calls++;val count=(max/(p.textSize*.5f)).toInt().coerceAtLeast(0)
  return if(s.length<=count)s else if(count==0)"" else s.take(count-1)+"…"
 }
}
''',
        'Handler.kt': '''package android.os
object SystemClock{var now=10000L;fun uptimeMillis()=now}
class Handler{
 val tasks=java.util.ArrayDeque<Runnable>();val delayed=mutableListOf<Runnable>()
 @Synchronized fun post(r:Runnable){tasks.addLast(r)}
 fun postDelayed(r:Runnable,delay:Long){delayed+=r}
 fun drain(){while(tasks.isNotEmpty())tasks.removeFirst().run()}
}
''',
        'Storage.kt': '''package t.mma.preferences
object HchatStorage{fun storageDir(c:android.app.Activity)=c.cacheRoot}
''',
        'Api.kt': '''package t.mma.hooks.api.core
object WeChatApis{
 val self=Account();val contacts=Contacts();fun account()=self;fun contacts()=contacts
}
class Account{var id="one";fun selfWxId()=id}
class Contact(var avatarUrl:String="")
class Contacts{
 var queries=0;var url="";val threads=mutableListOf<String>()
 fun getContact(id:String):Contact{queries++;threads+=Thread.currentThread().name;return Contact(url)}
}
''',
        'Log.kt': '''package t.mma.utils
object HLog{var errors=0;fun e(s:String,t:Throwable){errors++};fun i(s:String){}}
''',
    }
    sources['Production.kt'] = '''package homeperf
import android.app.Activity
import android.graphics.*
import android.os.*
import android.view.*
import android.widget.*
import t.mma.hooks.api.core.WeChatApis
import t.mma.utils.HLog
import java.io.File
import java.io.FileOutputStream
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
class ResizeSession(val listHeader:Boolean){val root=View();fun size(h:Int)=resizeHeader(h)
''' + resize + '''
 fun legacySize(height:Int){root.layoutParams=if(listHeader)AbsListView.LayoutParams(-1,height) else (root.layoutParams?:ViewGroup.LayoutParams(-1,height)).apply{width=-1;this.height=height}}
}
class Finder(val activity:Activity){
''' + resource_ids + finder + '''
 fun find(root:ViewGroup)=findActionBarContent(root)
}
class ManualExecutor{
 val queued=java.util.ArrayDeque<Runnable>();var reject=false
 fun execute(r:Runnable){if(reject)throw java.util.concurrent.RejectedExecutionException();queued.addLast(r)}
 fun runAll(){val failure=java.util.concurrent.atomic.AtomicReference<Throwable>();val t=Thread({try{while(queued.isNotEmpty())queued.removeFirst().run()}catch(e:Throwable){failure.set(e)}},"fixture-worker");t.start();t.join();failure.get()?.let{throw it}}
}
class Prefs{
 val values=mutableMapOf<String,Any>();fun getString(k:String,d:String?)=values[k] as? String?:d
 fun getLong(k:String,d:Long)=values[k] as? Long?:d
 fun edit()=this;fun putString(k:String,v:String):Prefs{values[k]=v;return this}
 fun putLong(k:String,v:Long):Prefs{values[k]=v;return this};fun apply(){}
}
class AvatarSession(val activity:Activity){
 val active=AtomicBoolean(true);var attached=true;val handler=Handler();val profileLoader=ManualExecutor();val prefs=Prefs()
 var avatar:ImageView?=ImageView();val avatarLoading=AtomicBoolean(false);var avatarUrl:String?=null
 var retainedAvatar:Bitmap?=null;var loadedAvatarAccount:String?=null;var nextAvatarAttemptAt=0L
 val avatarRetry=Runnable{loadAvatar()}
''' + post_active + avatar + '''
 fun poll(){SystemClock.now+=2000;loadAvatar()}
 fun finish(){profileLoader.runAll();handler.drain()}
 fun seed(account:String,bitmap:Bitmap){
  val hash=MessageDigest.getInstance("SHA-256").digest(account.toByteArray()).joinToString(""){"%02x".format(it)}
  val file=File(File(activity.cacheRoot,"home_profile").apply{mkdirs()},"$hash.png");file.writeBytes(byteArrayOf(1));BitmapFactory.files[file.absolutePath]=bitmap
 }
}
class MusicIcon(val context:Any,val key:String){
 var currentTextColor=-1;var colorWrites=0;var width=0;var height=0;var layouts=0;var draws=0
 fun setTextColor(v:Int){colorWrites++;currentTextColor=v}
 fun layout(l:Int,t:Int,r:Int,b:Int){layouts++;width=r-l;height=b-t};fun draw(c:Canvas){draws++}
}
class TextSession{
 val resources=android.content.res.Resources();var layoutDirection=0;val context=Any()
 private val p=Paint();private val textPaint=android.text.TextPaint()
 private val boldTypeface=Typeface.create("sans-serif",Typeface.BOLD)
 private val icons=mutableMapOf<String,MusicIcon>();private val hits=mutableListOf<Pair<RectF,String>>()
 private val hitPool=mutableListOf<Pair<RectF,String>>();private var sx=1f
''' + text_fields + text_draw + icon_draw + time_text + '''
 fun draw(s:String,size:Float=12f,max:Float=48f,color:Int=7,center:Boolean=true,x:Float=100f):Draw{
  resetTextCacheIfNeeded();val canvas=Canvas();text(canvas,s,x,20f,size,max,color,center);return canvas.draws.single()
 }
 fun legacyDraw(s:String,size:Float=12f,max:Float=48f,color:Int=7,center:Boolean=true,x:Float=100f):Draw{
  p.shader=null;p.color=color;p.typeface=boldTypeface;p.textSize=size;textPaint.set(p)
  val t=android.text.TextUtils.ellipsize(s,textPaint,max,android.text.TextUtils.TruncateAt.END).toString()
  return Canvas().also{it.drawText(t,if(center)x-p.measureText(t)/2 else x,20f,p)}.draws.single()
 }
  fun detach(){''' + cleanup + '''}
  fun cached()=fittedTexts.size
  fun timestamp(ms:Int):String{resetTextCacheIfNeeded();return time(ms)}
  fun legacyTime(ms:Int)="%02d:%02d".format(ms.coerceAtLeast(0)/60000,ms.coerceAtLeast(0)/1000%60)
  fun timeKeys()=timeSeconds
  fun timeStrings()=timeValues
  fun setFont(font:Typeface){javaClass.getDeclaredField("boldTypeface").apply{isAccessible=true}.set(this,font)}
 fun drawIcon(color:Int=-1,size:Float=19f):MusicIcon{hits.clear();icon(Canvas(),"play","play",50f,50f,size,color);return icons.getValue("play")}
 fun hit()=hits.single().first
}
'''
    sources['Test.kt'] = '''package homeperf
import android.app.Activity
import android.graphics.*
import android.os.SystemClock
import android.view.*
import android.widget.*
import android.text.TextUtils
import t.mma.hooks.api.core.WeChatApis
fun layoutTest(){
 val current=ResizeSession(true);repeat(100){current.size(-2)}
 val old=ResizeSession(true);repeat(100){old.legacySize(-2)}
 check(current.root.layoutWrites==1&&old.root.layoutWrites==100){"layout counter did not distinguish legacy"}
 val params=current.root.layoutParams;current.size(0);check(current.root.layoutWrites==2&&current.root.layoutParams===params)
 class Native:ViewGroup.LayoutParams(12,34){val token=42}
 val recycler=ResizeSession(false);val native=Native();recycler.root.layoutParams=native;repeat(100){recycler.size(-2)}
 check(recycler.root.layoutWrites==2&&recycler.root.layoutParams===native&&native.width==-1&&native.height==-2&&native.token==42)
 recycler.size(0);check(recycler.root.layoutParams===native&&native.height==0)
 val invalid=ResizeSession(true);invalid.root.layoutParams=ViewGroup.LayoutParams(-1,-2);invalid.size(-2);check(invalid.root.layoutParams is AbsListView.LayoutParams)
 println("PASS header: 100 unchanged requests => 1 layout write vs legacy 100; height/type changes apply; native parameters retained")
}
fun resourceTest(root:java.io.File){
 val activity=Activity(root);val finder=Finder(activity);val decor=ViewGroup()
 repeat(100){check(finder.find(decor)==null)};check(activity.resources.lookups==3)
 val legacy=Activity(root);repeat(100){for(name in listOf("hb","ih","ez"))legacy.resources.getIdentifier(name,"id",legacy.packageName)}
 check(legacy.resources.lookups==300)
 val toolbar=Toolbar();val host=RelativeLayout(11);toolbar.add(host);decor.add(toolbar)
 check(finder.find(decor)===host&&activity.resources.lookups==3)
 toolbar.remove(host);val replacement=RelativeLayout(11);toolbar.add(replacement);check(finder.find(decor)===replacement)
 toolbar.remove(replacement);val direct=ViewGroup(12);decor.add(direct);check(finder.find(decor)===direct)
 decor.remove(direct);toolbar.id=13;check(finder.find(decor)===toolbar)
 println("PASS header resources: 100 absent-host scans => 3 lookups vs legacy 300; late/replaced native hosts still discovered")
}
fun avatarTest(root:java.io.File){
 val api=WeChatApis.contacts;WeChatApis.self.id="one";api.url="";api.queries=0
 val session=AvatarSession(Activity(root));val first=Bitmap("one");session.seed("one",first)
 repeat(100){session.poll()};check(api.queries==0&&session.profileLoader.queued.size==1){"UI lookup or duplicate work"}
 session.finish();check(api.queries==1&&api.threads.all{it=="fixture-worker"})
 check(session.loadedAvatarAccount=="one"&&session.retainedAvatar===first&&session.avatar!!.binds==1)
 val before=api.queries;repeat(100){session.poll()};check(api.queries==before&&session.avatar!!.binds==1)
 val legacy=ImageView();repeat(100){api.getContact("one");legacy.setImageBitmap(first)};check(api.queries-before==100&&legacy.binds==100)
 session.avatar!!.drawable=null;session.poll();check(session.avatar!!.binds==2)
 session.avatar!!.setImageBitmap(Bitmap("foreign"));session.poll();check(session.avatar!!.binds==4)
 session.avatar=ImageView();session.poll();check(session.avatar!!.binds==1)
 api.url="changed-but-retained";val reads=api.queries;session.poll();check(api.queries==reads){"retained source policy changed"}
 api.url="";WeChatApis.self.id="two";val second=Bitmap("two");session.seed("two",second);session.poll();session.finish()
 check(session.loadedAvatarAccount=="two"&&session.retainedAvatar===second)
 // A stale account/detached callback must not overwrite the currently bound bitmap.
 WeChatApis.self.id="late";session.seed("late",Bitmap("late"));session.poll();session.profileLoader.runAll();WeChatApis.self.id="two";session.handler.drain()
 check(session.retainedAvatar===second&&!session.avatarLoading.get())
 WeChatApis.self.id="detached";session.seed("detached",Bitmap("detached"));session.poll();session.profileLoader.runAll();session.attached=false;session.handler.drain();check(session.retainedAvatar===second)
 val stopped=AvatarSession(Activity(root));stopped.poll();stopped.active.set(false);val queries=api.queries;stopped.finish();check(api.queries==queries&&!stopped.avatarLoading.get())
 val rejected=AvatarSession(Activity(root));rejected.profileLoader.reject=true;rejected.poll();check(!rejected.avatarLoading.get())
 val blank=AvatarSession(Activity(root));WeChatApis.self.id="";blank.poll();check(blank.profileLoader.queued.isEmpty()&&!blank.avatarLoading.get())
 // Preserve the old source comparison when the retained bitmap becomes unusable.
 val recycled=AvatarSession(Activity(root));WeChatApis.self.id="recycled";recycled.loadedAvatarAccount="recycled";recycled.avatarUrl="same";recycled.retainedAvatar=Bitmap("old").apply{isRecycled=true};api.url="same"
 val decoded=BitmapFactory.decoded;recycled.poll();recycled.finish();check(BitmapFactory.decoded==decoded&&recycled.avatar!!.binds==0)
 val local=java.io.File(root,"source.bin").apply{writeBytes(byteArrayOf(1))};api.url=local.toURI().toString();recycled.seed("recycled",Bitmap("disk"));recycled.poll();recycled.finish()
 check(recycled.retainedAvatar===BitmapFactory.streamBitmap&&recycled.avatarUrl==api.url)
 println("PASS avatar: 100 retained polls => 0 contact lookups/rebinds vs legacy 100/100; first lookup worker-only; clear/replace/account/source/recycled/stale/detach/reject gates")
}
fun textTest(){
 val text=TextSession();TextUtils.calls=0;Paint.measurements=0
 val first=text.draw("静态标题 long title");repeat(999){check(text.draw("静态标题 long title")==first)}
 check(TextUtils.calls==1&&Paint.measurements==1){"static text still measured per frame"}
 val before=TextUtils.calls;repeat(1000){check(text.legacyDraw("静态标题 long title")==first)};check(TextUtils.calls-before==1000)
 for(source in listOf("","短标题","长标题与emoji🌈 and English words"))for(size in listOf(9f,12.5f,25f))for(width in listOf(0f,20f,100f))for(center in listOf(false,true)){
  check(text.draw(source,size,width,18,center,71f)==text.legacyDraw(source,size,width,18,center,71f)){"ellipsis/position mismatch"}
 }
 val changed=TextSession();TextUtils.calls=0;changed.draw("title");changed.draw("title",color=2,center=false,x=50f);check(TextUtils.calls==1)
 changed.draw("title",size=13f);changed.draw("title",max=30f);changed.draw("changed");check(TextUtils.calls==4)
 changed.layoutDirection=1;changed.draw("changed");check(TextUtils.calls==5)
 changed.resources.configuration.locale="ar";changed.draw("changed");check(TextUtils.calls==6)
 changed.resources.configuration.fontScale=1.3f;changed.draw("changed");check(TextUtils.calls==7)
 changed.resources.configuration.densityDpi=320;changed.draw("changed");check(TextUtils.calls==8)
 changed.resources.configuration.orientation=2;changed.draw("changed");check(TextUtils.calls==9)
 changed.setFont(Typeface.create("other",Typeface.BOLD));changed.draw("changed");check(TextUtils.calls==10)
 changed.detach();check(changed.cached()==0);changed.draw("changed");check(TextUtils.calls==11)
 val bounded=TextSession();repeat(80){bounded.draw("line$it")};check(bounded.cached()==32)
 val count=TextUtils.calls;bounded.draw("line0");check(TextUtils.calls==count+1&&bounded.cached()==32)
 val icon=TextSession();val glyph=icon.drawIcon();repeat(99){icon.drawIcon()};check(glyph.colorWrites==0&&glyph.layouts==1&&glyph.draws==100)
 repeat(100){glyph.setTextColor(-1)};check(glyph.colorWrites==100)
 icon.drawIcon(7);icon.drawIcon(7);check(glyph.colorWrites==101)
 icon.drawIcon(7,25f);check(glyph.layouts==2&&icon.hit().left<50&&icon.hit().right>50)
  println("PASS music: 1000 static labels => 1 ellipsis/measurement vs legacy 1000; exact fixture output; 32-entry bound; font/size/width/config/RTL/detach invalidation; icon writes only on color change")
}
fun timeTest(){
 val oldDefault=java.util.Locale.getDefault()
 val oldFormat=java.util.Locale.getDefault(java.util.Locale.Category.FORMAT)
 val oldDisplay=java.util.Locale.getDefault(java.util.Locale.Category.DISPLAY)
 try{
  java.util.Locale.setDefault(java.util.Locale.US)
  val text=TextSession();val keys=text.timeKeys();val values=text.timeStrings()
  val current=java.util.IdentityHashMap<String,Boolean>();val legacy=java.util.IdentityHashMap<String,Boolean>()
  val position=text.timestamp(12000);val duration=text.timestamp(600000)
  repeat(1000){
   val first=text.timestamp(12000+it%1000);val second=text.timestamp(600000+it%1000)
   check(first===position&&second===duration)
   current[first]=true;current[second]=true
   legacy[text.legacyTime(12000+it%1000)]=true;legacy[text.legacyTime(600000+it%1000)]=true
  }
  check(current.size==2&&legacy.size==2000){"time objects still allocated per frame or negative control ineffective"}
  check(text.timeKeys()===keys&&text.timeStrings()===values&&keys.size==4&&values.size==4)
  check(text.timestamp(12999)===position)
  val advanced=text.timestamp(13000);check(advanced=="00:13"&&advanced!==position)
  check(text.timestamp(12001)===position){"seek-back/same-second cache miss"}
  check(text.timestamp(59999)=="00:59"&&text.timestamp(60000)=="01:00")
  val zero=text.timestamp(0);check(text.timestamp(-1)===zero&&text.timestamp(Int.MIN_VALUE)===zero&&text.timestamp(999)===zero)
  check(text.timestamp(1000)=="00:01")
  val bounded=TextSession();val evicted=bounded.timestamp(0);repeat(12){bounded.timestamp((it+1)*1000)}
  check(bounded.timeKeys().count{it>=0}==4&&bounded.timeStrings().count{it!=null}==4)
  check(bounded.timestamp(0)==evicted&&bounded.timestamp(0)!==evicted)
  // Every configured locale uses the original Java/Kotlin format, including localized decimal digits.
  val times=listOf(Int.MIN_VALUE,-60001,-1,0,999,1000,10999,12345,59999,60000,60001,3600123,Int.MAX_VALUE)
  for(tag in listOf("en-US","zh-CN","ar-EG","fa-IR","bn-BD","en-US-u-nu-arab")){
   java.util.Locale.setDefault(java.util.Locale.Category.FORMAT,java.util.Locale.forLanguageTag(tag))
   for(ms in times)check(text.timestamp(ms)==text.legacyTime(ms)){"legacy time/locale mismatch: $tag/$ms"}
  }
  java.util.Locale.setDefault(java.util.Locale.Category.FORMAT,java.util.Locale.US)
  val latin=text.timestamp(12000)
  java.util.Locale.setDefault(java.util.Locale.Category.DISPLAY,java.util.Locale.JAPAN)
  check(text.timestamp(12999)===latin){"DISPLAY-only locale unnecessarily invalidated FORMAT cache"}
  java.util.Locale.setDefault(java.util.Locale.Category.FORMAT,java.util.Locale.forLanguageTag("ar-EG"))
  check(java.util.Locale.getDefault()!=java.util.Locale.getDefault(java.util.Locale.Category.FORMAT))
  val arabic=text.timestamp(12000)
  check(arabic==text.legacyTime(12000)&&arabic!=latin&&arabic.any{it in '٠'..'٩'})
  java.util.Locale.setDefault(java.util.Locale.Category.FORMAT,java.util.Locale.US)
  val freshLatin=text.timestamp(12000);check(freshLatin==latin&&freshLatin!==latin)
  // Configuration/direction and detach clear slots in place, even if FORMAT locale is unchanged.
  text.resources.configuration.fontScale=1.2f;val resized=text.timestamp(12000);check(resized==latin&&resized!==freshLatin)
  text.resources.configuration.orientation=2;val rotated=text.timestamp(12000);check(rotated==latin&&rotated!==resized)
  text.layoutDirection=1;val rtl=text.timestamp(12000);check(rtl==latin&&rtl!==rotated)
  text.detach();check(keys.all{it == -1}&&values.all{it==null})
  val attached=text.timestamp(12000);check(attached==latin&&attached!==rtl)
  check(text.timeKeys()===keys&&text.timeStrings()===values){"cache clear allocated replacement arrays"}
  println("PASS time: 2000 repeated position/duration reads => 2 String identities vs legacy 2000; 4 primitive slots reused; second/seek/clamp/overflow boundaries; FORMAT locales/localized digits, DISPLAY independence, config/RTL/detach invalidation")
 }finally{
  java.util.Locale.setDefault(oldDefault)
  java.util.Locale.setDefault(java.util.Locale.Category.FORMAT,oldFormat)
  java.util.Locale.setDefault(java.util.Locale.Category.DISPLAY,oldDisplay)
 }
}
fun main(args:Array<String>){val root=java.io.File(args.single()).apply{mkdirs()};layoutTest();resourceTest(root);avatarTest(root);textTest();timeTest()}
'''
    return sources


def run_jvm(libs, java, env):
    std = next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
    with tempfile.TemporaryDirectory(prefix='home-ui-performance-', dir=env['HCHAT_TEST_TMP']) as directory:
        work = Path(directory)
        for name, text in jvm_sources().items():
            (work / name).write_text(text, encoding='utf-8')
        output = work / 'classes'
        subprocess.run([java, '-Xmx384m', '-cp', str(libs / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                        '-nowarn', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', str(std),
                        '-d', str(output), *map(str, work.glob('*.kt'))], env=env, check=True, timeout=90)
        subprocess.run([java, '-cp', os.pathsep.join(map(str, (output, std))), 'homeperf.TestKt', str(work / 'data')],
                       env=env, check=True, timeout=30)


def android_sdk_jar(env):
    sdk_roots = [env.get('ANDROID_SDK_ROOT'), env.get('ANDROID_HOME'),
                 ROOT.parent / '.toolchain/android-sdk', '/usr/lib/android-sdk']
    candidates = [env.get('ANDROID_JAR')]
    candidates += [Path(p) / 'platforms/android-36/android.jar' for p in sdk_roots if p]
    sdk = next((Path(p) for p in candidates if p and Path(p).is_file()), None)
    if sdk is None:
        raise RuntimeError('Set ANDROID_JAR to Android API 36 android.jar')
    return sdk


def sdk_discovery_test(env):
    with tempfile.TemporaryDirectory(prefix='home-ui-sdk-discovery-', dir=env['HCHAT_TEST_TMP']) as directory:
        work = Path(directory)
        explicit = work / 'explicit.jar'
        sdk_root = work / 'sdk-root/platforms/android-36/android.jar'
        sdk_home = work / 'sdk-home/platforms/android-36/android.jar'
        for candidate in (explicit, sdk_root, sdk_home):
            candidate.parent.mkdir(parents=True, exist_ok=True)
            candidate.touch()
        environment = {'ANDROID_JAR': str(explicit), 'ANDROID_SDK_ROOT': str(work / 'sdk-root'),
                       'ANDROID_HOME': str(work / 'sdk-home')}
        assert android_sdk_jar(environment) == explicit
        environment['ANDROID_JAR'] = ''
        assert android_sdk_jar(environment) == sdk_root
        environment['ANDROID_SDK_ROOT'] = str(work / 'missing-root')
        assert android_sdk_jar(environment) == sdk_home
    print('PASS SDK discovery: explicit jar / ANDROID_SDK_ROOT / ANDROID_HOME precedence without local toolchain', flush=True)


def compile_music_sdk(libs, java, env):
    std = next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
    sdk = android_sdk_jar(env)
    stubs = {
        'Storage.kt': '''package t.mma.preferences
object HchatStorage{fun preferences(c:android.content.Context,n:String):android.content.SharedPreferences=TODO();fun resourceDirectory(c:android.content.Context,f:String)=java.io.File("/tmp",f)}
''',
        'Log.kt': 'package t.mma.utils\nobject HLog{fun e(s:String,t:Throwable){}}',
        'Home.kt': '''package t.mma.hooks.items.homeextension
object HomeMusic{fun setListener(f:()->Unit){};fun removeListener(f:()->Unit){}}
object HomeExtensionSettings{const val MUSIC_AVATAR_SLOT="home_music_avatar";const val MUSIC_THREE_AVATAR_SLOT="home_music_three_avatar";const val MUSIC_ALPHA="music_alpha";const val MUSIC_STYLE_TWO_HEIGHT="music_style_two_height";const val MUSIC_STYLE_TWO_HEIGHT_DP=100;fun preferences(c:android.content.Context):android.content.SharedPreferences=TODO()}
class MusicIcon(c:android.content.Context,s:String):android.widget.TextView(c)
''',
        'Images.kt': '''package t.mma.hooks.items.homesidepanel
object SidePanelImages{fun hasImage(c:android.content.Context,s:String)=false;fun load(c:android.content.Context,s:String):android.graphics.Bitmap?=null}
''',
    }
    drawable = (HOME / 'CalendarBackground.kt').read_text(encoding='utf-8')
    stubs['Drawable.kt'] = 'package t.mma.hooks.items.homeextension\nimport android.graphics.*\nimport android.graphics.drawable.Drawable\n' + drawable[drawable.index('internal class CalendarBackgroundDrawable'):]
    with tempfile.TemporaryDirectory(prefix='home-ui-music-sdk-', dir=env['HCHAT_TEST_TMP']) as directory:
        work = Path(directory)
        for name, text in stubs.items():
            (work / name).write_text(text, encoding='utf-8')
        sources = [HOME / name for name in ('HomeMusicPaintedView.kt', 'HomeMusicStyleTwoBackground.kt', 'HomeMusicLyrics.kt', 'PhotoTransformController.kt')]
        sources.append(PANEL / 'GradientOrbitStroke.kt')
        subprocess.run([java, '-Xmx384m', '-cp', str(libs / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                        '-nowarn', '-no-stdlib', '-no-reflect', '-jvm-target', '17',
                        '-classpath', os.pathsep.join(map(str, (std, sdk))), '-d', str(work / 'classes'),
                        *map(str, sources), *map(str, work.glob('*.kt'))], env=env, check=True, timeout=90)
    print('PASS complete production music canvas/background/gesture Android API 36 SDK compile; no Gradle', flush=True)


def main():
    libs, java = kotlin_toolchain()
    env = regression_environment()
    sdk_discovery_test(env)
    run_jvm(libs, java, env)
    compile_music_sdk(libs, java, env)
    print('BOUNDARY: JVM work counters and Android ABI checks, not device frame-time/R8/visual acceptance', flush=True)


if __name__ == '__main__':
    main()
