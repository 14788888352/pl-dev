"""Run real production Host/Drawer/Gesture with deterministic Android boundary fixtures."""
from pathlib import Path
import os
import subprocess
import tempfile

from test_home_side_panel_sdk import ROOT, PANEL, toolchain

STUBS = {
    'Content.kt': '''package android.content
open class Context { val resources=android.content.res.Resources() }
class Intent(val value:String="")
''',
    'Resources.kt': '''package android.content.res
class Resources {val displayMetrics=Metrics()}
class Metrics {var density=1f;var widthPixels=1000}
''',
    'Activity.kt': '''package android.app
open class Activity:android.content.Context(){var isFinishing=false;var isDestroyed=false}
''',
    'Graphics.kt': '''package android.graphics
object Color {const val BLACK=0xff000000.toInt()}
class Outline {fun setRoundRect(left:Int,top:Int,right:Int,bottom:Int,radius:Float){}}
''',
    'View.kt': '''package android.view
import android.content.Context
open class View(val context:Context) {
 var parent:ViewGroup?=null
 var layoutParams:ViewGroup.LayoutParams=ViewGroup.LayoutParams(-1,-1)
 var width=1000;var height=800
 var pivotX=0f;var pivotY=0f;var scaleX=1f;var scaleY=1f
 var translationX=0f;var translationY=0f;var alpha=1f
 var isClickable=false;var visibility=VISIBLE
 var outlineProvider:ViewOutlineProvider?=null;var clipToOutline=false
 val resources get()=context.resources
 val listeners=mutableSetOf<OnLayoutChangeListener>()
 var click:(()->Unit)?=null
 fun setOnClickListener(listener:(View)->Unit){click={listener(this)}}
 fun setBackgroundColor(color:Int){}
 fun invalidateOutline(){}
 fun bringToFront(){parent?.let{it.children.remove(this);it.children+=this}}
 fun addOnLayoutChangeListener(listener:OnLayoutChangeListener){listeners+=listener}
 fun removeOnLayoutChangeListener(listener:OnLayoutChangeListener){listeners-=listener}
 fun getLocationOnScreen(location:IntArray){location[0]=0;location[1]=0}
 fun postOnAnimation(action:()->Unit){frames+=action}
 fun interface OnLayoutChangeListener {fun onLayoutChange(view:View,l:Int,t:Int,r:Int,b:Int,ol:Int,ot:Int,or:Int,ob:Int)}
 companion object {
  const val VISIBLE=0;const val GONE=8
  val frames=mutableListOf<()->Unit>()
  fun frame(){frames.toList().also{frames.clear()}.forEach{it()}}
 }
}
open class ViewGroup(context:Context):View(context) {
 open class LayoutParams(var width:Int,var height:Int)
 val children=mutableListOf<View>()
 val childCount get()=children.size
 var clipChildren=true;var clipToPadding=true
 fun getChildAt(index:Int)=children[index]
 fun addView(view:View,params:LayoutParams){addView(view,children.size,params)}
 fun addView(view:View,index:Int,params:LayoutParams){check(view.parent==null);view.parent=this;view.layoutParams=params;children.add(index,view)}
 fun removeView(view:View){children.remove(view);if(view.parent===this)view.parent=null}
 fun removeViewAt(index:Int){removeView(children[index])}
 fun removeAllViews(){children.toList().forEach(::removeView)}
 fun indexOfChild(view:View)=children.indexOf(view)
 open fun requestDisallowInterceptTouchEvent(disallowIntercept:Boolean){parent?.requestDisallowInterceptTouchEvent(disallowIntercept)}
 open fun onInterceptTouchEvent(event:MotionEvent)=false
 open fun onTouchEvent(event:MotionEvent)=false
}
abstract class ViewOutlineProvider {abstract fun getOutline(view:View,result:android.graphics.Outline)}
class MotionEvent(val actionMasked:Int,val x:Float,val y:Float,val eventTime:Long) {
 companion object {const val ACTION_DOWN=0;const val ACTION_UP=1;const val ACTION_MOVE=2;const val ACTION_CANCEL=3}
}
''',
    'Frame.kt': '''package android.widget
open class FrameLayout(context:android.content.Context):android.view.ViewGroup(context) {
 class LayoutParams(width:Int,height:Int):android.view.ViewGroup.LayoutParams(width,height)
}
''',
    'Animation.kt': '''package android.animation
open class Animator
open class AnimatorListenerAdapter {
 open fun onAnimationCancel(animation:Animator){}
 open fun onAnimationEnd(animation:Animator){}
}
class ValueAnimator(private val from:Float,private val to:Float):Animator() {
 var duration=0L;var interpolator:Any?=null;var animatedValue:Any=from
 val updates=mutableListOf<(ValueAnimator)->Unit>();val listeners=mutableListOf<AnimatorListenerAdapter>()
 fun addUpdateListener(listener:(ValueAnimator)->Unit){updates+=listener}
 fun addListener(listener:AnimatorListenerAdapter){listeners+=listener}
 fun start(){running+=this}
 fun cancel(){running.remove(this);listeners.forEach{it.onAnimationCancel(this)};listeners.forEach{it.onAnimationEnd(this)}}
 fun tick(fraction:Float){animatedValue=from+(to-from)*fraction;updates.forEach{it(this)}}
 fun end(){tick(1f);running.remove(this);listeners.forEach{it.onAnimationEnd(this)}}
 companion object {
  val running=mutableListOf<ValueAnimator>()
  fun ofFloat(from:Float,to:Float)=ValueAnimator(from,to)
  fun finishAll(){while(running.isNotEmpty())running.toList().forEach{it.end()}}
 }
}
''',
    'Interpolator.kt': '''package android.view.animation
class DecelerateInterpolator(value:Float)
''',
    'Group.kt': '''package t.mma.hooks.items.groupbar
object ConversationGrouping {
 var owns=false
 fun shouldDeferHomeSidePanel(pager:android.view.ViewGroup,event:android.view.MotionEvent)=owns
}
''',
    'Log.kt': '''package t.mma.utils
object HLog { val errors=mutableListOf<Throwable>();fun e(message:String,error:Throwable){errors+=error} }
''',
    'Editor.kt': '''package t.mma.ui.miuix
object SidePanelSettingsEditor {
  val sessions=mutableListOf<Session>()
  var fail=false
  var retain=false
  fun mount(activity:android.app.Activity,parent:android.view.ViewGroup,closePanel:()->Unit,
    closePanelAndThen:((afterClosed:(()->Unit)?)->Unit)?=null):Session {
   if(fail)error("mount")
   val session=Session(closePanel);session.retain=retain;sessions+=session
  parent.addView(android.view.View(activity),android.view.ViewGroup.LayoutParams(-1,-1))
  return session
 }
  class Session(val close:()->Unit) : t.mma.hooks.items.homesidepanel.HomeSidePanelContentSession {
  var disposed=0;var refreshes=0;var settings=false;var result:android.content.Intent?=null
   var currentlyActive=true;var cancellations=0
   var retain=false
   override val retainContentForClosingAnimation get()=retain
  var failDispose=false
   override fun refresh(){check(disposed==0);refreshes++}
   override fun setActive(value:Boolean){currentlyActive=value;if(!value)cancellations++}
   override fun canSwipeClose() = !settings
   override fun handleBack():Boolean=if(settings){settings=false;true}else false
   override fun onActivityResult(requestCode:Int,resultCode:Int,data:android.content.Intent?):Boolean {
   check(disposed==0)
   if(requestCode!=1970)return false
   result=data;return true
  }
   override fun dispose(){disposed++;if(failDispose)error("dispose")}
 }
}
''',
}

