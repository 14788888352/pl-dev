"""Execute production preview sizing and CompareView Canvas commands on a JVM.

The geometry and CompareView sources are compiled verbatim. Small Android doubles
record Canvas operations and provide deterministic View measurement; the existing
panel suite separately compiles these sources against the real Android SDK. This
checks layout/drawing commands, not pixels, Android rendering, APK, or a device.
"""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import runpy
import subprocess
import tempfile

_HELPERS = runpy.run_path(str(Path(__file__).with_name("test_quote_ai_panel.py")))
REPO, BASE = _HELPERS["REPO"], _HELPERS["BASE"]
compiler_tools, compile_kotlin = _HELPERS["compiler_tools"], _HELPERS["compile_kotlin"]

GEOMETRY_MAIN = r'''package t.mma.hooks.items.quoteai
import kotlin.math.abs
private var checks=0
private fun expect(ok:Boolean,label:String){check(ok){label};checks++}
private fun sized(iw:Int,ih:Int,mw:Int,mh:Int,ew:Int,eh:Int,label:String){
 val actual=QuoteAiCompareGeometry.previewSize(iw,ih,mw,mh)
 expect(actual==QuoteAiCompareGeometry.Size(ew,eh),"$label: $actual != ${ew}x$eh")
}
fun main(){
 for((available,expected) in listOf(Int.MIN_VALUE to 1,-20 to 1,0 to 1,1 to 1,2 to 1,9 to 8,
  10 to 9,11 to 9,99 to 89,100 to 90,101 to 90,320 to 288,1080 to 972,1920 to 1728,
  Int.MAX_VALUE to 1932735282)){
  expect(QuoteAiCompareGeometry.windowLimit(available)==expected,"90% floor: $available")
 }
 for(available in 2..4096){
  val limit=QuoteAiCompareGeometry.windowLimit(available)
  expect(limit==(available.toLong()*9L/10L).toInt(),"90% integer floor: $available -> $limit")
  expect(limit<=available*.9,"90% cap: $available -> $limit")
 }
 sized(1000,2000,900,700,350,700,"portrait fills height")
 sized(2000,1000,900,700,900,450,"landscape fills width")
 sized(1200,1200,900,700,700,700,"square fills height")
 sized(9,16,900,700,393,700,"9:16 portrait")
 sized(21,9,900,700,900,385,"21:9 landscape")
 sized(100,100000,900,700,1,700,"extremely tall no 160dp minimum")
 sized(100000,100,900,700,900,1,"extremely wide no distortion minimum")
 sized(1,1,900,700,700,700,"tiny image scales up")
 sized(0,0,900,700,900,675,"missing preview defaults 4:3")
 sized(0,400,900,200,266,200,"invalid width uses complete 4:3")
 sized(400,-1,900,200,266,200,"invalid height uses complete 4:3")
 sized(1000,2000,900,31,15,31,"short viewport remains under cap")
 sized(2000,1000,19,900,19,9,"narrow viewport remains under cap")
 sized(1000,2000,1,1,1,1,"one-pixel viewport")
 sized(1000,2000,0,-20,1,1,"invalid viewport clamps to one")
 sized(Int.MAX_VALUE,1,900,700,900,1,"huge wide image uses safe math")
 sized(1,Int.MAX_VALUE,900,700,1,700,"huge tall image uses safe math")
 sized(Int.MAX_VALUE,Int.MAX_VALUE,900,700,700,700,"huge square image uses safe math")
 val dimensions=listOf(1 to 1,3 to 4,4 to 3,9 to 16,16 to 9,11 to 7,7 to 11,
  1 to 100000,100000 to 1,Int.MAX_VALUE to 1,1 to Int.MAX_VALUE,Int.MAX_VALUE to Int.MAX_VALUE)
 val limits=listOf(1 to 1,2 to 3,3 to 2,19 to 31,320 to 37,37 to 320,900 to 700,4096 to 2160)
 for((iw,ih) in dimensions)for((mw,mh) in limits){
  val s=QuoteAiCompareGeometry.previewSize(iw,ih,mw,mh)
  expect(s.width in 1..mw && s.height in 1..mh,"bounded image ${iw}x$ih in ${mw}x$mh: $s")
  expect(s.width==mw || s.height==mh,"aspect fit fills one bound: $s in ${mw}x$mh")
  // Quantisation is at most one pixel per dimension, including min-one clamping.
  val scale=minOf(mw.toDouble()/iw,mh.toDouble()/ih)
  expect(abs(s.width-iw*scale)<1.00001 && abs(s.height-ih*scale)<1.00001,"aspect-fit quantisation: $s")
 }
 fun available(w:Int,h:Int,i:QuoteAiPanelGeometry.Insets?,f:QuoteAiCompareGeometry.Size?=null)=QuoteAiPanelGeometry.availableSize(w,h,i,f)
 val full=QuoteAiCompareGeometry.Size(1080,2200)
 val keyboard=QuoteAiCompareGeometry.Size(1080,1420)
 expect(available(1080,2400,QuoteAiPanelGeometry.Insets(0,80,0,120))==full,"system bars deducted once")
 expect(available(1080,2400,QuoteAiPanelGeometry.Insets(0,80,0,900))==keyboard,"dialog IME height")
 expect(available(1080,2400,QuoteAiPanelGeometry.Insets(0,80,0,900),full)==keyboard,"stale pre-IME activity frame ignored")
 expect(available(1080,2400,QuoteAiPanelGeometry.Insets(0,80,0,120),QuoteAiCompareGeometry.Size(520,400))==full,
  "wrap-content decor frame cannot shrink WindowMetrics budget repeatedly")
 expect(available(1080,2400,null,keyboard)==keyboard,"legacy dialog visible frame includes IME")
 expect(available(1080,2400,null,QuoteAiCompareGeometry.Size(0,0))==QuoteAiCompareGeometry.Size(1080,2400),"invalid frame fallback")
 expect(available(0,-1,null)==QuoteAiCompareGeometry.Size(1,1),"unavailable metrics minimum one")
 expect(available(Int.MAX_VALUE,Int.MAX_VALUE,QuoteAiPanelGeometry.Insets(Int.MAX_VALUE,Int.MAX_VALUE,Int.MAX_VALUE,Int.MAX_VALUE))==
  QuoteAiCompareGeometry.Size(1,1),"inset subtraction cannot overflow")
 expect(available(400,300,QuoteAiPanelGeometry.Insets(-5,-5,-5,-5))==QuoteAiCompareGeometry.Size(400,300),"negative insets clamped")
 val width=QuoteAiPanelGeometry.panelWidth(full.width,520)
 expect(width==520 && QuoteAiPanelGeometry.panelWidth(keyboard.width,520)==width,"keyboard only changes height")
 expect(QuoteAiPanelGeometry.panelWidth(320,520)==288,"small window width <=90%")
 expect(QuoteAiPanelGeometry.panelWidth(4000,1040)==1040,"tablet density-scaled readable width")
 expect(QuoteAiPanelGeometry.previewHeight(1000,300,48)==700,"normal preview uses remaining chrome budget")
 expect(QuoteAiPanelGeometry.previewHeight(1000,1200,48)==48,"overflow chrome keeps small scrollable preview")
 expect(QuoteAiPanelGeometry.previewHeight(100,1000,48)==25,"small viewport bounds scrollable preview minimum")
 expect(QuoteAiPanelGeometry.previewHeight(1,Int.MAX_VALUE,48)==1,"tiny viewport preview minimum")
 expect(QuoteAiPanelGeometry.previewHeight(Int.MAX_VALUE,Int.MAX_VALUE,48)==48,"large chrome no overflow")
 for(repeat in 0..20){
  expect(available(1080,2400,QuoteAiPanelGeometry.Insets(0,80,0,900))==keyboard,"IME open stable $repeat")
  expect(available(1080,2400,QuoteAiPanelGeometry.Insets(0,80,0,120))==full,"IME close restores budget $repeat")
 }
 println("PASS preview production geometry: $checks assertions; aspect/limits; WindowMetrics+dialog IME, legacy visible frame, stale frame and floating-window feedback isolation; keyboard toggles restore bounds; stable readable width; remaining chrome and scrollable preview budget")
}
'''

