"""Run the whole production floating session/runtime/view/geometry against JVM Android doubles.

No Gradle, device, network or copied playback state machine. The Compose panel is
an explicit boundary here; check_voice_panel_ui_sdk.py separately compiles it and
the four previews against real Android/Compose/Miuix APIs.
"""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile
import textwrap

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / 'app/src/main/java/t/mma'
TOOLCHAIN = next((p / '.toolchain' for p in ROOT.parents if (p / '.toolchain/folded-kotlin').is_dir()), ROOT.parent / '.toolchain')
JAVA = os.environ.get('VOICE_TEST_JAVA') or shutil.which('java') or str(TOOLCHAIN / 'jdk-21.0.13+9/bin/java.exe')
LIB = Path(os.environ.get('VOICE_TEST_KOTLIN_LIB') or os.environ.get('KOTLIN_LIB_DIR') or TOOLCHAIN / 'folded-kotlin')
STDLIB = next(LIB.glob('kotlin-stdlib-[0-9]*.jar'))

STUBS = {
    'Context.kt': '''package android.content
open class Context(open val packageName:String = "com.tencent.mm") {
 open val applicationContext: Context get() = this
 val resources = android.content.res.Resources()
 val packageManager = android.content.pm.PackageManager()
}
interface SharedPreferences {
 fun getBoolean(key:String, default:Boolean):Boolean
 fun getString(key:String, default:String?):String?
 fun getFloat(key:String, default:Float):Float
 fun edit():Editor
 fun registerOnSharedPreferenceChangeListener(listener:OnSharedPreferenceChangeListener)
 fun unregisterOnSharedPreferenceChangeListener(listener:OnSharedPreferenceChangeListener)
 fun interface OnSharedPreferenceChangeListener { fun onSharedPreferenceChanged(prefs:SharedPreferences,key:String?) }
 interface Editor {fun putBoolean(key:String,value:Boolean):Editor;fun putString(key:String,value:String?):Editor;fun putFloat(key:String,value:Float):Editor;fun apply()}
}
class Prefs:SharedPreferences {
 val values=linkedMapOf<String,Any?>();val listeners=linkedSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()
 override fun getBoolean(key:String,default:Boolean)=values[key] as? Boolean ?: default
 override fun getString(key:String,default:String?)=values[key] as? String ?: default
 override fun getFloat(key:String,default:Float)=values[key] as? Float ?: default
 override fun registerOnSharedPreferenceChangeListener(listener:SharedPreferences.OnSharedPreferenceChangeListener){check(listeners.add(listener))}
 override fun unregisterOnSharedPreferenceChangeListener(listener:SharedPreferences.OnSharedPreferenceChangeListener){check(listeners.remove(listener))}
 override fun edit()=object:SharedPreferences.Editor {
  val changed=linkedMapOf<String,Any?>()
  override fun putBoolean(key:String,value:Boolean)=apply{changed[key]=value}
  override fun putString(key:String,value:String?)=apply{changed[key]=value}
  override fun putFloat(key:String,value:Float)=apply{changed[key]=value}
  override fun apply(){values.putAll(changed);changed.keys.forEach{key->listeners.toList().forEach{it.onSharedPreferenceChanged(this@Prefs,key)}}}
 }
}
class ContentValues {
 val values=mutableMapOf<String,String>()
 constructor()
 constructor(other:ContentValues){values.putAll(other.values)}
 fun put(key:String,value:String){values[key]=value}
 fun containsKey(key:String)=values.containsKey(key)
 fun getAsString(key:String)=values[key]
}
''',
    'Package.kt': '''package android.content.pm
class PackageInfo {var versionName:String?="8.0.80";var versionCode=3220;var longVersionCode=3220L}
class PackageManager {val info=PackageInfo();fun getPackageInfo(name:String,flags:Int)=info}
''',
    'Resources.kt': '''package android.content.res
class Configuration {var uiMode=0;companion object{const val UI_MODE_NIGHT_MASK=48;const val UI_MODE_NIGHT_YES=32}}
class Resources {val configuration=Configuration();val displayMetrics=Metrics()}
class Metrics {var density=1f}
''',
    'Os.kt': '''package android.os
class Bundle
object Build {object VERSION {var SDK_INT=36}}
object SystemClock {var now=1000L;fun uptimeMillis()=now}
class Looper {companion object{private val main=Looper();fun getMainLooper()=main;fun myLooper()=main}}
class Handler(looper:Looper) {
 fun post(action:Runnable):Boolean=postDelayed(action,0)
 fun postDelayed(action:Runnable,delay:Long):Boolean {synchronized(queue){queue+=Entry(this,action,SystemClock.now+delay)};return true}
 fun removeCallbacks(action:Runnable){synchronized(queue){queue.removeAll{it.handler===this&&it.action===action}}}
 companion object {
  data class Entry(val handler:Handler,val action:Runnable,val at:Long)
  val queue=mutableListOf<Entry>()
  fun drain(){repeat(1000){val entry=synchronized(queue){queue.firstOrNull{it.at<=SystemClock.now}?.also{queue.remove(it)}}?:return;entry.action.run()};error("unbounded immediate handler loop")}
  fun advance(ms:Long){SystemClock.now+=ms;drain()}
 }
}
''',
    'Activity.kt': '''package android.app
open class Application(name:String="com.tencent.mm"):android.content.Context(name) {
 interface ActivityLifecycleCallbacks {
  fun onActivityCreated(activity:Activity,state:android.os.Bundle?);fun onActivityStarted(activity:Activity)
  fun onActivityResumed(activity:Activity);fun onActivityPaused(activity:Activity);fun onActivityStopped(activity:Activity)
  fun onActivitySaveInstanceState(activity:Activity,state:android.os.Bundle);fun onActivityDestroyed(activity:Activity)
 }
 val callbacks=linkedSetOf<ActivityLifecycleCallbacks>()
 fun registerActivityLifecycleCallbacks(value:ActivityLifecycleCallbacks){check(callbacks.add(value))}
 fun unregisterActivityLifecycleCallbacks(value:ActivityLifecycleCallbacks){check(callbacks.remove(value))}
 fun pause(activity:Activity){callbacks.toList().forEach{it.onActivityPaused(activity)}}
 fun resume(activity:Activity){callbacks.toList().forEach{it.onActivityResumed(activity)}}
 fun destroy(activity:Activity){activity.isDestroyed=true;callbacks.toList().forEach{it.onActivityDestroyed(activity)}}
}
class Activity(val application:Application,name:String=application.packageName):android.content.Context(name) {
 override val applicationContext get()=application
 var isFinishing=false;var isDestroyed=false
 val window=android.view.Window(this)
}
''',
    'View.kt': '''package android.view
open class View(val context:android.content.Context) {
 val resources get()=context.resources
 var parent:ViewGroup?=null;var layoutParams:ViewGroup.LayoutParams?=null
  var visibility=VISIBLE;var width=0;var height=0;var measuredWidth=0;var measuredHeight=0
   var isAttachedToWindow=true;val isShown:Boolean get()=visibility==VISIBLE&&(parent?.isShown!=false);var windowVisibility=VISIBLE;var invalidatedFrames=0
  fun postInvalidateOnAnimation(){invalidatedFrames++}
  var contentDescriptionWrites=0;var layoutRequests=0;var invalidations=0
  var contentDescription:CharSequence=""
   set(value){field=value;contentDescriptionWrites++}
  var isClickable=false;var isFocusable=false;var importantForAccessibility=0
 var rootWindowInsets:WindowInsets?=WindowInsets()
  fun setLayerType(type:Int,paint:Any?){};fun requestLayout(){layoutRequests++};fun invalidate(){invalidations++};fun bringToFront(){}
 fun performHapticFeedback(type:Int)=true
 fun postOnAnimation(action:Runnable){frames+=action}
 val frames=mutableListOf<Runnable>()
 fun frame(){val items=frames.toList();frames.clear();items.forEach{it.run()}}
 fun setMeasuredDimension(w:Int,h:Int){measuredWidth=w;measuredHeight=h}
 open fun onMeasure(w:Int,h:Int){}
 open fun onDraw(canvas:android.graphics.Canvas){}
  open fun onTouchEvent(event:MotionEvent)=false
  open fun performClick()=false
  open fun onAttachedToWindow(){}
  open fun onVisibilityChanged(changedView:View,visibility:Int){}
  open fun onWindowVisibilityChanged(visibility:Int){}
  open fun onDetachedFromWindow(){}
 open fun onInitializeAccessibilityNodeInfo(info:android.view.accessibility.AccessibilityNodeInfo){}
 open fun performAccessibilityAction(action:Int,args:android.os.Bundle?)=false
 fun interface OnLayoutChangeListener{fun onLayoutChange(v:View,l:Int,t:Int,r:Int,b:Int,ol:Int,ot:Int,or:Int,ob:Int)}
 companion object {
  const val VISIBLE=0;const val INVISIBLE=4;const val LAYER_TYPE_SOFTWARE=1;const val IMPORTANT_FOR_ACCESSIBILITY_NO=2;const val IMPORTANT_FOR_ACCESSIBILITY_YES=1
  fun resolveSize(size:Int,spec:Int)=if(spec>0) spec else size
 }
}
open class ViewGroup(context:android.content.Context):View(context) {
 open class LayoutParams(var width:Int,var height:Int)
 val children=mutableListOf<View>();val listeners=linkedSetOf<View.OnLayoutChangeListener>()
 var failAdd=false
 fun addView(view:View,params:LayoutParams){if(failAdd)error("injected addView failure");check(view.parent==null);view.layoutParams=params;view.parent=this;children+=view}
 fun removeView(view:View?){if(view!=null&&children.remove(view)){view.parent=null;view.onDetachedFromWindow()}}
 fun addOnLayoutChangeListener(value:View.OnLayoutChangeListener){listeners+=value}
 fun removeOnLayoutChangeListener(value:View.OnLayoutChangeListener){listeners-=value}
 fun requestDisallowInterceptTouchEvent(disallow:Boolean){}
 fun resize(w:Int,h:Int){val ow=width;val oh=height;width=w;height=h;listeners.toList().forEach{it.onLayoutChange(this,0,0,w,h,0,0,ow,oh)}}
}
class Window(activity:android.app.Activity){val decorView=ViewGroup(activity).apply{width=400;height=800}}
object Gravity {const val TOP=48;const val START=8388611}
object HapticFeedbackConstants {const val LONG_PRESS=0}
class ViewConfiguration {val scaledTouchSlop=8;companion object{fun get(context:android.content.Context)=ViewConfiguration();fun getLongPressTimeout()=500}}
class MotionEvent(val actionMasked:Int,val x:Float,val y:Float,val rawX:Float=x,val rawY:Float=y){companion object{const val ACTION_DOWN=0;const val ACTION_UP=1;const val ACTION_MOVE=2;const val ACTION_CANCEL=3}}
class WindowInsets {
 var systemWindowInsetLeft=0;var systemWindowInsetTop=24;var systemWindowInsetRight=0;var systemWindowInsetBottom=20
 fun getInsets(type:Int)=Insets(systemWindowInsetLeft,systemWindowInsetTop,systemWindowInsetRight,systemWindowInsetBottom)
 data class Insets(val left:Int,val top:Int,val right:Int,val bottom:Int)
 object Type {fun systemBars()=1;fun displayCutout()=2}
}
''',
    'Graphics.kt': '''package android.graphics
class Paint(flags:Int){var color=0;var strokeWidth=0f;var strokeCap=Cap.ROUND;var style=Style.FILL;var textSize=0f;var typeface:Typeface?=null;var shader:Shader?=null;var isFilterBitmap=false
 fun measureText(text:String)=text.length*textSize*.6f
  val fontMetrics get()=FontMetrics().also{getFontMetrics(it)}
  fun getFontMetrics(metrics:FontMetrics):Float {metrics.ascent=-textSize*.8f;metrics.descent=textSize*.2f;return textSize}
  class FontMetrics {var ascent=0f;var descent=0f;init{allocations++}}
  fun setShadowLayer(a:Float,b:Float,c:Float,d:Int){};fun clearShadowLayer(){};enum class Cap{ROUND};enum class Style{FILL,STROKE};companion object{const val ANTI_ALIAS_FLAG=1;var allocations=0}}
class Bitmap(val width:Int=100,val height:Int=100){var isRecycled=false;fun recycle(){isRecycled=true}}
open class Shader {enum class TileMode{CLAMP}}
class BitmapShader(val bitmap:Bitmap,x:Shader.TileMode,y:Shader.TileMode):Shader(){fun setLocalMatrix(matrix:Matrix){}}
class Matrix {fun setScale(x:Float,y:Float){};fun postTranslate(x:Float,y:Float){}}
object Color {const val WHITE=-1;fun rgb(r:Int,g:Int,b:Int)=(255 shl 24) or (r shl 16) or (g shl 8) or b}
class Typeface {companion object{val DEFAULT=Typeface();val DEFAULT_BOLD=Typeface()}}
class RectF {var left=0f;var right=0f;var top=0f;var bottom=0f;fun set(l:Float,t:Float,r:Float,b:Float){left=l;top=t;right=r;bottom=b};fun width()=right-left;fun contains(x:Float,y:Float)=x>=left&&x<=right&&y>=top&&y<=bottom}
 class Path {enum class Direction{CW};fun addCircle(x:Float,y:Float,r:Float,d:Direction){};fun moveTo(x:Float,y:Float){};fun lineTo(x:Float,y:Float){};fun close(){}}
 class Movie(val frameWidth:Int=100,val frameHeight:Int=100,val durationMs:Int=200) {
  var at=0;val times=mutableListOf<Int>();fun width()=frameWidth;fun height()=frameHeight;fun duration()=durationMs
  fun setTime(time:Int):Boolean{at=time;times+=time;return true}
  fun draw(canvas:Canvas,x:Float,y:Float){canvas.movies++;canvas.movieTimes+=at;canvas.movieTurns+=canvas.currentTurns()}
 }
class Canvas {
    val texts=mutableListOf<String>();var arcs=0;val rotations=mutableListOf<Float>()
    data class TextDraw(val text:String,val x:Float,val y:Float,val size:Float,val color:Int)
    val textDraws=mutableListOf<TextDraw>()
   data class Turn(val degrees:Float,val x:Float,val y:Float)
   val turns=mutableListOf<Turn>();private val stack=mutableListOf<List<Turn>>();private var active=listOf<Turn>()
   val pictureTurns=mutableListOf<List<Turn>>();val armTurns=mutableListOf<List<Turn>>();val controlTurns=mutableListOf<List<Turn>>()
    val badges=mutableListOf<List<Float>>();var closeDiscs=0;var pictures=0;var movies=0
    val movieTimes=mutableListOf<Int>();val movieTurns=mutableListOf<List<Turn>>();fun currentTurns()=active
    var clips=0;fun clipPath(path:Path):Boolean{clips++;return true};fun translate(x:Float,y:Float){}
   fun save(){stack+=active};fun restore(){active=stack.removeAt(stack.lastIndex)};fun scale(x:Float,y:Float){}
   fun rotate(degrees:Float,x:Float,y:Float){rotations+=degrees;val turn=Turn(degrees,x,y);turns+=turn;active=active+turn}
   fun drawRoundRect(l:Float,t:Float,r:Float,b:Float,rx:Float,ry:Float,p:Paint){if(p.color==0x88000000.toInt())badges+=listOf(l,t,r,b,rx,ry)}
   fun drawCircle(x:Float,y:Float,r:Float,p:Paint){if(p.color==0x88000000.toInt()){closeDiscs++;controlTurns+=active};if(p.shader!=null){pictures++;pictureTurns+=active}};fun drawLine(x:Float,y:Float,x2:Float,y2:Float,p:Paint){}
   fun drawText(text:String,x:Float,y:Float,p:Paint){texts+=text;textDraws+=TextDraw(text,x,y,p.textSize,p.color);controlTurns+=active};fun drawPath(path:Path,p:Paint){armTurns+=active}
  fun drawArc(l:Float,t:Float,r:Float,b:Float,start:Float,sweep:Float,useCenter:Boolean,p:Paint){arcs++;controlTurns+=active}
}
''',
    'Accessibility.kt': '''package android.view.accessibility
class AccessibilityNodeInfo {var className:CharSequence="";val actions=mutableListOf<AccessibilityAction>();fun addAction(action:AccessibilityAction){actions+=action};class AccessibilityAction(val id:Int,val label:String)}
''',
    'FrameLayout.kt': '''package android.widget
class FrameLayout {class LayoutParams(width:Int,height:Int,val gravity:Int):android.view.ViewGroup.LayoutParams(width,height){var leftMargin=0;var topMargin=0}}
''',
    'Media.kt': '''package android.media
class PlaybackParams {var speed=1f;private set;fun setSpeed(value:Float)=apply{speed=value};fun setPitch(value:Float)=this}
class MediaPlayer {
 var currentPosition=0;var starts=0;var pauses=0;var releases=0;var playbackParams=PlaybackParams()
 var isPlaying=false
 private var onPrepared:((MediaPlayer)->Unit)?=null;private var onCompletion:((MediaPlayer)->Unit)?=null
 private var onError:((MediaPlayer,Int,Int)->Boolean)?=null
 private var capturedPrepared:((MediaPlayer)->Unit)?=null
 private var capturedCompletion:((MediaPlayer)->Unit)?=null
 init{created+=this}
 fun setDataSource(path:String){if(failData) error("injected dataSource failure")}
 fun setOnPreparedListener(value:((MediaPlayer)->Unit)?){onPrepared=value;if(value!=null)capturedPrepared=value}
 fun setOnCompletionListener(value:((MediaPlayer)->Unit)?){onCompletion=value;if(value!=null)capturedCompletion=value}
 fun setOnErrorListener(value:((MediaPlayer,Int,Int)->Boolean)?){onError=value}
 fun prepareAsync(){}
 fun prepared(){onPrepared?.invoke(this)}
 fun complete(){onCompletion?.invoke(this)}
 fun fail(){onError?.invoke(this,1,2)}
 fun latePrepared(){capturedPrepared?.invoke(this)}
 fun lateComplete(){capturedCompletion?.invoke(this)}
 fun start(){if(failStart)error("injected start failure");isPlaying=true;starts++;check(created.count{it.isPlaying}==1){"two players are audible"}}
 fun pause(){isPlaying=false;pauses++}
 fun seekTo(value:Int){currentPosition=value}
 fun release(){isPlaying=false;releases++}
 companion object{val created=mutableListOf<MediaPlayer>();var failData=false;var failStart=false}
}
''',
    'Storage.kt': '''package t.mma.preferences
object HchatStorage {val prefs=android.content.Prefs();fun preferences(context:android.content.Context,name:String)=prefs}
''',
    'ApiLog.kt': '''package t.mma.hooks.api.core
object WeChatApis {
 val self=t.mma.hooks.api.contact.WeChatAccountApi();fun account()=self
  val changes=Changes();var dbReady=true;fun databaseChanges()=changes.takeIf{dbReady}
}
class Changes {
 val listeners=linkedSetOf<(t.mma.hooks.api.model.DatabaseChange?)->Unit>()
 fun subscribe(callback:(t.mma.hooks.api.model.DatabaseChange?)->Unit):Subscription{listeners+=callback;return Subscription(callback)}
 inner class Subscription(val callback:(t.mma.hooks.api.model.DatabaseChange?)->Unit){fun unsubscribe(){check(listeners.remove(callback))}}
 fun dispatch(change:t.mma.hooks.api.model.DatabaseChange){listeners.toList().forEach{it(change)}}
}
''',
    'Account.kt': '''package t.mma.hooks.api.contact
class WeChatAccountApi {var id="wxid_fixture";var databaseId="";var refreshes=0;fun selfWxId()=id;fun refreshSelfWxId():String{refreshes++;if(databaseId.isNotBlank())id=databaseId;return databaseId};companion object{const val FIELD_WXID=2}}
''',
    'Log.kt': '''package t.mma.utils
object HLog {val errors=mutableListOf<Throwable>();fun e(message:String,error:Throwable){errors+=error}}
''',
    'Ui.kt': '''package t.mma.ui.miuix
data class VoicePanelAudio(val playablePath:String,val sourcePath:String,val realDurationMillis:Int,val format:String="WAV",val sampleRate:Int=24000,val sourceBytes:Long=1000,val pcmPath:String="",val pcmSampleRate:Int=24000,val retain:()->AutoCloseable={AutoCloseable{}},val alternative:VoicePanelAudio?=null,val trackLabel:String="",val notice:String="")
object VoiceForwardMiuixDialog {
 interface DialogHandle{fun close();fun isShowing():Boolean}
 class Handle(val dismissed:()->Unit):DialogHandle{var showing=true;override fun close(){if(showing){showing=false;active--;dismissed()}};override fun isShowing()=showing;init{active++;check(active==1){"overlapping full-screen layers"}}}
 var active=0
}
object VoicePreviewPanelDialog {
 var last:VoiceForwardMiuixDialog.Handle?=null;var session:t.mma.hooks.items.voicepreview.VoiceFloatingPlaybackSession?=null
 var settings:(()->Unit)?=null;var forwards:((VoicePanelAudio)->Unit)?=null;var shows=0;var failShow=false
 fun show(activity:android.app.Activity,declaredDurationMillis:Int,sender:String,sentAtMillis:Long,takeoverEnabled:Boolean,onTakeoverChanged:(Boolean)->Unit,prepareAudio:()->VoicePanelAudio?,onDismiss:()->Unit,onForward:((VoicePanelAudio)->Unit)?=null,floatingSession:t.mma.hooks.items.voicepreview.VoiceFloatingPlaybackSession?=null,onFloatingSettings:(()->Unit)?=null):VoiceForwardMiuixDialog.DialogHandle {
  if(failShow)error("injected panel creation failure")
  shows++;session=floatingSession;settings=onFloatingSettings;forwards=onForward
  return VoiceForwardMiuixDialog.Handle(onDismiss).also{last=it}
 }
}
object VoiceFloatingSettingsDialog {
  var last:VoiceForwardMiuixDialog.Handle?=null;var collapse:(()->Unit)?=null;var failShow=false
  var artworkPicking:((Boolean)->Unit)?=null
  fun show(activity:android.app.Activity,changed:(Boolean)->Unit,onCollapse:()->Unit,onDismiss:()->Unit,onArtworkPicking:(Boolean)->Unit={}):VoiceForwardMiuixDialog.DialogHandle{
   if(failShow)error("injected settings creation failure")
   collapse=onCollapse;artworkPicking=onArtworkPicking;return VoiceForwardMiuixDialog.Handle(onDismiss).also{last=it}
 }
}
''',
    'Artwork.kt': '''package t.mma.hooks.items.voicepreview
object VoiceFloatingArtwork {
 class Image(val bitmap:android.graphics.Bitmap?=null,val movie:android.graphics.Movie?=null){fun recycle(){bitmap?.recycle()}}
 var image:android.graphics.Bitmap?=null;var loads=0
 fun load(context:android.content.Context,callback:(Image?)->Unit):AutoCloseable{loads++;callback(image?.let{Image(bitmap=it)});return AutoCloseable{}}
}
''',
}

