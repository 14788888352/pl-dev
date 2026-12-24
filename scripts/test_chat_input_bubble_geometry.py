"""Execute the actual bubble placement policy on the JVM; no Gradle/APK/device."""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
LIB = Path(os.environ.get('PL_KOTLIN_LIBS', os.environ.get('KOTLIN_LIB_DIR', '/tmp/pl-kotlin-libs')))
STD = next(LIB.glob('kotlin-stdlib-[0-9]*.jar'))
JAVA = os.environ.get('JAVA') or shutil.which('java')
SOURCE = ROOT / 'app/src/main/java/t/mma/ui/miuix/ChatInputBubbleGeometry.kt'
menu = (SOURCE.parent / 'ChatInputBubbleMenu.kt').read_text(encoding='utf-8')
drawable = menu[menu.index('    private class BubbleDrawable('):menu.index('    private class ActionIcon(')]
drawable = drawable.replace('private class BubbleDrawable', 'class BubbleDrawable', 1)

# Execute the actual Drawable against recording paths, rather than duplicating its math.
DRAWABLE_TEST = r'''package t.mma.ui.miuix
import kotlin.math.*
class ColorFilter
object PixelFormat { const val TRANSLUCENT=-3 }
class Paint(flags:Int) {
    var color=0; var style=Style.FILL; var strokeWidth=0f; var alpha=255; var colorFilter:ColorFilter?=null
    enum class Style { FILL, STROKE }
    companion object { const val ANTI_ALIAS_FLAG=1 }
}
class Rect(var left:Int=0,var top:Int=0,var right:Int=0,var bottom:Int=0) {
    fun width()=right-left; fun height()=bottom-top
}
class RectF {
    var left=0f; var top=0f; var right=0f; var bottom=0f
    fun set(l:Float,t:Float,r:Float,b:Float) { left=l;top=t;right=r;bottom=b }
    fun width()=right-left; fun height()=bottom-top
}
class Path {
    data class OpRecord(val kind:String,val values:List<Float>)
    val records=mutableListOf<OpRecord>()
    fun reset() { records.clear() }
    fun moveTo(x:Float,y:Float) { records+=OpRecord("move",listOf(x,y)) }
    fun lineTo(x:Float,y:Float) { records+=OpRecord("line",listOf(x,y)) }
    fun cubicTo(a:Float,b:Float,c:Float,d:Float,x:Float,y:Float) { records+=OpRecord("cubic",listOf(a,b,c,d,x,y)) }
    fun arcTo(r:RectF,start:Float,sweep:Float) {
        records+=OpRecord("arc",listOf(r.left,r.top,r.right,r.bottom,start,sweep))
    }
    fun close() { records+=OpRecord("close",emptyList()) }
}
class Canvas {
    val paths=mutableListOf<List<Path.OpRecord>>(); val colors=mutableListOf<Int>()
    fun drawPath(path:Path,paint:Paint) { paths+=path.records.toList();colors+=paint.color }
}
class Outline {
    var alpha=0f
    fun setRoundRect(l:Int,t:Int,r:Int,b:Int,radius:Float) { check(r>l && b>t) }
}
abstract class Drawable {
    val bounds=Rect()
    fun setBounds(l:Int,t:Int,r:Int,b:Int) { bounds.left=l;bounds.top=t;bounds.right=r;bounds.bottom=b;onBoundsChange(bounds) }
    open fun onBoundsChange(bounds:Rect) {}
    fun invalidateSelf() {}
    abstract fun draw(canvas:Canvas)
    abstract fun getOutline(outline:Outline)
    abstract fun setAlpha(alpha:Int)
    abstract fun setColorFilter(filter:ColorFilter?)
    abstract fun getOpacity():Int
}
''' + drawable + r'''
data class Point(val x:Float,val y:Float) {
    operator fun minus(p:Point)=Point(x-p.x,y-p.y)
    fun length()=sqrt(x*x+y*y)
}
fun near(a:Point,b:Point)=check((a-b).length()<.003f) { "Contour seam $a / $b" }
fun assertSmoothContour(ops:List<Path.OpRecord>,width:Int,height:Int) {
    val tangents=mutableListOf<Pair<Point,Point>>()
    val points=mutableListOf<Point>()
    var at=Point(0f,0f);var first=at
    fun line(end:Point) {
        val delta=end-at
        if(delta.length()>.0001f) { tangents+=delta to delta;points+=end }
        at=end
    }
    for(op in ops) {
        val v=op.values
        check(v.all { it.isFinite() })
        when(op.kind) {
            "move" -> { first=Point(v[0],v[1]);at=first;points+=at }
            "line" -> line(Point(v[0],v[1]))
            "cubic" -> {
                val start=at;val a=Point(v[0],v[1]);val b=Point(v[2],v[3]);val end=Point(v[4],v[5])
                tangents+=(a-start) to (end-b)
                for(i in 1..24) {
                    val t=i/24f;val s=1-t
                    points+=Point(s*s*s*start.x+3*s*s*t*a.x+3*s*t*t*b.x+t*t*t*end.x,
                        s*s*s*start.y+3*s*s*t*a.y+3*s*t*t*b.y+t*t*t*end.y)
                }
                at=end
            }
            "arc" -> {
                val cx=(v[0]+v[2])/2;val cy=(v[1]+v[3])/2
                val rx=(v[2]-v[0])/2;val ry=(v[3]-v[1])/2
                fun angle(degrees:Float)=degrees*PI.toFloat()/180f
                fun point(degrees:Float)=Point(cx+rx*cos(angle(degrees)),cy+ry*sin(angle(degrees)))
                fun tangent(degrees:Float)=Point(-rx*sin(angle(degrees))*sign(v[5]),ry*cos(angle(degrees))*sign(v[5]))
                near(at,point(v[4])) // arcTo must never insert a straight connector at the root.
                if(abs(v[5])>.0001f) {
                    tangents+=tangent(v[4]) to tangent(v[4]+v[5])
                    for(i in 1..24) points+=point(v[4]+v[5]*i/24f)
                }
                at=point(v[4]+v[5])
            }
            "close" -> { near(at,first);line(first) }
            else -> error("Unexpected contour operation ${op.kind}")
        }
    }
    tangents.indices.forEach { i ->
        val a=tangents[i].second;val b=tangents[(i+1)%tangents.size].first
        check(a.length()>.00001f && b.length()>.00001f)
        check(a.x*b.x+a.y*b.y>0 && abs(a.x*b.y-a.y*b.x)/(a.length()*b.length())<.001f) {
            "Non-tangent contour join $i: $a / $b"
        }
    }
    check(points.all { it.x in -.01f..width+.01f && it.y in -.01f..height+.01f })
    fun cross(a:Point,b:Point,c:Point)=(b.x-a.x)*(c.y-a.y)-(b.y-a.y)*(c.x-a.x)
    for(i in 0 until points.lastIndex) for(j in i+2 until points.lastIndex) {
        if(i==0 && j==points.lastIndex-1) continue
        val a=points[i];val b=points[i+1];val c=points[j];val d=points[j+1]
        check(!(cross(a,b,c)*cross(a,b,d)<-.00001f && cross(c,d,a)*cross(c,d,b)<-.00001f)) {
            "Self-intersecting contour at $i / $j"
        }
    }
}
fun svgPath(ops:List<Path.OpRecord>)=ops.joinToString(" ") { op ->
    val v=op.values
    when(op.kind) {
        "move" -> "M ${v[0]} ${v[1]}"
        "line" -> "L ${v[0]} ${v[1]}"
        "cubic" -> "C "+v.joinToString(" ")
        "arc" -> {
            val angle=(v[4]+v[5])*PI.toFloat()/180f
            val rx=(v[2]-v[0])/2;val ry=(v[3]-v[1])/2
            "A $rx $ry 0 0 ${if(v[5]>0)1 else 0} ${(v[0]+v[2])/2+rx*cos(angle)} ${(v[1]+v[3])/2+ry*sin(angle)}"
        }
        else -> "Z"
    }
}
fun checkDrawable() {
    val previews=mutableListOf<String>()
    var checked=0
    for(scale in listOf(1f,1.5f,2.75f,3.5f)) for (above in listOf(true,false))
        for (size in listOf(228 to 78,228 to 142,336 to 400))
        for (baseX in listOf(1.5f,5f,13f,16f,20f,28f,114f,200f,208f,212f,215f,222f,226.5f)) {
        val width=(size.first*scale).roundToInt();val height=((size.second+14)*scale).roundToInt()
        val fillColor=when(size.second) { 78 -> 0x00123456; 142 -> 0xe6123456.toInt(); else -> 0xff123456.toInt() }
        val shape=BubbleDrawable(28f*scale,20f*scale,fillColor,0x50123456)
        val x=baseX*scale;val tail=14f*scale
        val tipY=if(above)height.toFloat() else 0f
        check(shape.place(above,x,tipY,tail))
        shape.setBounds(0,0,width,height)
        check(!shape.place(above,x,tipY,tail))
        val canvas=Canvas();shape.draw(canvas)
        check(canvas.paths.size==2 && canvas.colors[0]==fillColor)
        val ops=canvas.paths.first()
        check(canvas.paths[1]==ops && ops.count { it.kind=="move" }==1 && ops.last().kind=="close")
        val curves=ops.filter { it.kind=="cubic" }.map { it.values }
        val endTip=if(above)tipY-.5f else tipY+.5f
        check(curves.size==3 && curves[0][4]==x && curves[0][5]==endTip)
        check(curves[0][2]<x && curves[0][3]==endTip && curves[1][0]>x && curves[1][1]==endTip)
        // The right flank must be a real line, not a cubic which happens to look vertical.
        val shaftIndex=ops.indexOfFirst { it.kind=="line" }
        val shaft=ops[shaftIndex].values
        val cap=curves[1]
        check(shaftIndex==3 && cap[4]==shaft[0] && cap[2]==shaft[0] && cap[4]>x)
        check(abs(shaft[1]-cap[5])>=tail*.4f && curves[2][0]==shaft[0])
        check(if(above)shaft[1]<cap[5] else shaft[1]>cap[5])
        val arcs=ops.filter { it.kind=="arc" }.map { it.values }
        check(arcs.size==4 && arcs.all { abs(it[2]-it[0]-56*scale)<.001f && abs(it[3]-it[1]-56*scale)<.001f })
        assertSmoothContour(ops,width,height)
        if(scale==1f && size==(228 to 142) && ((above && baseX==208f) || (above && baseX==13f) || (!above && baseX==208f))) {
            val offset=previews.size*256+16
            previews+="""<g transform="translate($offset 40)"><path d="${svgPath(ops)}" fill="#eef6ef" stroke="#8e9d94"/><circle cx="$x" cy="${if(above)169 else -13}" r="12" fill="none" stroke="#486455"/><path d="M ${x-5} ${if(above)169 else -13} h 10 M $x ${if(above)164 else -18} v 10" stroke="#486455"/><text x="0" y="210" font-size="13">${if(above)"Above" else "Below"}, anchor x=$baseX</text></g>"""
        }
        shape.getOutline(Outline())
        check(shape.place(!above,x,if(above)0f else height.toFloat(),tail))
        val mirrored=Canvas();shape.draw(mirrored)
        val flipped=mirrored.paths.first()
        assertSmoothContour(flipped,width,height)
        // Flipping must reflect the whole path, including the straight flank and rounded cap.
        check(flipped.size==ops.size)
        ops.zip(flipped).forEach { (a,b) ->
            check(a.kind==b.kind)
            if(a.kind=="arc") {
                near(Point(a.values[0],height-a.values[3]),Point(b.values[0],b.values[1]))
                near(Point(a.values[2],height-a.values[1]),Point(b.values[2],b.values[3]))
                check(abs(a.values[4]+b.values[4])<.001f && abs(a.values[5]+b.values[5])<.001f)
            } else for(i in a.values.indices step 2) {
                near(Point(a.values[i],height-a.values[i+1]),Point(b.values[i],b.values[i+1]))
            }
        }
        shape.place(!above,x,if(above)0f else (height+40).toFloat(),tail)
        shape.setBounds(0,0,width+20,height+40)
        val resized=Canvas();shape.draw(resized)
        assertSmoothContour(resized.paths.first(),width+20,height+40)
        checked++
    }
    for(width in listOf(8,32,56,120)) for(height in listOf(92,414))
        for(above in listOf(true,false)) for(fraction in listOf(.05f,.5f,.95f)) {
        val shape=BubbleDrawable(28f,20f,0xe6123456.toInt(),0x50123456)
        val x=.5f+(width-1f)*fraction
        shape.place(above,x,if(above)height.toFloat() else 0f,14f)
        shape.setBounds(0,0,width,height)
        val canvas=Canvas();shape.draw(canvas)
        assertSmoothContour(canvas.paths.first(),width,height)
        val cap=canvas.paths.first().filter { it.kind=="cubic" }[1].values
        val shaft=canvas.paths.first().first { it.kind=="line" }.values
        check(cap[4]==shaft[0] && abs(cap[5]-shaft[1])>0)
        checked++
    }
    System.getenv("HCHAT_BUBBLE_PREVIEW_SVG")?.let {
        java.io.File(it).writeText("""<svg xmlns="http://www.w3.org/2000/svg" width="800" height="284"><rect width="800" height="284" fill="#d4e5d8"/>${previews.joinToString("")}</svg>""")
    }
    println("PASS production bubble Drawable: $checked cases plus flip/resize; actual vertical right flank parallel to panel; curved left flank and round cap; tangent joins; no seams, clipping or intersections; density/height/opacity variants")
}
'''