VIEW_STUBS = {
    "Context.kt": r'''package android.content
open class Context(val resources:android.content.res.Resources=android.content.res.Resources())
''',
    "Resources.kt": r'''package android.content.res
class Resources(val displayMetrics:android.util.DisplayMetrics=android.util.DisplayMetrics())
''',
    "DisplayMetrics.kt": r'''package android.util
class DisplayMetrics {var density=1f;var scaledDensity=1f;var widthPixels=1080;var heightPixels=1920}
''',
    "Bundle.kt": "package android.os\nclass Bundle\nobject Build {object VERSION {var SDK_INT=36}}\n",
    "Animator.kt": r'''package android.animation
class ValueAnimator {
 var duration=0L;var repeatCount=0;var repeatMode=0;var interpolator:Any?=null
 var animatedValue:Any=.5f
 fun addUpdateListener(action:(ValueAnimator)->Unit){}
 fun removeAllUpdateListeners(){};fun cancel(){};fun removeAllListeners(){};fun start(){}
 companion object {const val INFINITE=-1;const val REVERSE=2;fun ofFloat(vararg values:Float)=ValueAnimator()}
}
''',
    "Interpolator.kt": "package android.view.animation\nclass LinearInterpolator\n",
    "View.kt": r'''package android.view
import android.content.Context
import android.graphics.Canvas
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
open class View(val context:Context) {
 val resources get()=context.resources
 var isFocusable=false;var isClickable=false;var importantForAccessibility=0
 var contentDescription:CharSequence?=null;var windowVisibility=VISIBLE
 var isAttachedToWindow=false;var parent:ViewParent?=null;var visibility=VISIBLE
 var layoutParams:ViewGroup.LayoutParams=ViewGroup.LayoutParams(-1,-2)
 var paddingLeft=0;var paddingTop=0;var paddingRight=0;var paddingBottom=0
 var measuredWidth=0;var measuredHeight=0;var width=0;var height=0;var left=0;var top=0;var right=0;var bottom=0
 var rootWindowInsets:WindowInsets?=null
 var visibleFrame=android.graphics.Rect(0,0,1080,1920)
 fun getWindowVisibleDisplayFrame(target:android.graphics.Rect){target.set(visibleFrame.left,visibleFrame.top,visibleFrame.right,visibleFrame.bottom)}
 var suggestedMinimumWidth=0;var suggestedMinimumHeight=0
 var minimumWidth=0;var minimumHeight=0
 var layoutRequests=0;var invalidations=0;var forcedLayouts=0
 private var needsMeasure=true;private var lastWidthSpec:Int?=null;private var lastHeightSpec:Int?=null
 private val measureCache=mutableMapOf<Pair<Int,Int>,Pair<Int,Int>>()
 private var measureBeforeLayout=false
 private var layoutRequired=true
 fun forceLayout(){forcedLayouts++;needsMeasure=true;layoutRequired=true;measureCache.clear()}
 fun requestLayout(){layoutRequests++;forceLayout();(parent as? View)?.requestLayout()};fun invalidate(){invalidations++};fun postInvalidateOnAnimation(){invalidations++}
 fun setPadding(left:Int,top:Int,right:Int,bottom:Int){paddingLeft=left;paddingTop=top;paddingRight=right;paddingBottom=bottom}
 fun setMeasuredDimension(w:Int,h:Int){measuredWidth=w;measuredHeight=h}
 fun measure(w:Int,h:Int){
  if(needsMeasure || lastWidthSpec!=w || lastHeightSpec!=h){
   val cached=if(needsMeasure)null else measureCache[w to h]
   if(cached!=null){setMeasuredDimension(cached.first,cached.second);measureBeforeLayout=true}
   else {onMeasure(w,h);measureBeforeLayout=false}
   measureCache[w to h]=measuredWidth to measuredHeight
   lastWidthSpec=w;lastHeightSpec=h;needsMeasure=false;layoutRequired=true
  }
 }
 fun layout(l:Int,t:Int,r:Int,b:Int){
  // Android View.layout replays onMeasure for a cache hit before laying out descendants.
  if(measureBeforeLayout){onMeasure(lastWidthSpec!!,lastHeightSpec!!);measureBeforeLayout=false}
  val ow=width;val oh=height;val changed=left!=l || top!=t || right!=r || bottom!=b
  left=l;top=t;right=r;bottom=b;width=r-l;height=b-t
  if(ow!=width || oh!=height)onSizeChanged(width,height,ow,oh)
  if(changed || layoutRequired)onLayout(l,t,r,b)
  layoutRequired=false
 }
 open fun onLayout(l:Int,t:Int,r:Int,b:Int){}
 fun draw(canvas:Canvas){onDraw(canvas)}
 open fun onMeasure(w:Int,h:Int){setMeasuredDimension(resolveSize(0,w),resolveSize(0,h))}
 open fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int){}
  open fun onDraw(canvas:Canvas){}
  open fun dispatchDraw(canvas:Canvas){}
  open fun onWindowFocusChanged(focused:Boolean){}
  fun post(action:()->Unit){action()}
 open fun onAttachedToWindow(){isAttachedToWindow=true}
 open fun onDetachedFromWindow(){isAttachedToWindow=false}
 open fun onWindowVisibilityChanged(visibility:Int){windowVisibility=visibility}
 open fun onTouchEvent(event:MotionEvent)=false
 open fun performClick()=true
 open fun onKeyDown(keyCode:Int,event:KeyEvent)=false
 open fun onInitializeAccessibilityNodeInfo(info:AccessibilityNodeInfo){}
 open fun performAccessibilityAction(action:Int,args:Bundle?)=false
 object MeasureSpec {
  const val UNSPECIFIED=0;const val EXACTLY=0x40000000;const val AT_MOST=Int.MIN_VALUE
  fun getMode(spec:Int)=spec and -0x40000000
  fun getSize(spec:Int)=spec and 0x3fffffff
  fun makeMeasureSpec(size:Int,mode:Int)=(size and 0x3fffffff) or mode
 }
 companion object {
  const val VISIBLE=0;const val GONE=8;const val IMPORTANT_FOR_ACCESSIBILITY_YES=1
  fun resolveSize(size:Int,spec:Int)=when(MeasureSpec.getMode(spec)){MeasureSpec.EXACTLY->MeasureSpec.getSize(spec);MeasureSpec.AT_MOST->minOf(size,MeasureSpec.getSize(spec));else->size}
 }
}
open class ViewGroup(context:Context):View(context),ViewParent {
 override fun requestDisallowInterceptTouchEvent(disallow:Boolean){}
 open class LayoutParams(var width:Int,var height:Int){companion object {const val WRAP_CONTENT=-2;const val MATCH_PARENT=-1}}
 open class MarginLayoutParams(width:Int,height:Int):LayoutParams(width,height){var topMargin=0;var bottomMargin=0;var leftMargin=0;var rightMargin=0}
 val children=mutableListOf<View>()
 fun addView(view:View,params:LayoutParams=LayoutParams(-1,-2)){view.layoutParams=params;view.parent=this;children+=view}
}
interface ViewParent {fun requestDisallowInterceptTouchEvent(disallow:Boolean)}
class ViewConfiguration {val scaledTouchSlop=8;companion object {fun get(c:Context)=ViewConfiguration()}}
class MotionEvent(val actionMasked:Int,val x:Float,val y:Float){companion object {const val ACTION_DOWN=0;const val ACTION_UP=1;const val ACTION_MOVE=2;const val ACTION_CANCEL=3}}
class KeyEvent {companion object {const val KEYCODE_DPAD_LEFT=21;const val KEYCODE_DPAD_RIGHT=22}}
''',
    "Accessibility.kt": r'''package android.view.accessibility
class AccessibilityNodeInfo {
 var className:CharSequence?=null;var rangeInfo:RangeInfo?=null
 fun addAction(action:AccessibilityAction){}
 class AccessibilityAction {companion object {val ACTION_SCROLL_FORWARD=AccessibilityAction();val ACTION_SCROLL_BACKWARD=AccessibilityAction()}}
 class RangeInfo {companion object {const val RANGE_TYPE_FLOAT=1;fun obtain(type:Int,min:Float,max:Float,current:Float)=RangeInfo()}}
 companion object {const val ACTION_SCROLL_FORWARD=4096;const val ACTION_SCROLL_BACKWARD=8192}
}
''',
    "Graphics.kt": r'''package android.graphics
class Bitmap(val width:Int,val height:Int,val tag:String="") {var isRecycled=false;fun recycle(){isRecycled=true}}
object Color {const val WHITE=-1;const val BLACK=-16777216;const val TRANSPARENT=0}
class Rect(var left:Int=0,var top:Int=0,var right:Int=0,var bottom:Int=0){
 fun set(l:Int,t:Int,r:Int,b:Int){left=l;top=t;right=r;bottom=b}
 fun width()=right-left;fun height()=bottom-top;fun setEmpty(){set(0,0,0,0)}
}
class RectF(var left:Float=0f,var top:Float=0f,var right:Float=0f,var bottom:Float=0f){
 fun set(l:Float,t:Float,r:Float,b:Float){left=l;top=t;right=r;bottom=b}
 fun set(other:RectF)=set(other.left,other.top,other.right,other.bottom)
 fun inset(dx:Float,dy:Float){left+=dx;top+=dy;right-=dx;bottom-=dy}
 fun width()=right-left;fun height()=bottom-top;fun centerX()=(left+right)/2f;fun centerY()=(top+bottom)/2f
 fun contains(x:Float,y:Float)=x>=left&&x<right&&y>=top&&y<bottom
}
class Paint(flags:Int=0){
 enum class Style {FILL,STROKE};enum class Cap {BUTT,ROUND,SQUARE};enum class Join {MITER,ROUND,BEVEL};enum class Align {LEFT,CENTER,RIGHT}
 var color=Color.BLACK;var style=Style.FILL;var strokeWidth=0f;var strokeCap=Cap.BUTT;var strokeJoin=Join.MITER
 var textSize=14f;var textAlign=Align.LEFT
 fun ascent()=-textSize*.8f;fun descent()=textSize*.2f;fun measureText(text:String)=text.length*textSize*.55f
 companion object {const val ANTI_ALIAS_FLAG=1;const val FILTER_BITMAP_FLAG=2}
}
class Path {
 enum class Direction {CW,CCW}
 data class Segment(val x1:Float,val y1:Float,val x2:Float,val y2:Float)
 val segments=mutableListOf<Segment>();private var x=0f;private var y=0f
 fun reset(){segments.clear()};fun rewind()=reset()
 fun addRoundRect(rect:RectF,rx:Float,ry:Float,direction:Direction){}
 fun moveTo(px:Float,py:Float){x=px;y=py}
 fun lineTo(px:Float,py:Float){segments+=Segment(x,y,px,py);x=px;y=py}
 fun close(){}
}
class Canvas {
 data class Circle(val x:Float,val y:Float,val radius:Float,val color:Int,val style:Paint.Style)
 data class Line(val x1:Float,val y1:Float,val x2:Float,val y2:Float,val color:Int,val width:Float)
 data class Image(val bitmap:Bitmap,val bounds:RectF)
 val circles=mutableListOf<Circle>();val lines=mutableListOf<Line>();val images=mutableListOf<Image>()
 private var saves=0
 fun save():Int=++saves
 fun restoreToCount(count:Int){saves=count-1}
 fun clipPath(path:Path)=true
 fun clipRect(l:Float,t:Float,r:Float,b:Float)=true
 fun drawRect(rect:RectF,paint:Paint){}
 fun drawCircle(x:Float,y:Float,radius:Float,paint:Paint){circles+=Circle(x,y,radius,paint.color,paint.style)}
 fun drawLine(x1:Float,y1:Float,x2:Float,y2:Float,paint:Paint){lines+=Line(x1,y1,x2,y2,paint.color,paint.strokeWidth)}
 fun drawPath(path:Path,paint:Paint){path.segments.forEach{drawLine(it.x1,it.y1,it.x2,it.y2,paint)}}
 fun drawBitmap(bitmap:Bitmap,src:Rect,dst:RectF,paint:Paint){images+=Image(bitmap,RectF(dst.left,dst.top,dst.right,dst.bottom))}
 fun drawText(text:String,x:Float,y:Float,paint:Paint){}
 fun drawRoundRect(rect:RectF,rx:Float,ry:Float,paint:Paint){}
 fun drawRoundRect(l:Float,t:Float,r:Float,b:Float,rx:Float,ry:Float,paint:Paint){}
}
''',
}

