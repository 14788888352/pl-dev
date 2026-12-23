"""Run both entrances of the real QuoteAiTaskPanel with deterministic Android UI doubles.

test_quote_ai_panel.py separately typechecks this same production file against Android 36.
No Gradle, network, screenshot, device or WeChat process required.
"""
from __future__ import annotations

import os
from pathlib import Path
import runpy
import subprocess
import tempfile


PANEL = runpy.run_path(str(Path(__file__).with_name("test_quote_ai_panel.py")))
BASE, REPO = PANEL["BASE"], PANEL["REPO"]
STUBS = {
    "R.kt": '''package android
object R {
 object style {const val Theme_Material_Light_Dialog_NoActionBar=1}
 object attr {const val progressBarStyleSmall=2};object color {const val transparent=0}
}
''',
    "Resources.kt": '''package android.content.res
class Resources {val configuration=Configuration();val displayMetrics=Metrics()}
class Configuration {var uiMode=0;companion object {const val UI_MODE_NIGHT_MASK=48;const val UI_MODE_NIGHT_YES=32}}
class Metrics {val density=1f;val widthPixels=1080;val heightPixels=1920}
object ColorStateList {fun valueOf(color:Int)=color}
''',
    "Os.kt": '''package android.os
class Bundle
object Build {object VERSION {const val SDK_INT=36}}
object Looper {
 private val main=Thread.currentThread()
 fun myLooper()=Thread.currentThread();fun getMainLooper()=main
}
''',
    "Graphics.kt": '''package android.graphics
object Color {const val WHITE=-1};object Typeface {const val BOLD=1}
class Rect {fun width()=1080;fun height()=1920;fun setEmpty(){}}
class Bitmap {var isRecycled=false;fun recycle(){isRecycled=true}}
class Canvas
''',
    "Drawable.kt": '''package android.graphics.drawable
class GradientDrawable {var cornerRadius=0f;var fill=0;fun setColor(color:Int){fill=color};fun setStroke(dp:Int,color:Int){}}
''',
    "Text.kt": '''package android.text
interface Editable:CharSequence
interface TextWatcher {
 fun beforeTextChanged(text:CharSequence?,start:Int,count:Int,after:Int)
 fun onTextChanged(text:CharSequence?,start:Int,before:Int,count:Int)
 fun afterTextChanged(text:Editable?)
}
object InputType {const val TYPE_CLASS_TEXT=1;const val TYPE_TEXT_FLAG_MULTI_LINE=2;const val TYPE_TEXT_FLAG_CAP_SENTENCES=4}
object TextUtils {enum class TruncateAt {END}}
''',
    "Keyboard.kt": '''package android.view.inputmethod
class InputMethodManager {
 fun hideSoftInputFromWindow(token:Any?,flags:Int){};fun showSoftInput(view:Any,flags:Int){}
 companion object {const val SHOW_IMPLICIT=1}
}
''',
    "Activity.kt": '''package android.app
import android.os.*
import android.view.*
import java.util.concurrent.ConcurrentLinkedQueue
class Application {
 interface ActivityLifecycleCallbacks {
  fun onActivityCreated(activity:Activity,state:Bundle?);fun onActivityStarted(activity:Activity)
  fun onActivityResumed(activity:Activity);fun onActivityPaused(activity:Activity);fun onActivityStopped(activity:Activity)
  fun onActivitySaveInstanceState(activity:Activity,outState:Bundle);fun onActivityDestroyed(activity:Activity)
 }
 val listeners=mutableSetOf<ActivityLifecycleCallbacks>()
 fun registerActivityLifecycleCallbacks(c:ActivityLifecycleCallbacks){listeners.add(c)}
 fun unregisterActivityLifecycleCallbacks(c:ActivityLifecycleCallbacks){check(listeners.remove(c))}
}
class Activity {
 val application=Application();val applicationContext=application;val resources=android.content.res.Resources()
 val window=Window(this);var isFinishing=false;var isDestroyed=false;var last:Dialog?=null;var failShow=false
 val queue=ConcurrentLinkedQueue<Runnable>()
 fun runOnUiThread(r:Runnable){if(Looper.myLooper()===Looper.getMainLooper())r.run() else queue.add(r)}
 fun drain(){while(true)(queue.poll()?:return).run()}
 fun destroy(){isDestroyed=true;application.listeners.toList().forEach{it.onActivityDestroyed(this)}}
 fun getSystemService(name:String):Any?=null
 companion object {const val INPUT_METHOD_SERVICE="ime"}
}
class Dialog(val owner:Activity,theme:Int) {
 val window=Window(owner);var isShowing=false;lateinit var content:View;var outside=false
 private var listener:(()->Unit)?=null
 fun requestWindowFeature(id:Int){};fun setOwnerActivity(host:Activity){check(host===owner)}
 fun setCanceledOnTouchOutside(enabled:Boolean){outside=enabled};fun setOnDismissListener(callback:()->Unit){listener=callback}
 fun setContentView(view:View){content=view}
 fun show(){check(!owner.failShow);check(Looper.myLooper()===Looper.getMainLooper());owner.last=this;isShowing=true}
 fun dismiss(){
  check(Looper.myLooper()===Looper.getMainLooper());if(!isShowing)return
  isShowing=false;listener?.let{action->owner.queue.add{action()}}
 }
}
''',
    "View.kt": '''package android.view
import android.app.Activity
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
class ViewTreeObserver {
 fun interface OnGlobalLayoutListener {fun onGlobalLayout()}
 val isAlive=true;val observers=mutableSetOf<OnGlobalLayoutListener>()
 fun addOnGlobalLayoutListener(v:OnGlobalLayoutListener){observers.add(v)}
 fun removeOnGlobalLayoutListener(v:OnGlobalLayoutListener){observers.remove(v)}
}
open class View(val host:Activity) {
 var isAttachedToWindow=true;var windowToken:Any?=Any();val viewTreeObserver=ViewTreeObserver()
 var isFocusableInTouchMode=false;var isSelected=false;var isClickable=false;var isFocusable=false;var isEnabled=true
 var accessibilityLiveRegion=0;var importantForAccessibility=0;var textAlignment=0;var visibility=VISIBLE;var alpha=1f
 var background:GradientDrawable?=null;var contentDescription:CharSequence?=null;val rootWindowInsets:WindowInsets?=null
 var parent:View?=null;val measuredHeight=0;val height=0;var focused=false;var listener:((View)->Unit)?=null
 var windowVisibility=VISIBLE;var windowFocused=true
 val isShown:Boolean get()=visibility==VISIBLE&&isAttachedToWindow&&windowVisibility==VISIBLE
 fun hasWindowFocus()=windowFocused
 open fun dispatchDraw(canvas:android.graphics.Canvas){}
 open fun onWindowFocusChanged(focused:Boolean){windowFocused=focused}
 open fun onWindowVisibilityChanged(value:Int){windowVisibility=value}
 open fun onDetachedFromWindow(){isAttachedToWindow=false}
 fun setOnClickListener(action:((View)->Unit)?){listener=action};fun tap(){listener?.invoke(this)}
 fun setPadding(a:Int,b:Int,c:Int,d:Int){};fun requestFocus():Boolean {focused=true;return true};fun hasFocus()=focused
 fun setOnTouchListener(action:(View,MotionEvent)->Boolean){};fun requestDisallowInterceptTouchEvent(value:Boolean){}
 fun setOnApplyWindowInsetsListener(action:((View,WindowInsets)->WindowInsets)?){ }
 fun post(action:Runnable){host.queue.add(action)};fun getWindowVisibleDisplayFrame(frame:Rect){}
 fun requestLayout(){};fun forceLayout(){};fun canScrollVertically(d:Int)=false;open fun onMeasure(w:Int,h:Int){}
 object MeasureSpec {const val AT_MOST=1;const val UNSPECIFIED=0;fun getMode(s:Int)=s;fun getSize(s:Int)=s;fun makeMeasureSpec(s:Int,m:Int)=s}
 companion object {const val VISIBLE=0;const val INVISIBLE=4;const val GONE=8;const val IMPORTANT_FOR_ACCESSIBILITY_NO=2
  const val TEXT_ALIGNMENT_CENTER=4;const val ACCESSIBILITY_LIVE_REGION_POLITE=1}
}
open class ViewGroup(host:Activity):View(host) {
 val children=mutableListOf<View>();fun addView(v:View,p:LayoutParams){check(v.parent==null);v.parent=this;children+=v}
 open class LayoutParams(w:Int,h:Int){companion object {const val WRAP_CONTENT=-2}}
}
class MotionEvent {val y=0f;val actionMasked=0;companion object {const val ACTION_UP=1;const val ACTION_CANCEL=3}}
object Gravity {const val CENTER=17;const val CENTER_VERTICAL=16;const val START=3;const val TOP=48}
class Window(owner:Activity) {
 val decorView=View(owner);val windowManager=WindowManager();var keyboard=0;var width=0
 fun setLayout(w:Int,h:Int){width=w};fun setBackgroundDrawableResource(id:Int){};fun setSoftInputMode(mode:Int){keyboard=mode}
 fun addFlags(flags:Int){};fun setDimAmount(v:Float){};fun setWindowAnimations(id:Int){};fun setGravity(v:Int){}
 companion object {const val FEATURE_NO_TITLE=1}
}
class WindowManager {
 val currentWindowMetrics=WindowMetrics()
 object LayoutParams {const val SOFT_INPUT_ADJUST_RESIZE=16;const val SOFT_INPUT_STATE_ALWAYS_HIDDEN=3
  const val SOFT_INPUT_STATE_ALWAYS_VISIBLE=5;const val FLAG_DIM_BEHIND=2}
}
class WindowMetrics {val bounds=Rect();val windowInsets=WindowInsets()}
class WindowInsets {val left=0;val top=0;val right=0;val bottom=0;fun getInsets(flags:Int)=this
 object Type {fun systemBars()=1;fun displayCutout()=2;fun ime()=4}}
''',
    "Widgets.kt": '''package android.widget
import android.app.Activity
import android.view.*
import android.text.*
open class LinearLayout(host:Activity):ViewGroup(host){
 var orientation=HORIZONTAL;var gravity=0
 class LayoutParams(w:Int,h:Int,weight:Float=0f):ViewGroup.LayoutParams(w,h){var topMargin=0;var marginEnd=0;var marginStart=0;var leftMargin=0}
 companion object {const val HORIZONTAL=0;const val VERTICAL=1}
}
open class ScrollView(host:Activity):ViewGroup(host){var isFillViewport=false;var isVerticalScrollBarEnabled=false;var clipToPadding=true}
class ProgressBar(host:Activity,attrs:Any?,style:Int):View(host){var isIndeterminate=false;var indeterminateTintList=0}
open class TextView(host:Activity):View(host){
 var text:CharSequence="";var hint:CharSequence?=null;var textSize=0f;var minHeight=0;var maxLines=0
 var ellipsize:TextUtils.TruncateAt?=null;val typeface=0;var gravity=0
 fun setTextColor(c:Int){};fun setTypeface(t:Int,style:Int){};fun setTextIsSelectable(b:Boolean){}
 fun setHorizontallyScrolling(b:Boolean){};fun setLineSpacing(extra:Float,mult:Float){}
}
class EditText(host:Activity):TextView(host){
 private val watchers=mutableListOf<TextWatcher>();var minLines=0;var inputType=0;var isVerticalScrollBarEnabled=false
 fun addTextChangedListener(w:TextWatcher){watchers.add(w)};fun setHintTextColor(c:Int){};fun setSelection(i:Int){}
 fun setText(value:String){text=value;watchers.forEach{it.onTextChanged(value,0,0,value.length)}}
}
''',
    "Review.kt": '''package t.mma.hooks.items.quoteai
import android.app.Activity
import android.graphics.Bitmap
import java.io.File
object ReviewResources {var created=0;var released=0}
class QuoteAiCompareView(activity:Activity):android.view.View(activity){
 init {ReviewResources.created++};val hasResult=false
 fun setOriginal(bitmap:Bitmap?){};fun setResult(bitmap:Bitmap?){};fun setTaskState(busy:Boolean,ready:Boolean,msg:String){}
 fun setPreviewHeightLimit(v:Int,relayout:Boolean){};fun release(){ReviewResources.released++}
}
class QuoteAiAlbum(app:Any,callback:()->Unit){
 init {ReviewResources.created++};val saving=false;fun isSaved(file:File?)=false;fun save(file:File){}
 fun close(){ReviewResources.released++}
}
class QuoteAiPanelBitmaps(callback:(Boolean,Bitmap?)->Unit){
 init {ReviewResources.created++};fun load(r:Long,original:File?,selected:File?){};fun close(){ReviewResources.released++}
}
''',
}