TEST = '''package t.mma.hooks.items.voicepreview
import android.app.Activity
import android.app.Application
import android.os.Handler
import android.media.MediaPlayer
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import t.mma.ui.miuix.*
import t.mma.preferences.HchatStorage
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

private fun finishPreparation(session:VoiceFloatingPlaybackSession) {
 val field=session.javaClass.getDeclaredField("work").apply{isAccessible=true}
 (field.get(session) as? Future<*>)?.get(5,TimeUnit.SECONDS)
 Handler.drain()
}
private fun playback(runtime:VoiceFloatingRuntime):VoiceFloatingPlaybackSession? =
 runtime.javaClass.getDeclaredField("session").apply{isAccessible=true}.get(runtime) as? VoiceFloatingPlaybackSession
private fun bubble(activity:Activity)=activity.window.decorView.children.single() as VoiceFloatingPlayerView
private fun setFloating(value:Boolean){HchatStorage.prefs.edit().putBoolean(VoicePreviewSettings.KEY_FLOATING_ENABLE,value).apply()}
private fun frame(activity:Activity){activity.window.decorView.frame();Handler.drain()}
private fun shown(runtime:VoiceFloatingRuntime,activity:Activity,id:Long=1,onRelease:()->Unit={},retain:()->AutoCloseable={AutoCloseable{}}):VoiceFloatingPlaybackSession {
 check(runtime.show(activity,id,185000,"sender",0,{VoicePanelAudio("play-$id.wav","source-$id.silk",185000,retain=retain)},onRelease){_,_,_->})
 val current=playback(runtime)!!;finishPreparation(current);frame(activity);return current
}
private fun draw(view:VoiceFloatingPlayerView) {
 val params=view.layoutParams!!;view.width=params.width;view.height=params.height
 view.onDraw(android.graphics.Canvas())
}
  fun main() {
   runForwardHandoffTests()
   // Compile the complete production View twice, replacing only the new
   // FontMetrics call with its historical allocating form in the second copy.
   // Compare every recorded text coordinate/style and count real constructor calls.
   var coordinateCases=0
   for(style in VoiceFloatingStyle.entries)for(scale in listOf(.5f,1f,2f))for(duration in listOf(0,185000,Int.MAX_VALUE)) {
    val context=android.content.Context()
    val current=VoiceFloatingPlayerView(context).apply{this.style=style;width=(style.widthDp*scale).toInt();height=(style.heightDp*scale).toInt()}
    val historical=AllocatingVoiceFloatingPlayerView(context).apply{this.style=style;width=current.width;height=current.height}
    val value=VoiceFloatingPlaybackSession.Snapshot(preparedAudio=VoicePanelAudio("","",duration),loading=false,position=if(duration==0)0 else minOf(duration,45000))
    current.state=value;historical.state=value
    var currentAllocations=0;var historicalAllocations=0
    repeat(240) {
     val a=android.graphics.Canvas();val b=android.graphics.Canvas()
     val before=android.graphics.Paint.allocations;current.onDraw(a);currentAllocations+=android.graphics.Paint.allocations-before
     val oldBefore=android.graphics.Paint.allocations;historical.onDraw(b);historicalAllocations+=android.graphics.Paint.allocations-oldBefore
     check(a.textDraws==b.textDraws&&a.badges==b.badges&&a.closeDiscs==b.closeDiscs&&a.arcs==b.arcs){"$style/$scale/$duration draw changed"}
    }
    check(currentAllocations==0){"$style allocated $currentAllocations FontMetrics during 240 production draws"}
    check(historicalAllocations==240*(if(style==VoiceFloatingStyle.BAR)2 else 1))
    coordinateCases++
   }
   println("PASS FontMetrics: $coordinateCases production View old/new text coordinate/size/color and badge draw cases x240 frames; zero new metrics versus historical 240/480")
  // Measure production setters/drawing rather than a copied model of their behavior.
  val perfContext=android.content.Context()
  for(style in VoiceFloatingStyle.entries){
   val view=VoiceFloatingPlayerView(perfContext).apply{
    this.style=style;width=style.widthDp;height=style.heightDp
    state=VoiceFloatingPlaybackSession.Snapshot(preparedAudio=VoicePanelAudio("","",185000),loading=false,position=45000)
   }
   val layouts=view.layoutRequests;val redraws=view.invalidations;val descriptions=view.contentDescriptionWrites
   repeat(300){view.style=style;view.state=view.state.copy()}
   check(view.layoutRequests==layouts&&view.invalidations==redraws&&view.contentDescriptionWrites==descriptions)
   val first=android.graphics.Canvas();view.onDraw(first)
   repeat(240){
    val frame=android.graphics.Canvas();view.onDraw(frame)
    check(frame.texts.size==first.texts.size)
    frame.texts.forEachIndexed{index,text->check(text===first.texts[index]){"$style allocated time label during draw"}}
   }
   repeat(9){view.state=view.state.copy(position=45100+it*100)}
   check(view.contentDescriptionWrites==descriptions&&view.invalidations==redraws+9)
   check(view.state.position==45900)
   view.state=view.state.copy(position=46000)
   check(view.contentDescriptionWrites==descriptions+1&&"0:46 / 3:05" in view.contentDescription)
   view.state=view.state.copy(playing=true)
   check(view.contentDescriptionWrites==descriptions+2&&"正在播放" in view.contentDescription)
   view.style=if(style==VoiceFloatingStyle.RECORD)VoiceFloatingStyle.BAR else VoiceFloatingStyle.RECORD
   check(view.layoutRequests==layouts+1)
   check(("点击唱臂" in view.contentDescription)==(view.style==VoiceFloatingStyle.RECORD))
  }
  val quiet=VoiceFloatingPlaybackSession(0,0,"",0,{null},{},{true})
  var deliveries=0;quiet.observe{deliveries++}
  repeat(100){quiet.pause();quiet.setSpeed(1f)}
  check(deliveries==1)
  quiet.close();check(deliveries==2)
  val alternate=VoicePanelAudio("alternate","",7000)
  val primary=VoicePanelAudio("primary","",3000,alternative=alternate)
  for(index in listOf(-1,0,1,2)){
   val value=VoiceFloatingPlaybackSession.Snapshot(preparedAudio=primary,selectedIndex=index)
   check(value.audio===value.tracks.getOrNull(index))
   check(value.duration==(value.audio?.realDurationMillis?:0))
  }
  println("PASS performance counters: 300 equal updates cause zero layouts/redraws/accessibility writes; 240 draws reuse time labels in all styles; sub-second progress preserved, second/play/style accessibility refreshed; equal session snapshots emit once")
  // Exact gate keeps older/currently-unverified builds on the old path.
 val app=Application();val chat=Activity(app);val home=Activity(app)
 check(VoiceFloatingRuntime.supports(chat))
 for((version,code) in listOf("8.0.80" to 3219L,"8.0.78" to 3180L,"8.0.81" to 3220L)){
  chat.packageManager.info.versionName=version;chat.packageManager.info.longVersionCode=code
  check(!VoiceFloatingRuntime.supports(chat))
 }
 chat.packageManager.info.versionName="8.0.80";chat.packageManager.info.longVersionCode=3220
 check(!HchatStorage.prefs.getBoolean(VoicePreviewSettings.KEY_FLOATING_ENABLE,VoicePreviewSettings.DEFAULT_FLOATING_ENABLE))

 // Current-package admission is exact; a Context alias must still belong to
 // the same Application instance. Prefix-only and same-package foreign apps fail.
 val cloneApp=Application("com.tencent.mm.clone");val alias=Activity(cloneApp,"com.tencent.mm")
 val cloneRuntime=VoiceFloatingRuntime(cloneApp,onTakeoverChanged={})
 val cloneSession=shown(cloneRuntime,alias,90)
 check(!cloneSession.snapshot.closed&&VoicePreviewPanelDialog.last!!.isShowing())
  val foreignOwners=listOf(Activity(Application("com.tencent.mm.clone")),Activity(Application("com.tencent.mm.clone"),"com.tencent.mm"),Activity(cloneApp,"org.example.external"))
  for(foreign in foreignOwners) {
   var releases=0
   check(!cloneRuntime.show(foreign,91,0,"",0,{error("foreign owner prepared")},{releases++}){_,_,_->})
   check(releases==1&&playback(cloneRuntime)===cloneSession)
  }
  setFloating(true);VoicePreviewPanelDialog.last!!.close()
  check(bubble(alias).state.preparedAudio!=null)
  val nextAlias=Activity(cloneApp,"com.tencent.mm.clone.page")
  cloneApp.pause(alias);cloneApp.resume(nextAlias)
  check(alias.window.decorView.children.isEmpty()&&bubble(nextAlias).state.preparedAudio!=null&&playback(cloneRuntime)===cloneSession)
  for(foreign in foreignOwners){cloneApp.resume(foreign);check(foreign.window.decorView.children.isEmpty()&&bubble(nextAlias).state.preparedAudio!=null)}
  cloneRuntime.close();check(cloneApp.callbacks.isEmpty())
  setFloating(false)
  println("PASS floating clone: same-Application Context alias opens/transfers on lifecycle; different Application/external package rejected at entry/resume, failed input released and existing session retained")

 // OFF pending presentation: owner pause before the first frame retires rather than hiding an orphan.
 val offPending=VoiceFloatingRuntime(chat,onTakeoverChanged={})
 check(offPending.show(chat,99,0,"",0,{VoicePanelAudio("pending","pending",1000)},{}){_,_,_->})
 val abandoned=playback(offPending)!!
 app.pause(chat);frame(chat)
 check(abandoned.snapshot.closed&&playback(offPending)==null&&VoiceForwardMiuixDialog.active==0)
 offPending.close()

 // OFF: original owner pause/no resume autoplay, dismiss and destroy retire resources.
 var releases=0;var leases=0
 val off=VoiceFloatingRuntime(chat,onTakeoverChanged={})
 val old=shown(off,chat,onRelease={releases++},retain={leases++;AutoCloseable{leases--}})
 val oldMedia=MediaPlayer.created.last();oldMedia.prepared();check(old.snapshot.playing&&leases==1)
 app.pause(home);check(old.snapshot.playing)
 app.pause(chat);check(!old.snapshot.playing&&oldMedia.pauses==1)
 app.resume(chat);check(oldMedia.starts==1)
 old.togglePlayback();check(old.snapshot.playing)
 old.pause();old.seek(1f);old.togglePlayback()
 check(old.snapshot.playing&&old.snapshot.position==0&&oldMedia.currentPosition==0)
 VoicePreviewPanelDialog.last!!.close()
 check(old.snapshot.closed&&oldMedia.releases==1&&leases==0&&releases==1)
 check(chat.window.decorView.children.isEmpty())
 shown(off,chat,2,onRelease={releases++});app.destroy(chat)
 check(playback(off)==null&&releases==2)
 off.close();check(app.callbacks.isEmpty()&&HchatStorage.prefs.listeners.isEmpty())
 println("PASS default OFF: exact version gate, foreign owner ignored, owner pause/no-auto-resume, dismiss/destroy release and callbacks removed")
 val settingsOwner=Activity(app);val offSettings=VoiceFloatingRuntime(settingsOwner,onTakeoverChanged={})
 val settingsPlayback=shown(offSettings,settingsOwner,98)
 VoicePreviewPanelDialog.settings!!();frame(settingsOwner)
 app.pause(settingsOwner);app.resume(settingsOwner);VoiceFloatingSettingsDialog.last!!.close();frame(settingsOwner)
 check(settingsPlayback.snapshot.closed&&playback(offSettings)==null&&VoiceForwardMiuixDialog.active==0)
  offSettings.close()

  // System image selection preserves the exact OFF settings owner, but never auto-resumes audio.
  val pickerOwner=Activity(app);val pickerRuntime=VoiceFloatingRuntime(pickerOwner,onTakeoverChanged={})
  val pickerSession=shown(pickerRuntime,pickerOwner,97)
  MediaPlayer.created.last().prepared();VoicePreviewPanelDialog.settings!!();frame(pickerOwner)
  VoiceFloatingSettingsDialog.artworkPicking!!(true);app.pause(pickerOwner)
  check(!pickerSession.snapshot.closed&&!pickerSession.snapshot.playing&&VoiceFloatingSettingsDialog.last!!.isShowing())
  app.resume(pickerOwner);VoiceFloatingSettingsDialog.artworkPicking!!(false)
  check(!pickerSession.snapshot.playing)
  VoiceFloatingSettingsDialog.last!!.close();frame(pickerOwner)
  check(playback(pickerRuntime)===pickerSession&&VoicePreviewPanelDialog.session===pickerSession)
  pickerRuntime.close()
  println("PASS artwork picker: OFF owner settings survive system selection, playback pauses without auto-resume, returns to same session")

 // ON: close only the panel, keep the exact player and lease through same-Activity chat-list return.
 val a=Activity(app);val b=Activity(app);setFloating(true)
 val runtime=VoiceFloatingRuntime(a,onTakeoverChanged={})
 val current=shown(runtime,a,3,onRelease={releases++},retain={leases++;AutoCloseable{leases--}})
 val media=MediaPlayer.created.last();media.prepared();val count=MediaPlayer.created.size
 media.currentPosition=45000;Handler.advance(100);check(current.snapshot.position==45000)
 VoicePreviewPanelDialog.last!!.close()
 check(bubble(a).state.position==45000&&current.snapshot.playing&&leases==1&&media.releases==0)
 val original=bubble(a);original.onOpen();check(VoiceForwardMiuixDialog.active==0)
 frame(a);check(VoicePreviewPanelDialog.session===current&&MediaPlayer.created.size==count)
 VoicePreviewPanelDialog.last!!.close();check(bubble(a).state.playing)
 app.pause(a);check(current.snapshot.playing&&a.window.decorView.children.isEmpty())
 app.resume(b)
 check(bubble(b).state.playing&&playback(runtime)===current&&MediaPlayer.created.size==count&&media.releases==0)
 app.destroy(a);check(current.snapshot.playing&&leases==1)
 bubble(b).onToggle();check(!current.snapshot.playing)
 bubble(b).onSeek(.5f);check(current.snapshot.position==92500&&media.currentPosition==92500)
 bubble(b).onToggle();check(current.snapshot.playing&&MediaPlayer.created.size==count)

 // Real view touch handling: long-press drag never dispatches play/seek/open/close.
 val v=bubble(b);draw(v);var toggles=0;var opens=0;var closes=0;var seeks=0;var drags=0
 val toggle=v.onToggle;val open=v.onOpen;val close=v.onClose;val seek=v.onSeek;val drag=v.onDrag
 v.onToggle={toggles++;toggle()};v.onOpen={opens++;open()};v.onClose={closes++;close()};v.onSeek={seeks++;seek(it)}
 v.onDrag={x,y->drags++;drag(x,y)}
 v.onTouchEvent(MotionEvent(0,29f,41f));Handler.advance(500)
 v.onTouchEvent(MotionEvent(2,29f,41f,5000f,-5000f));v.onTouchEvent(MotionEvent(1,29f,41f,5000f,-5000f))
 check(drags==1&&toggles==0&&opens==0&&closes==0&&seeks==0)
 var params=v.layoutParams as FrameLayout.LayoutParams
 check(params.leftMargin==110&&params.topMargin==32)
 check(HchatStorage.prefs.getFloat(VoicePreviewSettings.KEY_FLOATING_POSITION_X,0f)==1f)
 check(HchatStorage.prefs.getFloat(VoicePreviewSettings.KEY_FLOATING_POSITION_Y,1f)==0f)
 v.onTouchEvent(MotionEvent(0,29f,41f));v.onTouchEvent(MotionEvent(1,29f,41f));check(toggles==1)
 v.onTouchEvent(MotionEvent(0,100f,51f));v.onTouchEvent(MotionEvent(1,100f,51f));check(seeks==1)
 v.onTouchEvent(MotionEvent(0,29f,41f));v.onTouchEvent(MotionEvent(2,49f,61f));Handler.advance(600)
 v.onTouchEvent(MotionEvent(1,49f,61f));check(toggles==1&&drags==1)
 b.window.decorView.resize(160,240);params=v.layoutParams as FrameLayout.LayoutParams
 check(params.width==144&&params.leftMargin==8&&params.topMargin==32)
 app.pause(b);val c=Activity(app);c.window.decorView.resize(0,0);app.resume(c)
 check(bubble(c).visibility==View.INVISIBLE)
 c.window.decorView.resize(500,400);params=bubble(c).layoutParams as FrameLayout.LayoutParams
 check(bubble(c).visibility==View.VISIBLE&&params.leftMargin==210&&params.topMargin==32)
 check(MediaPlayer.created.size==count)
 println("PASS ON: same player+state+retain across panel/list/Activity, seek/pause/resume, long-press drag without click, normalized saved position, insets/small-window clamp, invisible pre-layout attach")

 // Switching style changes the real view only, never the player; settings remove old full-screen layer first.
 bubble(c).onOpen();frame(c)
 VoicePreviewPanelDialog.settings!!();check(VoiceForwardMiuixDialog.active==0);frame(c)
 check(VoiceFloatingSettingsDialog.last!!.isShowing())
 for(style in VoiceFloatingStyle.entries){
  HchatStorage.prefs.edit().putString(VoicePreviewSettings.KEY_FLOATING_STYLE,style.key).apply()
  check(MediaPlayer.created.size==count)
 }
 VoiceFloatingSettingsDialog.collapse!!();VoiceFloatingSettingsDialog.last!!.close();frame(c)
 check(bubble(c).style==VoiceFloatingStyle.BAR&&MediaPlayer.created.size==count)

 // Reopen same message keeps identity; switching retires old one before preparing another.
 var discarded=0
 check(runtime.show(c,3,185000,"ignored",0,{error("same message re-decoded")},{discarded++}){_,_,_->})
 check(discarded==1&&playback(runtime)===current);frame(c)
 val replacement=shown(runtime,c,4,onRelease={releases++},retain={leases++;AutoCloseable{leases--}})
 check(current.snapshot.closed&&media.releases==1&&leases==1)
 val replacementMedia=MediaPlayer.created.last();replacementMedia.prepared()
 media.latePrepared();media.lateComplete();check(playback(runtime)===replacement&&replacement.snapshot.playing)
 replacementMedia.complete();check(!replacement.snapshot.playing&&replacement.snapshot.completed&&leases==0&&replacementMedia.releases==1)
 replacement.togglePlayback();val replay=MediaPlayer.created.last();check(replay!==replacementMedia)
 replay.prepared();check(replacement.snapshot.playing&&replacement.snapshot.position==0&&leases==1)
 VoicePreviewPanelDialog.last!!.close();bubble(c).onClose()
 check(replacement.snapshot.closed&&leases==0&&replay.releases==1&&playback(runtime)==null)
 println("PASS style/settings: all four persisted styles are view-only, next-frame handoff, same-message reuse, replacement/stale callbacks, completion releases playback lease, replay and explicit close")

 // The very same drawing used in 2x2 previews has genuinely distinct geometries and labels.
 for(style in VoiceFloatingStyle.entries){
  val preview=VoiceFloatingPlayerView(c,true);preview.style=style
  preview.width=style.widthDp;preview.height=style.heightDp
  preview.state=VoiceFloatingPlaybackSession.Snapshot(preparedAudio=VoicePanelAudio("","",185000),loading=false,position=45000)
  val canvas=android.graphics.Canvas();preview.onDraw(canvas)
  when(style){
    VoiceFloatingStyle.CAPSULE -> check(canvas.texts==listOf("0:45")&&canvas.arcs==0)
   VoiceFloatingStyle.STANDARD -> check(canvas.texts==listOf("0:45 / 3:05")&&canvas.arcs==0)
    VoiceFloatingStyle.RECORD -> check(canvas.texts==listOf("0:45")&&canvas.arcs==1&&style.widthDp==124)
   VoiceFloatingStyle.BAR -> check(canvas.texts==listOf("0:45","3:05")&&canvas.arcs==0)
   }
   check(canvas.closeDiscs==1&&canvas.badges.size==if(style==VoiceFloatingStyle.BAR)2 else 1)
   for(badge in canvas.badges){check(badge[0]>=0&&badge[2]<=style.widthDp&&badge[3]<=style.heightDp);check(badge[4]==(badge[3]-badge[1])/2)}
    if(style==VoiceFloatingStyle.RECORD){
    preview.recordArtwork=android.graphics.Bitmap(256,512)
    val art=android.graphics.Canvas();preview.onDraw(art);check(art.pictures==1)
     preview.recordArtwork=null;val cleared=android.graphics.Canvas();preview.onDraw(cleared);check(cleared.pictures==0)
    }
    preview.state=VoiceFloatingPlaybackSession.Snapshot(preparedAudio=VoicePanelAudio("","",Int.MAX_VALUE),loading=false,position=Int.MAX_VALUE)
    val longTime=android.graphics.Canvas();preview.onDraw(longTime)
    for(badge in longTime.badges)check(badge[2]<=style.widthDp&&badge[3]<=style.heightDp)
    if(style==VoiceFloatingStyle.BAR){
     check(longTime.badges.first()[2]<=89f&&longTime.badges.last()[2]<=278f)
    }
   }
  // All record controls follow the same scaled geometry as the picture, including a small host window.
  for(scale in listOf(.5f,1f,2f)){
   val record=VoiceFloatingPlayerView(c);record.style=VoiceFloatingStyle.RECORD
   record.width=(124*scale).toInt();record.height=(140*scale).toInt()
   record.state=VoiceFloatingPlaybackSession.Snapshot(preparedAudio=VoicePanelAudio("","",185000),loading=false,position=45000)
   var play=0;var closeCount=0;var openCount=0;val positions=mutableListOf<Float>()
   record.onToggle={play++};record.onClose={closeCount++};record.onOpen={openCount++};record.onSeek={positions+=it}
   record.onDraw(android.graphics.Canvas())
   fun tap(x:Float,y:Float){record.onTouchEvent(MotionEvent(0,x*scale,y*scale));record.onTouchEvent(MotionEvent(1,x*scale,y*scale))}
    tap(106f,64f);tap(108f,12f);tap(58f,28f);tap(82f,80f);tap(58f,132f);tap(6f,80f);tap(30f,8f)
    check(openCount==0) { "record whitespace must not open the panel" };tap(80f,125f)
    check(play==1&&closeCount==1&&openCount==1&&positions==listOf(0f,.25f,.5f,.75f)) { "scale=$scale play=$play close=$closeCount open=$openCount seeks=$positions" }
     fun arm(canvas:android.graphics.Canvas)=canvas.turns.single{it.x==104f&&it.y==32f}.degrees
     val paused=android.graphics.Canvas();record.onDraw(paused);check(arm(paused)==-22f)
     record.state=record.state.copy(playing=true)
     val begin=android.graphics.Canvas();record.onDraw(begin);check(arm(begin)==-22f)
     Handler.advance(160)
     val halfway=android.graphics.Canvas();record.onDraw(halfway);check(arm(halfway)==-11f)
     record.state=record.state.copy(playing=false)
     val reversed=android.graphics.Canvas();record.onDraw(reversed);check(arm(reversed)==-11f)
     Handler.advance(320)
     val parked=android.graphics.Canvas();record.onDraw(parked);check(arm(parked)==-22f)
     record.state=record.state.copy(playing=true);Handler.advance(320)
     val lowered=android.graphics.Canvas();record.onDraw(lowered);check(arm(lowered)==0f)
     record.state=record.state.copy(playing=false);Handler.advance(320)
     val frames=record.invalidatedFrames;record.onDraw(android.graphics.Canvas());check(record.invalidatedFrames==frames)
     record.visibility=View.INVISIBLE;record.onVisibilityChanged(record,View.INVISIBLE);record.state=record.state.copy(playing=true)
     record.onDraw(android.graphics.Canvas());check(record.invalidatedFrames==frames)
    record.visibility=View.VISIBLE;Handler.advance(320)
    tap(117f,96f);tap(93f,96f);check(play==3)
   }
   println("PASS actual preview/player drawing: four translucent time capsules/circular close buttons, bounded labels, shared circular artwork, record arm controls/ring seek at 0.5x/1x/2x, smooth arm park/lower/reverse, no invisible or paused-settled animation frames")

   // Compare real production touch dispatch to the actual rounded badges emitted
   // by drawTime(), across all styles/scales and loading/failure/long labels.
   for(style in VoiceFloatingStyle.entries)for(scale in listOf(.5f,1f,2f)){
    val view=VoiceFloatingPlayerView(c).apply{this.style=style;width=(style.widthDp*scale).toInt();height=(style.heightDp*scale).toInt()}
    var opened=0;var toggled=0;var closed=0;var sought=0;var dragged=0;var dragEnded=0
    view.onOpen={opened++};view.onToggle={toggled++};view.onClose={closed++};view.onSeek={sought++}
    view.onDrag={_,_->dragged++};view.onDragEnd={dragEnded++}
    view.performClick();check(opened==0) { "whole-view click is not a time capsule" }
    val accessibility=android.view.accessibility.AccessibilityNodeInfo();view.onInitializeAccessibilityNodeInfo(accessibility)
    val openAction=accessibility.actions.single{it.label=="播放时间：返回完整面板"}
    check(view.performAccessibilityAction(openAction.id,null)&&opened==1)
    opened=0
    fun event(action:Int,x:Float,y:Float)=view.onTouchEvent(MotionEvent(action,x*scale,y*scale))
    fun tap(x:Float,y:Float){event(0,x,y);event(1,x,y)}
    // No stale or uninitialised rectangle is an entry point before the first draw.
    tap(1f,1f);check(opened==0)
    val normal=VoiceFloatingPlaybackSession.Snapshot(preparedAudio=VoicePanelAudio("","",185000),loading=false,position=45000)
    for(snapshot in listOf(normal,normal.copy(loading=true),normal.copy(failure="fixture failure"),
      normal.copy(position=Int.MAX_VALUE,preparedAudio=VoicePanelAudio("","",Int.MAX_VALUE)),
      VoiceFloatingPlaybackSession.Snapshot(loading=false))){
     view.state=snapshot
     val canvas=android.graphics.Canvas();view.onDraw(canvas)
     fun inBadge(x:Float,y:Float)=canvas.badges.any{b ->
      val radius=(b[3]-b[1])/2f
      val nearest=x.coerceIn(b[0]+radius,b[2]-radius)
      x>=b[0]&&x<=b[2]&&y>=b[1]&&y<=b[3]&&
       (x-nearest)*(x-nearest)+(y-(b[1]+b[3])/2f)*(y-(b[1]+b[3])/2f)<=radius*radius
     }
     for(x in 1 until style.widthDp step 5)for(y in 1 until style.heightDp step 5){
      val before=opened;tap(x.toFloat(),y.toFloat())
      check(opened==before+if(inBadge(x.toFloat(),y.toFloat()))1 else 0){"$style scale=$scale returned from ($x,$y) outside the drawn time capsule"}
     }
     for(badge in canvas.badges){
      val x=(badge[0]+badge[2])/2f;val y=(badge[1]+badge[3])/2f
      val before=opened
      tap(x,y);tap(badge[0]+1f,y);tap(badge[2]-1f,y)
      check(opened==before+3) { "padding inside $style time capsule must be clickable" }
      tap(badge[0]+.1f,badge[1]+.1f);check(opened==before+3) { "rounded transparent corner is not a time capsule" }
      event(0,x,y);event(3,x,y);event(1,x,y);check(opened==before+3)
      // Crossing a capsule edge without exceeding touch slop must not synthesize a tap.
      event(0,badge[0]-1f,y);event(1,badge[0]+1f,y);check(opened==before+3)
      event(0,badge[0]+1f,y);event(1,badge[0]-1f,y);check(opened==before+3)
      event(0,x,y);Handler.advance(500);event(2,x+20f,y);event(1,x+20f,y)
      check(opened==before+3&&dragged>0&&dragEnded>0)
     }
     check(view.contentDescription.toString().contains("点击时间胶囊返回面板"))
    }
    view.state=normal;view.onDraw(android.graphics.Canvas())
    val beforeOpen=opened;val beforeToggle=toggled;val beforeClose=closed;val beforeSeek=sought
    if(style==VoiceFloatingStyle.RECORD){tap(106f,64f);tap(108f,12f);tap(58f,28f);tap(30f,8f)}
    else {tap(29f,style.heightDp/2f);tap(style.widthDp-19f,if(style==VoiceFloatingStyle.STANDARD)19f else style.heightDp/2f)
     tap(if(style==VoiceFloatingStyle.BAR)150f else 110f,when(style){VoiceFloatingStyle.STANDARD->51f;VoiceFloatingStyle.CAPSULE->40f;else->style.heightDp/2f});tap(3f,3f)}
    check(opened==beforeOpen&&toggled==beforeToggle+1&&closed==beforeClose+1&&sought==beforeSeek+1)
    // A style change invalidates old time regions before the next draw.
    view.style=if(style==VoiceFloatingStyle.RECORD)VoiceFloatingStyle.BAR else VoiceFloatingStyle.RECORD
    tap(80f,125f);check(opened==beforeOpen)
   }
   println("PASS time-only return: all four styles at 0.5x/1x/2x, drawn rounded boundaries and padding, both bar times, record seek overlap, blank/corners/zero-duration/loading/failure/long labels, cancel/cross-edge/long-drag; play/close/seek preserved")

  // Actual Canvas transforms and frame scheduling, with a deterministic monotonic clock.
  val spinning=VoiceFloatingPlayerView(c).apply {
   style=VoiceFloatingStyle.RECORD;width=124;height=140
   recordArtwork=android.graphics.Bitmap(512,256)
  }
  fun rotation():Float {
   val canvas=android.graphics.Canvas();spinning.onDraw(canvas)
   val picture=canvas.pictureTurns.single().single()
   check(picture.x==58f&&picture.y==80f)
   check(canvas.armTurns.all{it.size==1&&it.single().x==104f&&it.single().y==32f})
   check(canvas.controlTurns.all{it.isEmpty()}) { "disc rotation leaked into arm/progress/time/close" }
   return picture.degrees
  }
  fun near(actual:Float,expected:Float){check(kotlin.math.abs(actual-expected)<.02f){"rotation=$actual expected=$expected"}}
  near(rotation(),0f);Handler.advance(1000);near(rotation(),0f)
  check(spinning.invalidatedFrames==0)
  spinning.state=spinning.state.copy(playing=true)
  near(rotation(),0f);val spinningFrames=spinning.invalidatedFrames
  Handler.advance(3000);near(rotation(),90f);check(spinning.invalidatedFrames>spinningFrames)
  // Tick/seek/speed metadata must not restart the rotation clock or change angular speed.
  Handler.advance(1000);spinning.state=spinning.state.copy(position=150000,speed=2f);near(rotation(),120f)
  Handler.advance(1000);spinning.state=spinning.state.copy(playing=false);near(rotation(),150f)
  Handler.advance(320);near(rotation(),150f);val stoppedFrames=spinning.invalidatedFrames
  Handler.advance(180000);near(rotation(),150f);check(spinning.invalidatedFrames==stoppedFrames)
  spinning.state=spinning.state.copy(playing=true);near(rotation(),150f)
  Handler.advance(1000);near(rotation(),180f)
  // Hide/show, ancestor visibility, window background and detach discard hidden elapsed time.
  Handler.advance(1000);spinning.visibility=View.INVISIBLE;spinning.onVisibilityChanged(spinning,View.INVISIBLE)
  val hiddenFrames=spinning.invalidatedFrames;Handler.advance(10000);near(rotation(),210f)
  check(spinning.invalidatedFrames==hiddenFrames)
  spinning.visibility=View.VISIBLE;spinning.onVisibilityChanged(spinning,View.VISIBLE);near(rotation(),210f)
  Handler.advance(1000);near(rotation(),240f)
  spinning.windowVisibility=View.INVISIBLE;spinning.onWindowVisibilityChanged(View.INVISIBLE)
  val backgroundFrames=spinning.invalidatedFrames;Handler.advance(10000);near(rotation(),240f)
  check(spinning.invalidatedFrames==backgroundFrames)
  spinning.windowVisibility=View.VISIBLE;spinning.onWindowVisibilityChanged(View.VISIBLE)
  Handler.advance(1000);near(rotation(),270f)
  spinning.isAttachedToWindow=false;spinning.onDetachedFromWindow()
  val detachedFrames=spinning.invalidatedFrames;Handler.advance(10000);near(rotation(),270f)
  check(spinning.invalidatedFrames==detachedFrames)
  spinning.isAttachedToWindow=true;spinning.onAttachedToWindow();near(rotation(),270f)
  Handler.advance(1000);near(rotation(),300f)
  val ancestor=android.view.ViewGroup(c);spinning.parent=ancestor
  ancestor.visibility=View.INVISIBLE;spinning.onVisibilityChanged(ancestor,View.INVISIBLE)
  val ancestorFrames=spinning.invalidatedFrames;Handler.advance(10000);near(rotation(),300f)
  check(spinning.invalidatedFrames==ancestorFrames)
  ancestor.visibility=View.VISIBLE;spinning.onVisibilityChanged(ancestor,View.VISIBLE);near(rotation(),300f)
  spinning.parent=null
  spinning.style=VoiceFloatingStyle.BAR
  val barFrames=spinning.invalidatedFrames;Handler.advance(10000)
  spinning.onDraw(android.graphics.Canvas());check(spinning.invalidatedFrames==barFrames)
  spinning.style=VoiceFloatingStyle.RECORD;near(rotation(),300f)
  Handler.advance(1000);near(rotation(),330f)
  Handler.advance(120000001000L);near(rotation(),0f) // huge gaps and full turns remain finite/bounded.
  spinning.state=spinning.state.copy(playing=false,completed=true);Handler.advance(1000)
  near(rotation(),0f);val completeFrames=spinning.invalidatedFrames
  Handler.advance(1000);near(rotation(),0f);check(spinning.invalidatedFrames==completeFrames)
  val staticPreview=VoiceFloatingPlayerView(c,true).apply {
   style=VoiceFloatingStyle.RECORD;width=124;height=140;state=state.copy(playing=true)
   recordArtwork=android.graphics.Bitmap()
  }
  val firstPreview=android.graphics.Canvas();staticPreview.onDraw(firstPreview)
  Handler.advance(1000);val laterPreview=android.graphics.Canvas();staticPreview.onDraw(laterPreview)
  check(firstPreview.pictureTurns==laterPreview.pictureTurns&&staticPreview.invalidatedFrames==0)
   println("PASS record rotation: clockwise 12s/revolution, pause angle exact, resume continuous, ticks/seek/speed independent, bounded long-time wrap, fixed arm/progress/time/close, hidden/ancestor/window/detach/non-record/preview frame gating")

   // GIF time is independent of audio/disc rotation, but never includes hidden time.
   for(preview in listOf(false,true)) {
    val movie=android.graphics.Movie(160,80,1000)
    val animated=VoiceFloatingPlayerView(c,preview).apply {
     style=VoiceFloatingStyle.RECORD;width=124;height=140;recordAnimation=movie
    }
    fun gifFrame(expected:Int) {
     val canvas=android.graphics.Canvas();animated.onDraw(canvas)
     check(canvas.movies==1&&canvas.clips==1&&canvas.movieTimes==listOf(expected)) { "GIF time ${canvas.movieTimes} expected $expected" }
     check(canvas.controlTurns.all{it.isEmpty()}) { "GIF transform leaked into controls" }
     check(canvas.movieTurns.single().size==1)
    }
    gifFrame(0);val frames=animated.invalidatedFrames;Handler.advance(80);gifFrame(80)
    check(animated.invalidatedFrames>frames) // Paused audio and settings preview still animate.
    animated.visibility=View.INVISIBLE;animated.onVisibilityChanged(animated,View.INVISIBLE)
    val hidden=animated.invalidatedFrames;Handler.advance(10017);gifFrame(80)
    check(animated.invalidatedFrames==hidden)
    animated.visibility=View.VISIBLE;animated.onVisibilityChanged(animated,View.VISIBLE);gifFrame(80)
    Handler.advance(40);gifFrame(120)
    animated.style=VoiceFloatingStyle.BAR;val bar=animated.invalidatedFrames
    Handler.advance(10017);animated.onDraw(android.graphics.Canvas());check(animated.invalidatedFrames==bar)
    animated.style=VoiceFloatingStyle.RECORD;gifFrame(120)
    Handler.advance(60);gifFrame(180)
    animated.isAttachedToWindow=false;animated.onDetachedFromWindow();val detached=animated.invalidatedFrames
    Handler.advance(10017);gifFrame(180);check(animated.invalidatedFrames==detached)
    animated.isAttachedToWindow=true;animated.onAttachedToWindow();gifFrame(180)
    Handler.advance(50);gifFrame(230)
    animated.windowVisibility=View.INVISIBLE;animated.onWindowVisibilityChanged(View.INVISIBLE)
    val background=animated.invalidatedFrames;Handler.advance(10017);gifFrame(230)
    check(animated.invalidatedFrames==background)
    animated.windowVisibility=View.VISIBLE;animated.onWindowVisibilityChanged(View.VISIBLE);gifFrame(230)
    animated.recordAnimation=null;val cleared=animated.invalidatedFrames
    Handler.advance(100);val canvas=android.graphics.Canvas();animated.onDraw(canvas)
    check(canvas.movies==0&&animated.invalidatedFrames==cleared)
   }
   println("PASS GIF live/player preview frames, independent paused-audio clock, circular clip, isolated controls, hidden/window/detached/style gating, clearing stops frame requests")

 // Cover/real track selection is exclusive, metadata follows selection, stale callbacks cannot revive it.
 var trackLeases=0
 val real=VoicePanelAudio("real.wav","real.silk",1700,format="SILK",retain={trackLeases++;AutoCloseable{trackLeases--}})
 val cover=VoicePanelAudio("cover.wav","cover.silk",4000,alternative=real,retain={trackLeases++;AutoCloseable{trackLeases--}})
 val dual=VoiceFloatingPlaybackSession(20,45000,"",0,{cover},{},{true})
 dual.start();finishPreparation(dual);val coverMedia=MediaPlayer.created.last();coverMedia.prepared()
 check(dual.snapshot.selectedIndex==0&&dual.snapshot.audio===cover&&trackLeases==1)
 dual.selectTrack(1);val realMedia=MediaPlayer.created.last();check(coverMedia.releases==1&&trackLeases==1)
 check(dual.snapshot.audio===real&&dual.snapshot.duration==1700)
 dual.seek(.5f);realMedia.prepared();check(realMedia.currentPosition==850&&dual.snapshot.playing)
 coverMedia.latePrepared();coverMedia.lateComplete();check(dual.snapshot.audio===real&&dual.snapshot.playing)
 dual.pause();dual.selectTrack(0);val pausedCover=MediaPlayer.created.last();pausedCover.prepared()
 check(!dual.snapshot.playing&&dual.snapshot.selectedIndex==0)
 dual.close();dual.togglePlayback(1);pausedCover.latePrepared();check(trackLeases==0&&pausedCover.starts==0)
 println("PASS shared dual track: cover default, unique selection/metadata, prepare-time seek, paused intent, stale callbacks, close blocks track replay")

 // ON may finish preparation after owner navigation; OFF remains silent and retires its pending owner.
 val prepareOwner=Activity(app);val destination=Activity(app)
 val lateRuntime=VoiceFloatingRuntime(prepareOwner,onTakeoverChanged={})
 val prepareEntered=java.util.concurrent.CountDownLatch(1);val prepareLeave=java.util.concurrent.CountDownLatch(1)
 check(lateRuntime.show(prepareOwner,70,0,"",0,{
  prepareEntered.countDown();prepareLeave.await(5,TimeUnit.SECONDS);VoicePanelAudio("ready-late","ready-late",2000)
 },{}){_,_,_->})
 val lateSession=playback(lateRuntime)!!;check(prepareEntered.await(5,TimeUnit.SECONDS))
 app.pause(prepareOwner);app.resume(destination);prepareLeave.countDown();finishPreparation(lateSession)
 val lateMedia=MediaPlayer.created.last();lateMedia.prepared()
 check(bubble(destination).state.playing&&playback(lateRuntime)===lateSession)
 lateRuntime.close();lateMedia.latePrepared();check(lateMedia.releases==1&&!lateSession.snapshot.playing)

 val retryOwner=Activity(app);val retryRuntime=VoiceFloatingRuntime(retryOwner,onTakeoverChanged={})
 check(retryRuntime.show(retryOwner,71,0,"",0,{null},{}){_,_,_->})
 val missing=playback(retryRuntime)!!;finishPreparation(missing);frame(retryOwner)
 check(!missing.snapshot.loading&&missing.snapshot.preparedAudio==null)
 val available=shown(retryRuntime,retryOwner,71)
 check(available!==missing&&missing.snapshot.closed&&available.snapshot.audio!=null)
 retryRuntime.close()
 println("PASS prepare navigation/retry: ON late decode survives owner transfer, close prevents late playback, missing-to-available same-message retry replaces only terminal failed preparation")

 // Close before asynchronous prepare completes: queued completion must never construct/start a late player.
 val entered=java.util.concurrent.CountDownLatch(1);val leave=java.util.concurrent.CountDownLatch(1)
 var cleanup=0
 val exited=java.util.concurrent.CountDownLatch(1)
 val delayed=VoiceFloatingPlaybackSession(10,0,"",0,{
  entered.countDown();while(true){try{leave.await();break}catch(_:InterruptedException){}}
  VoicePanelAudio("late.wav","late.silk",1000).also{exited.countDown()}
 },{cleanup++},{true})
 delayed.start();check(entered.await(5,TimeUnit.SECONDS));val prior=MediaPlayer.created.size
 delayed.close();leave.countDown();check(exited.await(5,TimeUnit.SECONDS));finishPreparation(delayed)
 check(delayed.snapshot.closed&&cleanup==1&&MediaPlayer.created.size==prior)
 delayed.close();check(cleanup==1)

 // A pending next-frame old panel/settings must not resurrect on account change, pause or replacement.
 val pending=VoiceFloatingRuntime(c,onTakeoverChanged={})
 check(pending.show(c,30,0,"",0,{VoicePanelAudio("x","x",1000)},{cleanup++}){_,_,_->})
 val pendingSession=playback(pending)!!;finishPreparation(pendingSession)
 app.pause(c);frame(c);check(VoiceForwardMiuixDialog.active==0)
 app.resume(c);check(bubble(c).state.preparedAudio!=null)
 bubble(c).onOpen();frame(c);VoicePreviewPanelDialog.settings!!();app.pause(c);frame(c)
 check(VoiceForwardMiuixDialog.active==0)
 app.resume(c);bubble(c).onOpen();frame(c)
 val callback=VoicePreviewPanelDialog.forwards!!
 pending.close();callback(VoicePanelAudio("source","source",1000))
 check(pendingSession.snapshot.closed&&app.callbacks.size==1)
 // Account change closes while floating or paused, not just when clicking the panel.
 val account=shown(runtime,c,40,onRelease={cleanup++})
 MediaPlayer.created.last().prepared();VoicePreviewPanelDialog.last!!.close()
 t.mma.hooks.api.core.WeChatApis.self.id="wxid_switched"
 Handler.advance(1000)
 check(account.snapshot.closed&&playback(runtime)==null&&c.window.decorView.children.isEmpty())
 runtime.close();check(app.callbacks.isEmpty()&&HchatStorage.prefs.listeners.isEmpty())
 t.mma.hooks.api.core.WeChatApis.self.id="wxid_fixture"
 // A captured callback remains bound after its session is retired for forwarding, until account epoch changes.
 var delivered=0;var cancelled=0
 val bound=VoiceFloatingRuntime(c,onTakeoverChanged={},onAccountRetired={cancelled++})
 check(bound.show(c,41,0,"",0,{VoicePanelAudio("source","source",1000)},{}){_,_,guard->if(guard())delivered++})
 finishPreparation(playback(bound)!!);frame(c)
 val captured=VoicePreviewPanelDialog.forwards!!
 playback(bound)!!.close()
 captured(VoicePanelAudio("source","source",1000));check(delivered==1)
 fun userInfo(value:String,id:String="2") {
  val values=android.content.ContentValues();values.put("id",id);values.put("value",value)
  t.mma.hooks.api.core.WeChatApis.changes.dispatch(t.mma.hooks.api.model.DatabaseChange("update","userinfo",null,values,"id=?",arrayOf(id),1,"update"))
 }
 userInfo("other-field","4");captured(VoicePanelAudio("source","source",1000));check(delivered==2)
 userInfo("wxid_fixture");captured(VoicePanelAudio("source","source",1000));check(delivered==3)
 userInfo("wxid_new_account");captured(VoicePanelAudio("source","source",1000));check(delivered==3&&cancelled>=1)
 var discardedOldAccount=0
 check(!bound.show(c,42,0,"",0,{error("stale account must never decode")},{discardedOldAccount++}){_,_,_->})
  check(discardedOldAccount==1&&playback(bound)==null)
  check(t.mma.hooks.api.core.WeChatApis.self.refreshes==1)
  // Same long-lived account API can recover only after its DB identity matches
  // the successful userinfo mutation. A stale cache can never reopen A's session.
  t.mma.hooks.api.core.WeChatApis.self.databaseId="wxid_fixture"
  check(!bound.show(c,42,0,"",0,{error("mismatched DB must not decode")},{discardedOldAccount++}){_,_,_->})
  check(discardedOldAccount==2&&playback(bound)==null)
  t.mma.hooks.api.core.WeChatApis.self.databaseId="wxid_new_account"
  check(bound.show(c,43,0,"",0,{VoicePanelAudio("new-account","new-account",1000)},{}){_,_,_->})
  finishPreparation(playback(bound)!!);frame(c)
  check(playback(bound)?.messageId==43L&&t.mma.hooks.api.core.WeChatApis.self.id=="wxid_new_account")
  bound.close()
  t.mma.hooks.api.core.WeChatApis.self.id="wxid_fixture";t.mma.hooks.api.core.WeChatApis.self.databaseId=""
  // A same-account userinfo write before the first click must not poison startup.
  val startup=VoiceFloatingRuntime(c,onTakeoverChanged={})
  t.mma.hooks.api.core.WeChatApis.dbReady=false
  startup.javaClass.getDeclaredMethod("ensureStarted").apply{isAccessible=true}.invoke(startup)
  check(t.mma.hooks.api.core.WeChatApis.changes.listeners.isEmpty())
  t.mma.hooks.api.core.WeChatApis.dbReady=true
  startup.javaClass.getDeclaredMethod("ensureStarted").apply{isAccessible=true}.invoke(startup)
  check(t.mma.hooks.api.core.WeChatApis.changes.listeners.size==1)
   userInfo("wxid_fixture")
   check(startup.show(c,44,0,"",0,{VoicePanelAudio("startup","startup",1000)},{}){_,_,_->})
   val beforeLogout=playback(startup)!!
   t.mma.hooks.api.core.WeChatApis.changes.dispatch(t.mma.hooks.api.model.DatabaseChange("delete","userinfo",null,null,"id=?",arrayOf("2"),1,"delete"))
   check(beforeLogout.snapshot.closed&&playback(startup)==null)
   check(!startup.show(c,45,0,"",0,{error("logged-out cache must never decode")},{}){_,_,_->})
   userInfo("wxid_fixture")
   t.mma.hooks.api.core.WeChatApis.self.databaseId="wxid_fixture"
   check(startup.show(c,46,0,"",0,{VoicePanelAudio("relogin","relogin",1000)},{}){_,_,_->})
   check(playback(startup)?.messageId==46L)
   startup.close()
   println("PASS account takeover recovers on same API with confirmed DB identity; stale/empty/mismatched identities rejected; logout/relogin same account; late database subscription retries without duplicate lifecycle/listeners; same-account first write is inert")
  bound.close();check(t.mma.hooks.api.core.WeChatApis.changes.listeners.isEmpty())

 // Failed host mounting / deferred UI creation retires the session, never leaves an inaudible or uncontrollable owner.
 for(fault in listOf("addView","panel","settings")) {
  val activity=Activity(app);val broken=VoiceFloatingRuntime(activity,onTakeoverChanged={})
  check(broken.show(activity,50,0,"",0,{VoicePanelAudio("x","x",1000)},{}){_,_,_->})
  val owned=playback(broken)!!;finishPreparation(owned)
  if(fault=="panel")VoicePreviewPanelDialog.failShow=true
  frame(activity)
  if(fault=="addView"){activity.window.decorView.failAdd=true;VoicePreviewPanelDialog.last!!.close()}
  if(fault=="settings"){VoiceFloatingSettingsDialog.failShow=true;VoicePreviewPanelDialog.settings!!();frame(activity)}
  check(owned.snapshot.closed&&playback(broken)==null&&activity.window.decorView.children.isEmpty())
  VoicePreviewPanelDialog.failShow=false;VoiceFloatingSettingsDialog.failShow=false;broken.close()
 }
 println("PASS async/lifecycle: close-before-prepare, queued stale callbacks, paused pending frames, account switch, idempotent release, lifecycle/preference listener cleanup")

 // Production geometry handles invalid stored fractions, rotation and zero travel deterministically.
 val bounds=VoiceFloatingGeometry.Bounds(8,32,392,772)
 check(VoiceFloatingGeometry.position(bounds,282,82,Float.NaN,Float.POSITIVE_INFINITY)==VoiceFloatingGeometry.Position(110,361))
 check(VoiceFloatingGeometry.fractions(bounds,282,82,-10000f,10000f)==(0f to 1f))
 check(VoiceFloatingGeometry.position(bounds,999,999,1f,1f)==VoiceFloatingGeometry.Position(8,32))
 println("PASS production geometry: invalid/finite fraction normalization, edge clamp and zero travel")
}
'''


