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
 println("PASS preview production geometry: $checks assertions; portrait/landscape/square/21:9/9:16/extreme/huge/tiny/missing/low viewport; fill one bound, preserve ratio within one pixel, minimum one; 90% integer-floor limits")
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
    "Bundle.kt": "package android.os\nclass Bundle\n",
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
 var measuredWidth=0;var measuredHeight=0;var width=0;var height=0
 var suggestedMinimumWidth=0;var suggestedMinimumHeight=0
 var minimumWidth=0;var minimumHeight=0
 var layoutRequests=0;var invalidations=0;var forcedLayouts=0
 private var needsMeasure=true;private var lastWidthSpec:Int?=null;private var lastHeightSpec:Int?=null
 fun forceLayout(){forcedLayouts++;needsMeasure=true}
 fun requestLayout(){layoutRequests++;forceLayout()};fun invalidate(){invalidations++};fun postInvalidateOnAnimation(){invalidations++}
 fun setPadding(left:Int,top:Int,right:Int,bottom:Int){paddingLeft=left;paddingTop=top;paddingRight=right;paddingBottom=bottom}
 fun setMeasuredDimension(w:Int,h:Int){measuredWidth=w;measuredHeight=h}
 fun measure(w:Int,h:Int){
  if(needsMeasure || lastWidthSpec!=w || lastHeightSpec!=h){onMeasure(w,h);lastWidthSpec=w;lastHeightSpec=h;needsMeasure=false}
 }
 fun layout(l:Int,t:Int,r:Int,b:Int){val ow=width;val oh=height;width=r-l;height=b-t;if(ow!=width || oh!=height)onSizeChanged(width,height,ow,oh)}
 fun draw(canvas:Canvas){onDraw(canvas)}
 open fun onMeasure(w:Int,h:Int){setMeasuredDimension(resolveSize(0,w),resolveSize(0,h))}
 open fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int){}
 open fun onDraw(canvas:Canvas){}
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
open class ViewGroup(context:Context):View(context) {
 open class LayoutParams(var width:Int,var height:Int)
 open class MarginLayoutParams(width:Int,height:Int):LayoutParams(width,height){var topMargin=0;var bottomMargin=0;var leftMargin=0;var rightMargin=0}
 val children=mutableListOf<View>()
 fun addView(view:View,params:LayoutParams=LayoutParams(-1,-2)){view.layoutParams=params;children+=view}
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
class Rect(var left:Int=0,var top:Int=0,var right:Int=0,var bottom:Int=0){fun set(l:Int,t:Int,r:Int,b:Int){left=l;top=t;right=r;bottom=b}}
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
    "Activity.kt": "package android.app\nclass Activity:android.content.Context()\n",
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
}
''',
}

PANEL_HARNESS = r'''package t.mma.hooks.items.quoteai
import android.app.Activity
import android.graphics.Bitmap
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
private var checks=0
private fun expect(ok:Boolean,label:String){check(ok){label};checks++}
private class Chrome(context:Activity,var characters:Int,val lineHeight:Int,val minimum:Int=0):View(context){
 override fun onMeasure(w:Int,h:Int){
  val width=MeasureSpec.getSize(w).coerceAtLeast(1)
  val charsPerLine=(width/8).coerceAtLeast(1)
  val lines=((characters+charsPerLine-1)/charsPerLine).coerceAtLeast(1)
  setMeasuredDimension(width,resolveSize(maxOf(minimum,lines*lineHeight),h))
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
 init {
  content.orientation=LinearLayout.VERTICAL;content.setPadding(22,22,22,18)
  content.addView(title,row(0));content.addView(description,row(9))
  content.addView(Chrome(activity,9,20),row(12));content.addView(Chrome(activity,10,20,48),row(16))
  content.addView(prompt,row(10));imageSection.addView(compare,row(0))
  imageSection.addView(Chrome(activity,24,16),row(8));imageSection.addView(pager,row(10))
  content.addView(imageSection,row(16));content.addView(save,row(18));content.addView(Chrome(activity,10,20,48),row(18))
  scroll.addView(content)
 }
 private fun dp(value:Int)=(value*activity.resources.displayMetrics.density+.5f).toInt()
 private fun row(top:Int)=LinearLayout.LayoutParams(-1,-2).apply{topMargin=top}
 fun run(iw:Int,ih:Int,viewportWidth:Int,viewportHeight:Int,descriptionCharacters:Int=25,
  promptVisible:Boolean=false,pagerVisible:Boolean=false,saveVisible:Boolean=false):Triple<Int,Int,Int>{
  compare.clearPreviews();if(iw>0 && ih>0)compare.setOriginal(Bitmap(iw,ih))
  description.characters=descriptionCharacters
  prompt.visibility=if(promptVisible)View.VISIBLE else View.GONE
  pager.visibility=if(pagerVisible)View.VISIBLE else View.GONE
  save.visibility=if(saveVisible)View.VISIBLE else View.GONE
  val maxWidth=QuoteAiCompareGeometry.windowLimit(viewportWidth)
  val maxHeight=QuoteAiCompareGeometry.windowLimit(viewportHeight)
  val width=content.preferredWidth(maxWidth,maxHeight)
  scroll.maxHeight=maxHeight
  val requestedBefore=compare.layoutRequests
  scroll.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
   View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
  val chrome=content.measuredHeight-compare.measuredHeight
  expect(width in 1..maxWidth && scroll.measuredWidth<=maxWidth,"panel width <=90% for ${iw}x$ih viewport ${viewportWidth}x$viewportHeight")
  expect(scroll.measuredHeight in 1..maxHeight,"panel complete height <=90% with chrome=$chrome image=${compare.measuredHeight}")
  expect(compare.maxPreviewHeight==(maxHeight-chrome).coerceAtLeast(1),"image height budget uses measured chrome=$chrome")
  expect(compare.measuredHeight in 1..compare.maxPreviewHeight,"preview outer height respects remaining budget")
  expect(compare.layoutRequests==requestedBefore,"measure probes avoid relayout loop")
  val afterFirst=compare.measuredHeight
  content.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
  expect(compare.measuredHeight==afterFirst,"repeat measurement stable after probe")
  return Triple(width,compare.measuredHeight,chrome)
 }
 /*PRODUCTION_MEASUREMENT_CLASSES*/
}
fun main(){
 val panel=PanelMeasureHarness(Activity())
 val portrait=panel.run(1000,2000,1000,1600)
 val landscape=panel.run(2000,1000,1000,1600)
 expect(portrait.first<landscape.first,"portrait dialog narrows to image budget")
 val short=panel.run(1000,2000,1000,700)
 expect(short.second<portrait.second,"short viewport lowers preview budget")
 val longText=panel.run(1000,2000,1000,1600,descriptionCharacters=800)
 expect(longText.third>portrait.third && longText.second<portrait.second,"wrapped description height reduces image budget")
 val extras=panel.run(1000,2000,1000,1600,promptVisible=true,pagerVisible=true)
 expect(extras.third>portrait.third && extras.second<portrait.second,"visible prompt and pager reduce image budget")
 val withSave=panel.run(1000,2000,1000,1600,saveVisible=true)
 expect(withSave.third>portrait.third && withSave.second<portrait.second,"save button above bottom row reduces image budget")
 val savedLandscape=panel.run(2000,1000,1000,700,pagerVisible=true,saveVisible=true)
 expect(savedLandscape.first>0 && savedLandscape.second>0,"landscape result with pager and save keeps bounded preview")
 panel.run(0,0,1000,1600)
 panel.run(100,100000,1000,1600)
 panel.run(100000,100,1000,1600)
 panel.run(1000,2000,320,220,descriptionCharacters=1000,promptVisible=true,pagerVisible=true,saveVisible=true)
 panel.run(1000,2000,41,37,descriptionCharacters=1000,promptVisible=true,pagerVisible=true,saveVisible=true)
 println("PASS production PreviewContent/BoundedScroll measurement methods: $checks assertions; variable measured chrome, prompt/pager, portrait dialog width=$portrait vs landscape=$landscape, short viewport=$short, 90% complete-window bounds, probe restoration/no relayout loop")
}
'''


def panel_harness() -> str:
    # The two measurement classes are inserted verbatim, not reimplemented in the test.
    source = (BASE / "QuoteAiTaskPanel.kt").read_text(encoding="utf-8")
    begin = source.index("    private inner class PreviewContent(")
    end = source.index("    private fun label(", begin)
    methods = source[begin:end]
    assert "measuredChrome" in methods and "class BoundedScroll" in methods
    return PANEL_HARNESS.replace(" /*PRODUCTION_MEASUREMENT_CLASSES*/", methods)


def hashes(paths: list[Path]) -> dict[str, str]:
    return {str(path.relative_to(REPO)): hashlib.sha256(path.read_bytes()).hexdigest() for path in paths}


def source_contracts() -> None:
    panel = (BASE / "QuoteAiTaskPanel.kt").read_text(encoding="utf-8")
    view = (BASE / "QuoteAiCompareView.kt").read_text(encoding="utf-8")
    assert "previewSize(" in view and "windowLimit(" in panel
    assert "maxPreviewHeight" in view and "setPreviewHeightLimit" in panel
    assert "PreviewContent" in panel and "measuredHeight" in panel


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
                                  VIEW_STUBS | {"Result.kt": _HELPERS["RESULT"], "Main.kt": VIEW_MAIN})
            subprocess.run([java, "-cp", os.pathsep.join(map(str, [view, std])),
                            "t.mma.hooks.items.quoteai.MainKt"], check=True, timeout=25)
            panel = compile_kotlin(java, lib, std, temp / "panel-measure", [state, policy, BASE / "QuoteAiCompareView.kt"],
                                   VIEW_STUBS | PANEL_STUBS | {"Result.kt": _HELPERS["RESULT"], "Main.kt": panel_harness()})
            subprocess.run([java, "-cp", os.pathsep.join(map(str, [panel, std])),
                            "t.mma.hooks.items.quoteai.MainKt"], check=True, timeout=25)
        print("PASS preview layout wiring: production PreviewContent measured chrome/maxPreviewHeight + windowLimit cap")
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