VIEW_MAIN = r'''package t.mma.hooks.items.quoteai
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import kotlin.math.abs
import kotlin.math.sqrt
private var checks=0
private fun expect(ok:Boolean,label:String){check(ok){label};checks++}
private fun near(actual:Float,expected:Float,label:String,epsilon:Float=.02f)=expect(abs(actual-expected)<=epsilon,"$label: $actual != $expected")
private fun spec(size:Int,mode:Int=View.MeasureSpec.AT_MOST)=View.MeasureSpec.makeMeasureSpec(size,mode)
private fun field(target:Any,name:String)=target.javaClass.getDeclaredField(name).let{it.isAccessible=true;it.get(target)}
private fun measure(view:QuoteAiCompareView,mw:Int,mh:Int):Pair<Int,Int>{
 val fitted=view.previewSize((mw-2).coerceAtLeast(1),(mh-2).coerceAtLeast(1))
 view.measure(spec((fitted.width+2).coerceAtMost(mw),View.MeasureSpec.EXACTLY),spec(mh))
 view.layout(0,0,view.measuredWidth,view.measuredHeight)
 expect(view.measuredWidth in 1..mw && view.measuredHeight in 1..mh,"measured within ${mw}x$mh: ${view.measuredWidth}x${view.measuredHeight}")
 return view.measuredWidth to view.measuredHeight
}
private fun imageFits(image:Canvas.Image){
 val b=image.bounds
 expect(b.width()>0f && b.height()>0f,"positive bitmap destination ${image.bitmap.tag}")
 near(b.width()/b.height(),image.bitmap.width.toFloat()/image.bitmap.height,"fit-center preserves bitmap ratio ${image.bitmap.tag}")
}
private fun handle(canvas:Canvas,label:String){
 val circle=canvas.circles.singleOrNull{it.color==Color.WHITE && it.style==Paint.Style.FILL}
 expect(circle!=null,"$label has filled pure-white circular handle")
 val c=circle!!
 val black=canvas.lines.filter{it.color==Color.BLACK}
 val diagonals=black.filter{abs(it.x1-it.x2)>.01f && abs(it.y1-it.y2)>.01f}
 expect(diagonals.size==4,"$label has four black arrowhead diagonals, got ${diagonals.size}: $black")
 fun distance(x:Float,y:Float)=sqrt((x-c.x)*(x-c.x)+(y-c.y)*(y-c.y))
 expect(black.all{distance(it.x1,it.y1)<c.radius && distance(it.x2,it.y2)<c.radius},"$label black arrows stay inside white circle")
 for(side in listOf(-1,1)){
  val lines=diagonals.filter{((it.x1+it.x2)/2f-c.x)*side>0f}
  expect(lines.size==2,"$label has one arrowhead on side $side")
  // Each pair meets at an apex, with its open arms farther from the centre.
  val a=lines[0];val b=lines[1]
  val apices=listOf(a.x1 to a.y1,a.x2 to a.y2).filter{p->
   listOf(b.x1 to b.y1,b.x2 to b.y2).any{q->abs(p.first-q.first)<.01f && abs(p.second-q.second)<.01f}}
  expect(apices.size==1,"$label arrowhead segments meet once on side $side")
  val apex=apices.single()
  expect(abs(apex.second-c.y)<c.radius/2f,"$label arrow row stays near circle centre")
  val arms=listOf(a.x1 to a.y1,a.x2 to a.y2,b.x1 to b.y1,b.x2 to b.y2)
   .filter{p->abs(p.first-apex.first)>.01f || abs(p.second-apex.second)>.01f}
  expect(arms.size==2 && arms.all{abs(apex.first-c.x)<abs(it.first-c.x)},"$label arrow points inward on side $side")
  expect((arms[0].second-apex.second)*(arms[1].second-apex.second)<0f,"$label arrowhead opens above/below its row")
 }
 println("PASS Canvas handle $label: white filled circle + four black inward arrow diagonals; circle=$c; arrows=$black")
}
fun main(){
 val context=Context()
 val view=QuoteAiCompareView(context)
 val before=view.layoutRequests
 view.setOriginal(Bitmap(1000,2000,"portrait-original"))
 expect(view.layoutRequests>before,"original delivery requests layout")
 val beforeLimit=view.layoutRequests
 view.setPreviewHeightLimit(700)
 expect(view.layoutRequests>beforeLimit && view.maxPreviewHeight==700,"height budget change requests layout")
 val portrait=measure(view,900,700)
 expect(portrait.first<portrait.second,"portrait preview grows vertically")
 near(portrait.first.toFloat()/portrait.second,.5f,"portrait outer aspect fit",.01f)
 val oldBefore=view.layoutRequests
 view.setResult(Bitmap(2000,1000,"landscape-result"))
 expect(view.layoutRequests>oldBefore,"result delivery requests layout")
 val withResult=measure(view,900,700)
 expect(withResult==portrait,"original ratio remains canonical when result differs")
 val canvas=Canvas();view.draw(canvas)
 expect(canvas.images.size==2,"comparison draws original and result")
 canvas.images.forEach(::imageFits)
 val original=canvas.images.single{it.bitmap.tag=="portrait-original"}.bounds
 near(original.centerX(),view.width/2f,"canonical frame horizontally centred")
 near(original.centerY(),view.height/2f,"canonical frame vertically centred")
 handle(canvas,"portrait+landscape")
 val current=view.layoutRequests
 view.setOriginal(null)
 expect(view.layoutRequests>current,"clearing original requests new canonical layout")
 val landscape=measure(view,900,700)
 expect(landscape.first>landscape.second,"new-image-only uses its landscape ratio")
 near(landscape.first.toFloat()/landscape.second,2f,"result-only outer aspect fit",.01f)
 val one=Canvas();view.draw(one);expect(one.images.size==1,"result-only draws one bitmap");imageFits(one.images.single())
 // A forced parent size may have a different ratio; the canonical frame still fits centred.
 view.measure(spec(900,View.MeasureSpec.EXACTLY),spec(700,View.MeasureSpec.EXACTLY));view.layout(0,0,900,700)
 val forced=Canvas();view.draw(forced)
 val fitted=forced.images.single().bounds
 near(fitted.centerX(),450f,"forced frame centred x");near(fitted.centerY(),350f,"forced frame centred y");imageFits(forced.images.single())
 view.setOriginal(Bitmap(1000,2000,"new-portrait-original"))
 val smaller=measure(view,900,47)
 expect(smaller.second<=47 && smaller.first<160,"low viewport has no forced 160dp minimum")
 view.setOriginal(Bitmap(100000,100,"extremely-wide-original"))
 val extreme=measure(view,900,700)
 expect(extreme.second<10,"extreme aspect ratio removes fixed minimum height")
 view.clearPreviews()
 val empty=measure(view,900,700)
 near(empty.first.toFloat()/empty.second,4f/3f,"empty preview default 4:3",.01f)
 view.setOriginal(Bitmap(400,300,"squareish-original"));view.setResult(Bitmap(400,300,"squareish-result"))
 measure(view,900,700)
 // A drag after a draw is also sensitive to mutable Paint state from prior drawing.
 view.onTouchEvent(android.view.MotionEvent(android.view.MotionEvent.ACTION_DOWN,view.width*.75f,view.height*.5f))
 val dragged=Canvas();view.draw(dragged);handle(dragged,"dragged-after-first-draw")
 view.release()
 println("PASS production CompareView executable measurement/drawing: $checks assertions; requestLayout on image delivery/clear; canonical original then result; portrait/landscape/extreme/empty/short viewport; centred fit; white-circle inward-double-arrow Canvas commands")
}
'''