def handoff_fixture():
    source = (MAIN / 'ui/miuix/VoicePreviewPanelDialog.kt').read_text(encoding='utf-8')
    start = source.index('        fun forwardShared() {')
    end = source.index('        fun exportShared(kind: String)', start)
    production = textwrap.dedent(source[start:end]).rstrip()
    return '''package t.mma.hooks.items.voicepreview
import android.app.Activity
import android.app.Application
import android.os.Handler
import t.mma.ui.miuix.VoicePanelAudio
import t.mma.utils.HLog
import java.util.concurrent.atomic.AtomicBoolean
class ForwardHandoffFixture(val activity:Activity,val session:VoiceFloatingPlaybackSession,
                           val onForward:((VoicePanelAudio)->Unit)?) {
 val state get()=session.snapshot
 var busy=false;var closes=0
 fun close(){closes++}
PRODUCTION
}
fun runForwardHandoffTests() {
 for(destroy in listOf(false,true)) {
  val app=Application();val activity=Activity(app);var leases=0;var delivered=0
  val audio=VoicePanelAudio("source.wav","source.silk",3000,retain={leases++;AutoCloseable{leases--}})
  val playback=VoiceFloatingPlaybackSession(1,3000,"",0,{audio},{},{true})
  playback.start()
  (playback.javaClass.getDeclaredField("work").apply{isAccessible=true}.get(playback) as java.util.concurrent.Future<*>).get()
  Handler.drain()
  val fixture=ForwardHandoffFixture(activity,playback){check(leases==1);check(it===audio);delivered++}
  fixture.forwardShared()
  check(fixture.closes==1&&playback.snapshot.closed&&leases==1&&delivered==0)
  if(destroy){app.destroy(activity);check(leases==0)}
  activity.window.decorView.frame()
  check(delivered==if(destroy)0 else 1)
  check(leases==0&&app.callbacks.isEmpty())
  activity.window.decorView.frame();check(leases==0)
 }
 println("PASS verbatim floating forward handoff: acquire-before-close, exact audio survives session cleanup, next-frame callback, owner destroy before frame releases once, stale frame inert")
}
'''.replace('PRODUCTION', production)