TEST = '''package t.mma.hooks.items.homesidepanel
import android.app.Activity
import android.view.*
import android.widget.FrameLayout
import android.animation.ValueAnimator
import t.mma.ui.miuix.SidePanelSettingsEditor as Editor
import t.mma.hooks.items.groupbar.ConversationGrouping as Group

fun event(action:Int,x:Float,y:Float=100f,time:Long=1L)=MotionEvent(action,x,y,time)
fun main(){
 val g=SidePanelEdgeGesture()
 g.onDown(220f,100f,1000f,0);check(g.onMove(224f,103f,10)==SidePanelGestureDecision.TRACKING)
 check(g.onMove(230f,150f,20)==SidePanelGestureDecision.PASS)
 check(g.onMove(900f,151f,40)==SidePanelGestureDecision.PASS)
 g.close();g.onDown(200f,100f,1000f,0);check(g.onMove(180f,100f,10)==SidePanelGestureDecision.PASS)
 g.close();g.onDown(200f,100f,1000f,0);check(g.onMove(410f,103f,100)==SidePanelGestureDecision.CONSUME)
 check(kotlin.math.abs(g.progress-.25f)<.0001f);check(g.onUp()==1f) // velocity projection
 g.close();g.onDown(200f,100f,1000f,0);g.onMove(400f,100f,1000);check(g.onCancel()==0f)
 g.onDown(200f,100f,1000f,0);g.onMove(550f,100f,1000);check(g.onCancel()==1f)
 g.setSelectedTab(2);check(g.progress==0f);g.onDown(200f,100f,1000f,0);check(!g.isTracking)
 println("PASS production 1970 gesture: whole-home DOWN, slop, vertical/left rejection, width .84, .38 settle, fling, cancel, tab gate")

 val activity=Activity();val decor=FrameLayout(activity);val native=FrameLayout(activity)
 val pager=FrameLayout(activity);val second=View(activity)
 val pagerParams=FrameLayout.LayoutParams(777,800);val secondParams=FrameLayout.LayoutParams(55,66)
 native.addView(pager,pagerParams);native.addView(second,secondParams);decor.addView(native,FrameLayout.LayoutParams(-1,-1))
 val drawer=HomeSidePanelDrawer(activity)
 check(drawer.attachTo(decor,pager));check(drawer.attachTo(decor,pager));check(Editor.sessions.isEmpty())
 check(native.childCount==1);val wrapper=native.getChildAt(0) as ViewGroup
 check(wrapper.getChildAt(0)===pager&&wrapper.getChildAt(1)===second)
 drawer.setEnabled(true);check(Editor.sessions.isEmpty())
 drawer.show(false);check(drawer.isOpen()&&Editor.sessions.size==1)
 val first=Editor.sessions.last();drawer.refresh();check(first.refreshes==1)
 drawer.setActive(false);check(!first.currentlyActive&&first.cancellations==1&&first.disposed==0)
 drawer.setActive(true);check(first.currentlyActive&&first.disposed==0)
 val panel=((decor.getChildAt(decor.childCount-1) as ViewGroup).getChildAt(1) as ViewGroup)
 check(panel.layoutParams.width==840)
 check(wrapper.scaleX==.95f&&wrapper.translationX==7f&&wrapper.translationY==8f)
 val dim=(panel.parent as ViewGroup).getChildAt(0);check(kotlin.math.abs(dim.alpha-.52f)<.0001f)
 val overlay=panel.parent as ViewGroup
 check(!overlay.onInterceptTouchEvent(event(MotionEvent.ACTION_DOWN,100f,time=0)))
 check(!overlay.onInterceptTouchEvent(event(MotionEvent.ACTION_MOVE,103f,180f,10))) // vertical child remains owner
  first.settings=true
  check(!overlay.onInterceptTouchEvent(event(MotionEvent.ACTION_DOWN,680f,time=0)))
  check(!overlay.onInterceptTouchEvent(event(MotionEvent.ACTION_MOVE,50f,time=100)))
  dim.click!!.invoke();check(!first.settings&&first.disposed==0&&drawer.isOpen());View.frame()
  first.settings=true;check(drawer.handleBack()&&!first.settings&&first.disposed==0&&drawer.isOpen())
 check(drawer.handleBack()&&first.disposed==0);View.frame()
 val result=android.content.Intent("picked")
 check(!drawer.onActivityResult(12,-1,result));check(drawer.onActivityResult(1970,-1,result)&&first.result===result)
 check(drawer.handleBack());check(first.disposed==1&&panel.childCount==0)
 ValueAnimator.finishAll();check(!drawer.isOpen()&&Editor.sessions.size==1)
  drawer.show(true);check(drawer.isOpen()&&Editor.sessions.size==2);ValueAnimator.running.single().tick(.5f)
  check(!overlay.onInterceptTouchEvent(event(MotionEvent.ACTION_DOWN,100f,time=0)))
  check(!overlay.onInterceptTouchEvent(event(MotionEvent.ACTION_UP,100f,time=1)))
  check(ValueAnimator.running.size==1)
 drawer.close(true);check(Editor.sessions.last().disposed==1)
 ValueAnimator.finishAll();check(Editor.sessions.size==2&&!drawer.isOpen())
 drawer.show(false);drawer.setEnabled(false);check(Editor.sessions.size==3&&Editor.sessions.last().disposed==1)
 check(!drawer.isOpen()&&wrapper.scaleX==1f&&wrapper.translationX==0f&&wrapper.translationY==0f)
 println("PASS production Host/Drawer: lazy mount, one Session, 84% geometry, 1970 transform/dim, settings back, real result routing, close/off dispose")

 drawer.setEnabled(true);drawer.show(false)
 val outside=Editor.sessions.last();dim.click!!.invoke();check(outside.disposed==1)
 ValueAnimator.finishAll();check(!drawer.isOpen())
 drawer.show(false)
 check(!overlay.onInterceptTouchEvent(event(MotionEvent.ACTION_DOWN,600f,time=0)))
 check(overlay.onInterceptTouchEvent(event(MotionEvent.ACTION_MOVE,250f,time=1000)))
 check(drawer.blocksConversationGroupSwipe())
 overlay.onTouchEvent(event(MotionEvent.ACTION_UP,250f,time=1001));ValueAnimator.finishAll()
 drawer.close(false)

 drawer.setEnabled(true)
 check(!drawer.onPagerTouch(event(MotionEvent.ACTION_DOWN,200f,time=0)))
 check(drawer.shouldDeferPagerInterception(event(MotionEvent.ACTION_MOVE,400f,time=100)))
 drawer.onPagerChildClaimedGesture()
 check(!drawer.onPagerTouchDispatched(event(MotionEvent.ACTION_MOVE,400f,time=100)) { error("child canceled") })
 check(!drawer.isOpen())
 Group.owns=true;drawer.onPagerTouch(event(MotionEvent.ACTION_DOWN,200f,time=0))
 check(!drawer.onPagerTouchDispatched(event(MotionEvent.ACTION_MOVE,500f,time=100)) { error("group canceled") })
 Group.owns=false;drawer.onPagerTouch(event(MotionEvent.ACTION_DOWN,200f,time=0))
 var cancels=0
 check(drawer.onPagerTouchDispatched(event(MotionEvent.ACTION_MOVE,600f,time=100)) {cancels++})
 check(cancels==1&&drawer.blocksConversationGroupSwipe())
 check(drawer.onPagerTouch(event(MotionEvent.ACTION_UP,600f,time=110)));ValueAnimator.finishAll();check(drawer.isOpen())
 drawer.detach();drawer.detach()
 check(native.childCount==2&&native.getChildAt(0)===pager&&native.getChildAt(1)===second)
 check(pager.layoutParams===pagerParams&&second.layoutParams===secondParams)
 check(native.clipChildren&&native.clipToPadding&&native.listeners.isEmpty()&&decor.listeners.isEmpty())
 check(Editor.sessions.all{it.disposed==1}&&decor.childCount==1)
 drawer.show(false);check(Editor.sessions.all{it.disposed==1})
 println("PASS production arbitration/teardown: native DOWN+MOVE first, disallow child, grouping priority, one CANCEL, restore children/params/clips/listeners")

 val owner=HomeSidePanelHost{ Editor.Session{} };check(!owner.handleBack());check(!owner.onActivityResult(1970,0,null))
 owner.open();owner.close();owner.close();owner.open();owner.dispose();check(!owner.open())
 val failActivity=Activity();val failDecor=FrameLayout(failActivity);val failNative=FrameLayout(failActivity);val failPager=FrameLayout(failActivity)
 failNative.addView(failPager,FrameLayout.LayoutParams(-1,-1));failDecor.addView(failNative,FrameLayout.LayoutParams(-1,-1))
 val failed=HomeSidePanelDrawer(failActivity);failed.attachTo(failDecor,failPager);failed.setEnabled(true);Editor.fail=true
 failed.show(false);check(!failed.isOpen());Editor.fail=false;failed.show(false)
  Editor.sessions.last().failDispose=true;failed.close(false);check(!failed.isOpen());failed.detach()
  println("PASS production failure cleanup: mount failure stays closed, dispose failure isolated, owner close/reopen/dispose gates")

  Editor.retain=true
  val faithful=HomeSidePanelDrawer(failActivity)
  check(faithful.attachTo(failDecor,failPager));faithful.setEnabled(true);faithful.show(false)
  val retained=Editor.sessions.last()
  val faithfulPanel=((failDecor.getChildAt(failDecor.childCount-1) as ViewGroup).getChildAt(1) as ViewGroup)
  var afterClosed=0
  faithful.close(true) {
   check(retained.disposed==1&&faithfulPanel.childCount==0)
   afterClosed++
  }
  check(retained.disposed==0&&!retained.currentlyActive&&faithfulPanel.childCount==1&&afterClosed==0)
  ValueAnimator.running.single().tick(.5f)
  faithful.setActive(true)
  check(retained.disposed==0&&!retained.currentlyActive&&faithfulPanel.childCount==1&&afterClosed==0)
  ValueAnimator.finishAll()
  check(retained.disposed==1&&faithfulPanel.childCount==0&&afterClosed==1)

  faithful.show(false)
  val reversed=Editor.sessions.last()
  faithful.close(true) { error("canceled close launched an obsolete native action") }
  ValueAnimator.running.single().tick(.5f)
  check(reversed.disposed==0&&!reversed.currentlyActive)
  faithful.show(true)
  check(Editor.sessions.last()===reversed&&reversed.currentlyActive&&reversed.disposed==0)
  ValueAnimator.finishAll()
  faithful.close(false)
  check(reversed.disposed==1&&faithfulPanel.childCount==0)

  faithful.show(true)
  val unopened=Editor.sessions.last()
  faithful.close(true) { check(unopened.disposed==1);afterClosed++ }
  check(unopened.disposed==1&&afterClosed==2&&faithfulPanel.childCount==0)
  faithful.detach()
  Editor.retain=false
  println("PASS original close pixels: pause immediately, retain through midpoint, dispose before afterClosed, reverse resumes same owner, zero-progress close")
}
'''


def main():
    libs, java = toolchain()
    std = next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
    temporary = Path(os.environ.get('HCHAT_TEST_TMP', ROOT / '.toolchain'))
    temporary.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='home-side-panel-behavior-', dir=temporary) as temp:
        work = Path(temp)
        for name, text in {**STUBS, 'Test.kt': TEST}.items():
            (work / name).write_text(text, encoding='utf-8')
        output = work / 'test.jar'
        subprocess.run([
            java, '-Xmx384m', '-cp', str(libs / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
            '-nowarn', '-no-stdlib', '-no-reflect', '-classpath', str(std), '-d', str(output),
            *map(str, (PANEL / f'{name}.kt' for name in ('HomeSidePanelHost', 'HomeSidePanelContentSession', 'HomeSidePanelDrawer', 'SidePanelEdgeGesture'))),
            *map(str, work.glob('*.kt')),
        ], check=True, timeout=100)
        subprocess.run([java, '-cp', os.pathsep.join(map(str, (output, std))), 't.mma.hooks.items.homesidepanel.TestKt'], check=True, timeout=20)


if __name__ == '__main__':
    main()