PANEL_STUBS = {
    "Activity.kt": "package android.app\nclass Activity:android.content.Context(){val window=android.view.Window(this)}\nclass Dialog(context:android.content.Context){val window=android.view.Window(context);var isShowing=true}\n",
    "Window.kt": r'''package android.view
import android.content.Context
import android.graphics.Rect
class Window(context:Context){
 val decorView=View(context);val windowManager=WindowManager();var layoutCalls=0;var requestedWidth=0
 fun setLayout(width:Int,height:Int){layoutCalls++;requestedWidth=width}
}
class WindowManager {
 var currentWindowMetrics=WindowMetrics(Rect(0,0,1080,2400),WindowInsets(0,80,0,120,0))
}
class WindowMetrics(val bounds:Rect,val windowInsets:WindowInsets)
class EdgeInsets(val left:Int,val top:Int,val right:Int,val bottom:Int)
class WindowInsets(val left:Int=0,val top:Int=0,val right:Int=0,val bottom:Int=0,val imeBottom:Int=0){
 fun getInsets(types:Int)=if(types and Type.ime()!=0)EdgeInsets(0,0,0,imeBottom) else EdgeInsets(left,top,right,bottom)
 object Type {fun systemBars()=1;fun displayCutout()=2;fun ime()=4}
}
''',
    "Widgets.kt": r'''package android.widget
import android.content.Context
import android.view.View
import android.view.ViewGroup
open class LinearLayout(context:Context):ViewGroup(context){
 var orientation=VERTICAL
 override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int){
  val w=View.MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
  val inner=(w-paddingLeft-paddingRight).coerceAtLeast(1)
  var h=paddingTop+paddingBottom
  for(child in children.filter{it.visibility!=View.GONE}){
   val p=child.layoutParams
   val margin=p as? ViewGroup.MarginLayoutParams
   val childWidth=(if(p.width>=0)p.width else inner)-(margin?.leftMargin?:0)-(margin?.rightMargin?:0)
   val childHeight=if(p.height>=0)View.MeasureSpec.makeMeasureSpec(p.height,View.MeasureSpec.EXACTLY)
    else View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED)
   child.measure(View.MeasureSpec.makeMeasureSpec(childWidth.coerceAtLeast(1),View.MeasureSpec.EXACTLY),childHeight)
   h+=child.measuredHeight+(margin?.topMargin?:0)+(margin?.bottomMargin?:0)
  }
  setMeasuredDimension(w,View.resolveSize(h,heightMeasureSpec))
 }
 override fun onLayout(l:Int,t:Int,r:Int,b:Int){
  var y=paddingTop
  for(child in children.filter{it.visibility!=View.GONE}){
   val p=child.layoutParams as? ViewGroup.MarginLayoutParams
   y+=p?.topMargin?:0
   val x=paddingLeft+(p?.leftMargin?:0)
   child.layout(x,y,x+child.measuredWidth,y+child.measuredHeight)
   y+=child.measuredHeight+(p?.bottomMargin?:0)
  }
 }
 class LayoutParams(width:Int,height:Int):ViewGroup.MarginLayoutParams(width,height)
 companion object {const val VERTICAL=1}
}
open class ScrollView(context:Context):ViewGroup(context){
 var isFillViewport=false;var isVerticalScrollBarEnabled=false;var clipToPadding=true
 override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int){
  val w=View.MeasureSpec.getSize(widthMeasureSpec)
  val child=children.single()
  child.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
  setMeasuredDimension(w,View.resolveSize(child.measuredHeight,heightMeasureSpec))
 }
 override fun onLayout(l:Int,t:Int,r:Int,b:Int){children.single().let{it.layout(0,0,it.measuredWidth,it.measuredHeight)}}
}
''',
}