def main():
    with tempfile.TemporaryDirectory(prefix='.voice-floating-', dir=ROOT) as directory:
        target = Path(directory)
        view = (MAIN / 'hooks/items/voicepreview/VoiceFloatingPlayerView.kt').read_text(encoding='utf-8')
        allocating_view = view.replace('class VoiceFloatingPlayerView(', 'class AllocatingVoiceFloatingPlayerView(')
        allocating_view = allocating_view.replace('    private val timeMetrics = Paint.FontMetrics()\n', '')
        allocating_view = allocating_view.replace('        paint.getFontMetrics(timeMetrics)', '        val timeMetrics = paint.fontMetrics')
        allocating_view = allocating_view[allocating_view.index('package '):]
        # Keep the enum shared so every unchanged production branch executes.
        enum_start = allocating_view.index('enum class VoiceFloatingStyle(')
        enum_end = allocating_view.index('/** The preview', enum_start)
        allocating_view = allocating_view[:enum_start] + allocating_view[enum_end:]
        for name, content in {**STUBS, 'Test.kt': TEST, 'ProductionHandoff.kt': handoff_fixture(), 'AllocatingView.kt': allocating_view}.items():
            (target / name).write_text(content, encoding='utf-8')
        sources = [*target.glob('*.kt'), MAIN / 'hooks/api/model/DatabaseChange.kt', *[MAIN / 'hooks/items/voicepreview' / name for name in (
            'VoicePreviewSettings.kt', 'VoiceFloatingPlaybackSession.kt', 'VoiceFloatingRuntime.kt',
            'VoiceFloatingGeometry.kt', 'VoiceFloatingPlayerView.kt', 'VoicePanelActivityIdentity.kt')]]
        subprocess.run([JAVA, '-Xmx384m', '-cp', str(LIB / '*'),
                        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                        '-classpath', str(STDLIB), '-d', str(target / 'classes'), *map(str, sources)],
                       check=True, timeout=90)
        subprocess.run([JAVA, '-cp', os.pathsep.join([str(target / 'classes'), str(STDLIB)]),
                        't.mma.hooks.items.voicepreview.TestKt'], check=True, timeout=30)
    print('PASS whole production voice floating owner/player/view/geometry regressions; temporary files cleaned')


if __name__ == '__main__':
    main()