SCENARIOS = r'''package t.mma.hooks.items.quoteai
import android.app.*
import android.view.*
import android.widget.*
import java.lang.ref.WeakReference
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import t.mma.hooks.items.quoteai.QuoteAiTaskPanel.Mode

private class Draft(val image:Boolean=false,val emoji:Boolean=false,val host:Activity=Activity()) {
 val source=when {emoji->"[表情]";image->"[图片]";else->"消息预览，仅作上下文"}
 val results=mutableListOf<Pair<String,Mode>>()
 val handle=checkNotNull(QuoteAiTaskPanel.prompt(host,source,image,emoji){text,mode->
  check(!host.last!!.isShowing && host.application.listeners.isEmpty())
  results+=text to mode
 })
 val dialog=checkNotNull(host.last)
 val body=(dialog.content as ScrollView).children.single() as LinearLayout
 val choices=(body.children[2] as LinearLayout).children.map{it as TextView}
 val input=body.children[3] as EditText
 val actions=(body.children[4] as LinearLayout).children.map{it as TextView}
 val submit=actions.last()
 val late=checkNotNull(submit.listener)
 // Only a weak target may be retained when the runtime keeps a handle indefinitely.
 val target=handle.javaClass.declaredFields.filterNot{Modifier.isStatic(it.modifiers)}.single().let {
  it.isAccessible=true;it.get(handle) as AtomicReference<*>
 }
 init {
  check(target.get() is WeakReference<*> && dialog.isShowing && dialog.outside && dialog.window.keyboard==21)
  check(dialog.window.width==520 && body.children.size==5 && body.background!!.cornerRadius==28f)
  check((body.children[0] as TextView).text=="问豆包" && (body.children[1] as TextView).text==source)
   val expected=if(image||emoji)listOf("识图","改图","生图") else listOf("提问","生图")
  check(choices.map{it.text}==expected && choices.single{it.isSelected}===choices.first())
  check(actions.map{it.text}==listOf("取消","开始") && input.focused && input.text.isEmpty() && !submit.isEnabled)
  check(results.isEmpty() && host.application.listeners.size==1 && ReviewResources.created==0)
 }
 fun closed(){
  host.drain();late(submit);handle.close();host.drain()
  check(!dialog.isShowing && host.application.listeners.isEmpty() && dialog.content.viewTreeObserver.observers.isEmpty())
  check(submit.listener==null && target.get()==null && ReviewResources.created==0)
 }
}
fun main(){
 for((image,emoji) in listOf(false to false,true to false,false to true,true to true)){
  val modes=if(image||emoji)Mode.entries else listOf(Mode.CHAT,Mode.GENERATE)
  for((index,expected) in modes.withIndex())with(Draft(image,emoji)){
   input.setText(" \n\t　");submit.tap();check(!submit.isEnabled && dialog.isShowing && results.isEmpty())
   input.setText("  第一行\n第二行  ");check(submit.isEnabled && results.isEmpty())
   if(index>0)choices[index].tap()
   check(choices.single{it.isSelected}===choices[index] && input.contentDescription==input.hint)
    if(expected==Mode.GENERATE)check(input.hint=="只按描述生成新图")
    if(expected==Mode.CHAT&&emoji)check(input.hint=="想了解这个表情的什么？")
   check(results.isEmpty());submit.tap();late(submit);closed();check(results==listOf("第一行\n第二行" to expected))
  }
 }
 for(exit in listOf("cancel","outside","finish","destroy","detach","token","close","worker"))with(Draft()){
  input.setText("pending")
  when(exit){
   "cancel"->actions.first().tap();"outside"->dialog.dismiss();"finish"->host.isFinishing=true
   "destroy"->host.destroy();"detach"->host.window.decorView.isAttachedToWindow=false;"token"->host.window.decorView.windowToken=null
   "close"->handle.close();"worker"->{thread{handle.close()}.join();check(dialog.isShowing && target.get()==null)}
  }
  late(submit);closed();check(results.isEmpty()){exit}
 }
 with(Draft()){
  input.setText("resume");val life=host.application.listeners.single()
  life.onActivityDestroyed(Activity());life.onActivityStopped(host);submit.tap();check(dialog.isShowing && results.isEmpty())
  life.onActivityStarted(host);submit.tap();closed();check(results.single()=="resume" to Mode.CHAT)
 }
 val unavailable=Activity();unavailable.failShow=true
 check(QuoteAiTaskPanel.prompt(unavailable,"",false,false){_,_->error("unexpected")}==null)
 check(unavailable.application.listeners.isEmpty());unavailable.failShow=false
 val offMain=AtomicReference<AutoCloseable?>()
 thread{offMain.set(QuoteAiTaskPanel.prompt(unavailable,"",false,false){_,_->error("unexpected")})}.join()
 check(offMain.get()==null && unavailable.last==null)
 // The very same surface still edits review text, sends only on tap, and releases result resources.
  val owner=Activity();var sent="";var cancelled=0;val visibility=mutableListOf<Boolean>()
  val panel=checkNotNull(QuoteAiTaskPanel.show(owner,QuoteAiTaskSnapshot("r",description="问题",phase=QuoteAiTaskPhase.WORKING,resultText="第一段"),
  object:QuoteAiTaskPanel.Actions{
    override fun cancel(){cancelled++};override fun send(text:String,imageIndex:Int){sent=text};override fun generate(prompt:String){error("unexpected")}
    override fun presentationChanged(visible:Boolean){visibility+=visible}
  }))
 val dialog=checkNotNull(owner.last);check(dialog.window.keyboard==19)
  val body=(dialog.content as ScrollView).children.single() as LinearLayout
  check(visibility.isEmpty()){"show alone never acknowledges presentation"}
  body.onWindowFocusChanged(false);body.dispatchDraw(android.graphics.Canvas());owner.drain()
  check(visibility.isEmpty()){"draw without focus never acknowledges presentation"}
  body.onWindowFocusChanged(true);check(visibility==listOf(true))
  body.dispatchDraw(android.graphics.Canvas());owner.drain();check(visibility==listOf(true))
  val lifecycle=owner.application.listeners.single()
  lifecycle.onActivityPaused(owner);check(visibility==listOf(true,false))
  lifecycle.onActivityResumed(Activity());check(visibility==listOf(true,false))
  lifecycle.onActivityResumed(owner);check(visibility==listOf(true,false,true))
  lifecycle.onActivityStopped(owner);check(visibility.last()==false)
  lifecycle.onActivityStarted(owner);check(visibility.last()==true)
  body.onWindowVisibilityChanged(View.INVISIBLE);check(visibility.last()==false)
  body.onWindowVisibilityChanged(View.VISIBLE);owner.drain();check(visibility.last()==false)
  body.dispatchDraw(android.graphics.Canvas());owner.drain();check(visibility.last()==true)
 check((body.children.first() as TextView).text=="引用问 AI")
  val editor=body.children.filterIsInstance<EditText>().single()
  val send=(body.children.last() as LinearLayout).children.last() as TextView
  check(editor.text=="第一段" && !editor.isEnabled && send.visibility==View.GONE && !send.isEnabled)
  panel.render(QuoteAiTaskSnapshot("r",description="问题",phase=QuoteAiTaskPhase.WORKING,resultText="替换后的完整正文"))
  check(editor.text=="替换后的完整正文" && !editor.isEnabled && sent.isEmpty())
  panel.render(QuoteAiTaskSnapshot("r",description="问题",phase=QuoteAiTaskPhase.WORKING,resultText=""))
  check(editor.text.isEmpty() && editor.visibility==View.GONE && !send.isEnabled)
  panel.render(QuoteAiTaskSnapshot("r",description="问题",phase=QuoteAiTaskPhase.READY,resultText="答案"))
  check(editor.text=="答案" && editor.isEnabled);editor.setText("编辑后的答案")
 check(send.text=="发送" && send.isEnabled && sent.isEmpty());send.tap();check(sent=="编辑后的答案")
  panel.close();owner.drain();check(ReviewResources.created==3 && ReviewResources.released==3 && owner.application.listeners.isEmpty())
  check(visibility.last()==false)
  val retired=visibility.toList();body.onWindowFocusChanged(true);body.dispatchDraw(android.graphics.Canvas());owner.drain()
  lifecycle.onActivityResumed(owner);check(visibility==retired){"closed surface never becomes visible again"}
  println("PASS real QuoteAiTaskPanel: 9 prompt mode paths; 8 dismissal paths; blank, trim, stale clicks, lifecycle, cross-thread revocation, weak handle, no eager result resources, review edit/send")
  println("PASS real QuoteAiTaskPanel presentation: show/draw/focus/resume/stop/window-hide/re-draw/close/late-event gates")
  println("PASS real QuoteAiTaskPanel streaming: full-body replacement, read-only WORKING editor, hidden/disabled pre-final send, READY edit admission")
}
'''


def main() -> None:
    sources = [BASE / name for name in ("QuoteAiTaskPanel.kt", "QuoteAiPanelLogic.kt", "QuoteAiTaskState.kt")]
    java, lib, std = PANEL["compiler_tools"]()
    fixtures = STUBS | {"Main.kt": SCENARIOS, "Result.kt": PANEL["RESULT"], "Log.kt": PANEL["LOG"]}
    with tempfile.TemporaryDirectory(prefix="qprompt-", dir=os.environ.get("HCHAT_TEST_TMP", REPO.parent)) as root:
        output = PANEL["compile_kotlin"](java, lib, std, Path(root) / "prompt", sources, fixtures)
        subprocess.run([java, "-Dfile.encoding=UTF-8", "-cp", os.pathsep.join(map(str, [output, std])),
                        "t.mma.hooks.items.quoteai.MainKt"], check=True, timeout=25)


if __name__ == "__main__":
    main()