PANEL_HARNESS = r'''package t.mma.hooks.items.quoteai
import android.app.Activity
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowMetrics
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlin.math.abs
private var checks=0
private fun expect(ok:Boolean,label:String){check(ok){label};checks++}
private class Chrome(context:Activity,var characters:Int,val lineHeight:Int,val minimum:Int=0):View(context){
 var fontScale=1f
 var cachedTextWidth=0
 var measures=0
 override fun onMeasure(w:Int,h:Int){
  measures++
  val width=MeasureSpec.getSize(w).coerceAtLeast(1)
  cachedTextWidth=width
  val charsPerLine=(width/(8*fontScale)).toInt().coerceAtLeast(1)
  val lines=((characters+charsPerLine-1)/charsPerLine).coerceAtLeast(1)
  setMeasuredDimension(width,resolveSize(maxOf(minimum,(lines*lineHeight*fontScale).toInt()),h))
 }
}
private class PanelMeasureHarness(private val activity:Activity){
 private val content=PreviewContent(activity)
 private val compare=QuoteAiCompareView(activity)
 private val scroll=BoundedScroll(activity)
 private val imageSection=LinearLayout(activity)
 private val title=Chrome(activity,14,25)
 private val description=Chrome(activity,25,20)
 private val prompt=Chrome(activity,80,20,88)
 private val pager=Chrome(activity,20,20,48)
 private val save=Chrome(activity,6,20,48)
 private val generate=Chrome(activity,10,20,48)
 private val cancel=Chrome(activity,10,20,48)
 private val controls=listOf(title,description,prompt,pager,save,generate,cancel)
 private val dialog=Dialog(activity)
  private var disposed=false
  private var presentationDrawn=false
  private fun updatePresentation(forceHidden:Boolean=false){}
 private var lastWidth=0
 private var lastMaxHeight=0
 private val frame=Rect()
 init {
  content.orientation=LinearLayout.VERTICAL;content.setPadding(22,22,22,18)
  content.addView(title,row(0));content.addView(description,row(9))
  content.addView(Chrome(activity,9,20),row(12));content.addView(generate,row(16))
  content.addView(prompt,row(10));imageSection.addView(compare,row(0))
  imageSection.addView(Chrome(activity,24,16),row(8));imageSection.addView(pager,row(10))
  content.addView(imageSection,row(16));content.addView(save,row(18));content.addView(cancel,row(18))
  scroll.addView(content)
 }
 private fun dp(value:Int)=(value*activity.resources.displayMetrics.density+.5f).toInt()
 private fun row(top:Int)=LinearLayout.LayoutParams(-1,-2).apply{topMargin=top}
 fun configure(iw:Int,ih:Int,descriptionCharacters:Int=25,promptVisible:Boolean=false,
  pagerVisible:Boolean=false,saveVisible:Boolean=false,fontScale:Float=1f){
  compare.clearPreviews();if(iw>0 && ih>0)compare.setOriginal(Bitmap(iw,ih))
  description.characters=descriptionCharacters
  prompt.visibility=if(promptVisible)View.VISIBLE else View.GONE
  pager.visibility=if(pagerVisible)View.VISIBLE else View.GONE
  save.visibility=if(saveVisible)View.VISIBLE else View.GONE
  for(control in controls){control.fontScale=fontScale;control.requestLayout()}
  content.requestLayout();imageSection.requestLayout();scroll.requestLayout()
 }
 fun resize(viewportWidth:Int,viewportHeight:Int,imeHeight:Int=0,legacy:Boolean=false):Triple<Int,Int,Int>{
  Build.VERSION.SDK_INT=if(legacy)28 else 36
  activity.resources.displayMetrics.widthPixels=viewportWidth
  activity.resources.displayMetrics.heightPixels=viewportHeight
  val oldFrame=Rect(0,0,viewportWidth,viewportHeight)
  activity.window.decorView.visibleFrame=oldFrame // Activity deliberately keeps its pre-IME frame.
  dialog.window.windowManager.currentWindowMetrics=WindowMetrics(oldFrame,WindowInsets())
  dialog.window.decorView.rootWindowInsets=WindowInsets(imeBottom=imeHeight)
  dialog.window.decorView.visibleFrame=Rect(0,0,viewportWidth,(viewportHeight-imeHeight).coerceAtLeast(1))
  val before=controls.sumOf{it.measures}
  updateBounds()
  expect(controls.sumOf{it.measures}==before,"geometry listener never probes/changes child text layouts")
  val width=lastWidth
  val requestedBefore=compare.layoutRequests
  scroll.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
   View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
  scroll.layout(0,0,scroll.measuredWidth,scroll.measuredHeight)
  val chrome=content.measuredHeight-compare.measuredHeight
  val maxHeight=QuoteAiCompareGeometry.windowLimit((viewportHeight-imeHeight).coerceAtLeast(1))
  expect(width in 1..QuoteAiCompareGeometry.windowLimit(viewportWidth),"complete panel width <=90%")
  expect(scroll.measuredHeight in 1..maxHeight && scroll.maxHeight==maxHeight,"complete panel height <=90% usable IME viewport")
  expect(compare.maxPreviewHeight==QuoteAiPanelGeometry.previewHeight(maxHeight,chrome,dp(48)),"preview uses real measured chrome=$chrome")
  expect(compare.measuredHeight in 1..compare.maxPreviewHeight,"preview outer height respects remaining budget")
  expect(compare.layoutRequests==requestedBefore,"two real-width measurement passes never enqueue another layout")
  for(control in controls.filter{it.visibility!=View.GONE}){
   expect(control.width==control.measuredWidth && control.width==control.cachedTextWidth,"text cache width matches laid-out control width")
  }
  expect(generate.width==(width-44).coerceAtLeast(1) && cancel.width==generate.width,"actions measure at full content width")
  expect(cancel.bottom+content.paddingBottom==content.measuredHeight,"bottom action inside scroll content")
  val scrollRange=(content.measuredHeight-scroll.measuredHeight).coerceAtLeast(0)
  expect(cancel.bottom-scrollRange<=scroll.measuredHeight,"bottom action reachable by scrolling")
  if(chrome>maxHeight){
   expect(scrollRange>0,"long chrome scrolls in small window")
   expect(compare.measuredHeight<=maxOf(1,maxHeight/4),"overflow preview uses <=quarter viewport")
  }
  // The fallback frame may resemble the floating dialog. Metrics/insets must remain authoritative.
  if(!legacy)dialog.window.decorView.visibleFrame=Rect(0,0,scroll.width,scroll.height)
  val calls=dialog.window.layoutCalls
  val requests=scroll.layoutRequests
  val measured=controls.sumOf{it.measures}
  repeat(5){updateBounds()}
  expect(dialog.window.layoutCalls==calls && scroll.layoutRequests==requests && controls.sumOf{it.measures}==measured,
   "unchanged global layouts neither resize, remeasure, nor shrink floating dialog")
  val afterFirst=compare.measuredHeight
  scroll.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
  expect(compare.measuredHeight==afterFirst,"same-spec measure cache remains stable")
  val canvas=Canvas();compare.draw(canvas)
  for(image in canvas.images){
   val b=image.bounds
   expect(abs(b.centerX()-compare.width/2f)<.1f && abs(b.centerY()-compare.height/2f)<.1f,"preview centred at real view size")
   if(b.height()>0f)expect(abs(b.width()/b.height()-image.bitmap.width.toFloat()/image.bitmap.height)<.02f,"preview drawing preserves image ratio")
  }
  return Triple(width,compare.measuredHeight,chrome)
 }
 fun run(iw:Int,ih:Int,w:Int,h:Int,descriptionCharacters:Int=25,promptVisible:Boolean=false,
  pagerVisible:Boolean=false,saveVisible:Boolean=false,fontScale:Float=1f):Triple<Int,Int,Int>{
  configure(iw,ih,descriptionCharacters,promptVisible,pagerVisible,saveVisible,fontScale)
  return resize(w,h)
 }
 /*PRODUCTION_BOUNDS_METHODS*/
 /*PRODUCTION_MEASUREMENT_CLASSES*/
}
fun main(){
 // A legacy direct onMeasure probe can leave TextView's internal layout at a wider
 // spec while View.measure restores only a cached narrow measured dimension.
 val context=Activity()
 val cachedButton=Chrome(context,10,20,48)
 val holder=object:LinearLayout(context){fun directProbe(width:Int){super.onMeasure(
  View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))}}
 holder.addView(cachedButton,LinearLayout.LayoutParams(-1,-2))
 val narrow=View.MeasureSpec.makeMeasureSpec(280,View.MeasureSpec.EXACTLY)
 val unspecified=View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED)
 holder.measure(narrow,unspecified);holder.layout(0,0,holder.measuredWidth,holder.measuredHeight)
 expect(cachedButton.cachedTextWidth==cachedButton.width,"negative control starts with consistent text layout")
 holder.directProbe(900)
 holder.directProbe(280)
 holder.layout(0,0,holder.measuredWidth,holder.measuredHeight)
 expect(cachedButton.width==280 && cachedButton.cachedTextWidth==900,
  "negative control reproduces old preferredWidth child cache drift: button 280px, text layout 900px")
 println("PASS negative control: old out-of-traversal direct probe reproduces 280px button / 900px cached text width")
 val panel=PanelMeasureHarness(Activity())
 val portrait=panel.run(1000,2000,1000,1600)
 val landscape=panel.run(2000,1000,1000,1600)
 expect(portrait.first==landscape.first,"stable readable dialog width independent of image ratio")
 val short=panel.run(1000,2000,1000,700)
 expect(short.second<portrait.second,"short viewport lowers preview budget")
 val longText=panel.run(1000,2000,1000,1600,descriptionCharacters=800)
 expect(longText.third>portrait.third && longText.second<portrait.second,"wrapped description/error height reduces image budget")
 val constrained=panel.run(1000,2000,1000,1200)
 val extras=panel.run(1000,2000,1000,1200,promptVisible=true,pagerVisible=true)
 expect(extras.third>constrained.third && extras.second<constrained.second,"visible prompt and pager reduce image budget")
 val withSave=panel.run(1000,2000,1000,1200,saveVisible=true)
 expect(withSave.third>constrained.third && withSave.second<constrained.second,"save button reduces image budget")
 panel.run(2000,1000,1000,700,pagerVisible=true,saveVisible=true)
 panel.run(0,0,1000,1600)
 panel.run(100,100000,1000,1600)
 panel.run(100000,100,1000,1600)
 panel.run(1000,2000,320,220,descriptionCharacters=1000,promptVisible=true,pagerVisible=true,saveVisible=true)
 panel.run(1000,2000,41,37,descriptionCharacters=1000,promptVisible=true,pagerVisible=true,saveVisible=true)
 val normalFont=panel.run(1000,2000,1000,1600,promptVisible=true)
 val largeFont=panel.run(1000,2000,1000,1600,promptVisible=true,fontScale=2.5f)
 expect(largeFont.third>normalFont.third && largeFont.second<normalFont.second,"large font gets measured budget and scroll access")
 panel.configure(1000,2000,promptVisible=true,pagerVisible=true,saveVisible=true)
 val closed=panel.resize(1000,1600)
 for(cycle in 0..10){
  val opened=panel.resize(1000,1600,imeHeight=850)
  expect(opened.first==closed.first && opened.second<closed.second,"keyboard changes height only, cycle $cycle")
  val restored=panel.resize(1000,1600)
  expect(restored==closed,"same width/spec IME close restores original preview, cycle $cycle")
 }
 val rotated=panel.resize(1600,1000,imeHeight=450)
 expect(rotated.second<closed.second,"landscape keyboard uses smaller height")
 val returned=panel.resize(1000,1600)
 expect(returned==closed,"orientation return restores portrait metrics")
 val small=panel.resize(320,420,imeHeight=180)
 expect(small.first==288,"small/multiwindow uses current metrics width")
 panel.resize(1000,1600,imeHeight=850,legacy=true)
 expect(panel.resize(1000,1600,legacy=true)==closed,"legacy own-window frame restores after keyboard")
 println("PASS production visibleSize/updateBounds/PreviewContent/BoundedScroll methods: $checks assertions; full-width text cache, stable width, IME loops and restoration, orientation/multiwindow, stale activity/own dialog frames, floating dialog feedback isolation, large font/long text, remaining image budget and scroll-reachable actions, no layout/measure loop")
}
'''


