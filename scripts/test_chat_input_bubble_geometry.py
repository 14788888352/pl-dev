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
import kotlin.math.abs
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
    enum class Direction { CW }
    enum class Op { UNION }
    fun reset() { records.clear() }
    fun addRoundRect(r:RectF,radii:FloatArray,d:Direction) {
        records+=OpRecord("round",listOf(r.left,r.top,r.right,r.bottom)+radii.toList())
    }
    fun moveTo(x:Float,y:Float) { records+=OpRecord("move",listOf(x,y)) }
    fun quadTo(x:Float,y:Float,endX:Float,endY:Float) { records+=OpRecord("quad",listOf(x,y,endX,endY)) }
    fun close() { records+=OpRecord("close",emptyList()) }
    fun op(other:Path,operation:Op):Boolean { check(operation==Op.UNION);records+=other.records;return true }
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
fun checkDrawable() {
    for (above in listOf(true,false)) for (x in listOf(13f,16f,114f,212f,215f)) {
        val shape=BubbleDrawable(28f,11f,0xe6123456.toInt(),0x50123456)
        val tipY=if(above)169f else 0f
        check(shape.place(above,x,tipY,27f))
        shape.setBounds(0,0,228,169)
        check(!shape.place(above,x,tipY,27f))
        val canvas=Canvas();shape.draw(canvas)
        check(canvas.paths.size==2 && canvas.colors[0]==0xe6123456.toInt())
        val ops=canvas.paths.first()
        val corners=ops.single { it.kind=="round" }.values.drop(4)
        val move=ops.single { it.kind=="move" }.values
        val quads=ops.filter { it.kind=="quad" }.map { it.values }
        check(quads.size==2 && quads[0][2]==x && quads[0][3]==tipY)
        check(abs((move[0]+quads[1][2])/2-x)<.001f)
        check(abs((quads[0][0]+quads[1][0])/2-x)<.001f)
        val left=if(above)corners[6] else corners[0]
        val right=if(above)corners[4] else corners[2]
        check(left<=x-11f && right<=228f-x-11f && corners.all { it in 0f..28f })
        shape.getOutline(Outline())
        check(shape.place(!above,x,if(above)0f else 169f,27f))
    }
    println("PASS production bubble Drawable: symmetric pointer base and exact tip on both edges; adaptive corner radii; place/bounds rebuild; one fill without overlap seam")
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
        ChatInputBubbleGeometry.place(a,b,w,h,12,7,11,28)
    for (count in listOf(1,2,3,8,30)) {
        val height=24 + 54*count + 10*(count-1)
        val p=checkNotNull(place(h=height))
        check(p.above && p.width==228 && p.top>=phone.top+12)
        check(p.height==minOf(height,743)+27)
        check(p.top+p.height-p.tailHeight==plus.top-7)
        check(p.left+p.width<=phone.right-12)
        check(abs(p.left+p.tipX-372f)<.01f) // Point at the actual +, not a rounded-corner inset.
        check(abs(p.left+p.pivotX-372f)<.01f && abs(p.top+p.pivotY-806f)<.01f)
        check(p.tipX==p.pivotX && p.tipY==p.pivotY && p.top+p.tipY==806f)
    }
    val keyboard=checkNotNull(place(a=B(0,24,400,510), b=B(352,452,392,492), h=450))
    check(keyboard.above && keyboard.top==36 && keyboard.height==436 && keyboard.tailHeight==27)
    val floating=checkNotNull(place(b=B(345,580,389,624)))
    check(floating.top+floating.height-floating.tailHeight==573 && floating.top+floating.tipY==602f)
    val left=checkNotNull(place(b=B(5,786,45,826)))
    check(left.left==12 && abs(left.left+left.tipX-25f)<.01f)
    val top=checkNotNull(place(a=B(0,0,400,400), b=B(350,20,390,60)))
    check(!top.above && top.top==40 && top.tailHeight==27 && top.pivotY==0f)
    val landscape=checkNotNull(place(a=B(0,24,800,360), b=B(740,292,784,336), h=380))
    check(landscape.height==278 && landscape.top==36 && landscape.tailHeight==29)
    val largeFont=checkNotNull(place(h=270))
    check(largeFont.height==297)
    val odd=checkNotNull(place(b=B(349,581,390,624)))
    check(odd.left+odd.tipX==369.5f && odd.top+odd.tipY==602.5f)
    check(odd.tipX==odd.pivotX && odd.tipY==odd.pivotY && odd.tailHeight==29)
    // Regression for the supplied screenshot: a near-right pointer used to lean left
    // at its base; both ends must stay on the same + axis while its corner yields.
    for (x in listOf(13f,16f,114f,212f,215f)) {
        val base=checkNotNull(ChatInputBubbleGeometry.tailBase(228f,142f,x,11f,28f))
        check(abs((x-base.halfWidth+x+base.halfWidth)/2-x)<.001f)
        check(base.leftCorner<=x-base.halfWidth && base.rightCorner<=228-x-base.halfWidth)
        check(base.halfWidth>0 && base.leftCorner in 0f..28f && base.rightCorner in 0f..28f)
    }
    check(ChatInputBubbleGeometry.tailBase(228f,142f,212f,11f,28f)!!.rightCorner==5f)
    check(ChatInputBubbleGeometry.tailBase(228f,142f,Float.NaN,11f,28f)==null)
    check(ChatInputBubbleGeometry.tailBase(228f,142f,0f,11f,28f)==null)
    check(place(a=B(0,0,0,100))==null)
    check(place(b=B(0,0,0,10))==null)
    check(place(a=B(0,0,20,20), b=B(1,1,19,19))==null)
    check(place(b=B(500,300,540,340))==null)
    check(place(w=-1)==null && place(h=0)==null)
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
        val p=ChatInputBubbleGeometry.place(a,b,random.nextInt(140,600),random.nextInt(60,3000),margin,gap,11,28)
            ?: return@repeat
        checked++
        val inset=margin.coerceAtMost((minOf(a.width,a.height)-1)/2)
        check(p.width>0 && p.height>p.tailHeight)
        check(p.left>=a.left+inset && p.left+p.width<=a.right-inset)
        check(p.top>=a.top+inset && p.top+p.height<=a.bottom-inset)
        check(p.tipX in 0f..p.width.toFloat())
        check(p.tipX==p.pivotX && p.tipY==p.pivotY)
        check(abs(p.left+p.tipX-(b.left+b.right)/2f)<.01f)
        check(abs(p.top+p.tipY-(b.top+b.bottom)/2f)<.01f)
        check(abs(p.left+p.pivotX-(b.left+b.right)/2f)<.01f)
        check(abs(p.top+p.pivotY-(b.top+b.bottom)/2f)<.01f)
        if (p.above) check(p.top+p.height-p.tailHeight<=b.top-gap)
        else check(p.top+p.tailHeight>=b.bottom+gap)
    }
    check(checked>9000)
    println("PASS bubble geometry: tip/base/pivot on actual button center; odd sizes; symmetric edge tails; 1/2/3/8/30 items; keyboard; floating footer; landscape; large font; $checked randomized placements")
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