TEST = r'''package t.mma.ui.miuix
import t.mma.ui.miuix.ChatInputBubbleGeometry.Bounds as B
import kotlin.random.Random
import kotlin.math.abs

fun main() {
    checkDrawable()
    val phone=B(0,24,400,850)
    val plus=B(352,786,392,826)
    fun place(a:B=phone, b:B=plus, w:Int=228, h:Int=142) =
        ChatInputBubbleGeometry.place(a,b,w,h,12,7,14)
    for (count in listOf(1,2,3,8,30)) {
        val height=24 + 54*count + 10*(count-1)
        val p=checkNotNull(place(h=height))
        check(p.above && p.width==228 && p.top>=phone.top+12)
        check(p.height==minOf(height,743)+14)
        check(p.top+p.height-p.tailHeight==plus.top-7)
        check(p.left+p.width<=phone.right-12)
        check(abs(p.left+p.tipX-372f)<.01f) // Point at the actual +, not a rounded-corner inset.
        check(abs(p.left+p.pivotX-372f)<.01f && abs(p.top+p.pivotY-806f)<.01f)
        check(p.tipX==p.pivotX && p.top+p.tipY==793f && p.tailHeight==14)
        check(p.pivotY>p.tipY) // A short tip, with animation still starting inside the actual button.
    }
    val keyboard=checkNotNull(place(a=B(0,24,400,510), b=B(352,452,392,492), h=450))
    check(keyboard.above && keyboard.top==36 && keyboard.height==423 && keyboard.tailHeight==14)
    val floating=checkNotNull(place(b=B(345,580,389,624)))
    check(floating.top+floating.height-floating.tailHeight==573 && floating.top+floating.tipY==587f)
    val left=checkNotNull(place(b=B(5,786,45,826)))
    check(left.left==12 && abs(left.left+left.tipX-25f)<.01f)
    val top=checkNotNull(place(a=B(0,0,400,400), b=B(350,20,390,60)))
    check(!top.above && top.top==53 && top.tailHeight==14 && top.pivotY==-13f)
    val landscape=checkNotNull(place(a=B(0,24,800,360), b=B(740,292,784,336), h=380))
    check(landscape.height==263 && landscape.top==36 && landscape.tailHeight==14)
    val largeFont=checkNotNull(place(h=270))
    check(largeFont.height==284)
    val odd=checkNotNull(place(b=B(349,581,390,624)))
    check(odd.left+odd.tipX==369.5f && odd.top+odd.tipY==588f)
    check(odd.left+odd.pivotX==369.5f && odd.top+odd.pivotY==602.5f && odd.tailHeight==14)
    for (buttonHeight in listOf(24,40,60,100)) {
        val p=checkNotNull(place(b=B(350,600,390,600+buttonHeight)))
        check(p.tailHeight==14 && p.top+p.tipY==607f && p.top+p.pivotY==600+buttonHeight/2f)
    }
    check(place(a=B(0,0,0,100))==null)
    check(place(b=B(0,0,0,10))==null)
    check(place(a=B(0,0,20,20), b=B(1,1,19,19))==null)
    check(place(b=B(500,300,540,340))==null)
    check(place(w=-1)==null && place(h=0)==null)
    check(place(w=10)==null) // Never mount a blank panel when the true anchor axis lies outside it.
    // Offset windows, landscape, fractional densities encoded in desired sizes,
    // large fonts/long future lists, negative margins, and left/right anchors.
    val random=Random(3220)
    var checked=0
    repeat(12000) {
        val x=random.nextInt(-100,200); val y=random.nextInt(-100,200)
        val width=random.nextInt(40,1700); val height=random.nextInt(80,2600)
        val a=B(x,y,x+width,y+height)
        val ax=random.nextInt(x,x+width-2); val ay=random.nextInt(y,y+height-2)
        val b=B(ax,ay,minOf(ax+random.nextInt(2,100),a.right),minOf(ay+random.nextInt(2,80),a.bottom))
        val margin=random.nextInt(0,21); val gap=random.nextInt(0,17)
        val p=ChatInputBubbleGeometry.place(a,b,random.nextInt(140,600),random.nextInt(60,3000),margin,gap,14)
            ?: return@repeat
        checked++
        val inset=margin.coerceAtMost((minOf(a.width,a.height)-1)/2)
        check(p.width>0 && p.height>p.tailHeight)
        check(p.left>=a.left+inset && p.left+p.width<=a.right-inset)
        check(p.top>=a.top+inset && p.top+p.height<=a.bottom-inset)
        check(p.tipX in 0f..p.width.toFloat())
        check(p.tipX==p.pivotX && p.tailHeight in 1..14)
        check(abs(p.left+p.tipX-(b.left+b.right)/2f)<.01f)
        check(abs(p.left+p.pivotX-(b.left+b.right)/2f)<.01f)
        check(abs(p.top+p.pivotY-(b.top+b.bottom)/2f)<.01f)
        if (p.above) check(p.top+p.height-p.tailHeight<=b.top-gap)
        else check(p.top+p.tailHeight>=b.bottom+gap)
        check(abs(p.top+p.tipY-(if(p.above)b.top-gap+p.tailHeight else b.bottom+gap-p.tailHeight))<.01f)
    }
    check(checked>9000)
    println("PASS bubble geometry: short 14dp tip on button axis, independent of button height; exact button-center animation; odd sizes; 1/2/3/8/30 items; keyboard; floating footer; landscape; large font; $checked randomized placements")
}
'''

with tempfile.TemporaryDirectory(prefix='chat-bubble-geometry-') as directory:
    work = Path(directory)
    test = work / 'Main.kt'
    test.write_text(TEST, encoding='utf-8')
    drawing = work / 'Drawing.kt'
    drawing.write_text(DRAWABLE_TEST, encoding='utf-8')
    classes = work / 'classes'
    subprocess.run([JAVA, '-Xmx256m', '-cp', str(LIB / '*'),
                    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                    '-classpath', str(STD), '-d', str(classes), str(SOURCE), str(test), str(drawing)], check=True, timeout=90)
    subprocess.run([JAVA, '-cp', os.pathsep.join(map(str, [classes, STD])),
                    't.mma.ui.miuix.MainKt'], check=True, timeout=30)