def panel_harness() -> str:
    # Bounds/update and both measurement classes run verbatim, rather than reproducing their policy.
    source = (BASE / "QuoteAiTaskPanel.kt").read_text(encoding="utf-8")
    begin = source.index("    private inner class PreviewContent(")
    end = source.index("    private fun label(", begin)
    methods = source[begin:end]
    bounds = source[source.index("    private fun visibleSize()"):source.index("    /** Both passes use the real width;")]
    assert "val chrome" in methods and "class BoundedScroll" in methods
    assert "currentWindowMetrics" in bounds and "Type.ime()" in bounds
    return PANEL_HARNESS.replace(" /*PRODUCTION_MEASUREMENT_CLASSES*/", methods).replace(" /*PRODUCTION_BOUNDS_METHODS*/", bounds)


def hashes(paths: list[Path]) -> dict[str, str]:
    return {str(path.relative_to(REPO)): hashlib.sha256(path.read_bytes()).hexdigest() for path in paths}


def source_contracts() -> None:
    panel = (BASE / "QuoteAiTaskPanel.kt").read_text(encoding="utf-8")
    view = (BASE / "QuoteAiCompareView.kt").read_text(encoding="utf-8")
    assert "previewSize(" in view and "windowLimit(" in panel
    assert "maxPreviewHeight" in view and "setPreviewHeightLimit" in panel
    assert "PreviewContent" in panel and "measuredHeight" in panel
    assert "preferredWidth" not in panel
    bounds = panel[panel.index("    private fun visibleSize()"):panel.index("    /** Both passes use the real width;")]
    assert ".measure(" not in bounds and ".onMeasure(" not in bounds
    assert "decor?.getWindowVisibleDisplayFrame(frame)" in bounds and "WindowInsets.Type.ime()" in bounds
    assert "setOnApplyWindowInsetsListener" in panel
    assert "textAlignment = View.TEXT_ALIGNMENT_CENTER" in panel


def main() -> None:
    checked = [BASE / name for name in ("QuoteAiCompareView.kt", "QuoteAiTaskPanel.kt", "QuoteAiPanelLogic.kt")]
    before = hashes(checked)
    try:
        source_contracts()
        java, lib, std = compiler_tools()
        temp_root = Path(os.environ.get("HCHAT_TEST_TMP", str(REPO.parent)))
        with tempfile.TemporaryDirectory(prefix="qpreview-", dir=temp_root) as td:
            temp = Path(td)
            state = BASE / "QuoteAiTaskState.kt"
            policy = BASE / "QuoteAiPanelLogic.kt"
            fixtures = {"Result.kt": _HELPERS["RESULT"], "Main.kt": GEOMETRY_MAIN}
            geometry = compile_kotlin(java, lib, std, temp / "geometry", [state, policy], fixtures)
            subprocess.run([java, "-cp", os.pathsep.join(map(str, [geometry, std])),
                            "t.mma.hooks.items.quoteai.MainKt"], check=True, timeout=25)
            view = compile_kotlin(java, lib, std, temp / "view", [state, policy, BASE / "QuoteAiCompareView.kt"],
                                  VIEW_STUBS | {"Window.kt": PANEL_STUBS["Window.kt"], "Result.kt": _HELPERS["RESULT"], "Main.kt": VIEW_MAIN})
            subprocess.run([java, "-cp", os.pathsep.join(map(str, [view, std])),
                            "t.mma.hooks.items.quoteai.MainKt"], check=True, timeout=25)
            panel = compile_kotlin(java, lib, std, temp / "panel-measure", [state, policy, BASE / "QuoteAiCompareView.kt"],
                                   VIEW_STUBS | PANEL_STUBS | {"Result.kt": _HELPERS["RESULT"], "Main.kt": panel_harness()})
            subprocess.run([java, "-cp", os.pathsep.join(map(str, [panel, std])),
                            "t.mma.hooks.items.quoteai.MainKt"], check=True, timeout=25)
        print("PASS preview layout wiring: production dialog bounds/update + real-width PreviewContent/BoundedScroll; stable width, no out-of-traversal measurement, remaining image budget and 90% usable-window cap")
        print("Boundary: exact production Kotlin executed with deterministic View/Canvas command doubles; real SDK signatures checked by test_quote_ai_panel.py; no rendered pixels, screenshot, Android runtime, APK, R8, Gradle or device execution")
    finally:
        after = hashes(checked)
        changed = [path for path in before if before[path] != after[path]]
        if changed:
            raise RuntimeError("Production sources changed during preview regression; rerun required: " + ", ".join(changed))
        digest = hashlib.sha256("\n".join(f"{name}:{value}" for name, value in sorted(after.items())).encode()).hexdigest()
        print(f"PASS preview production SHA256 unchanged: {digest} ({len(after)} sources)")


if __name__ == "__main__":
    main()
