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

TEST = r'''package t.mma.ui.miuix
import t.mma.ui.miuix.ChatInputBubbleGeometry.Bounds as B
import kotlin.random.Random
import kotlin.math.abs

fun main() {
    val phone=B(0,24,400,850)
    val plus=B(352,786,392,826)
    fun place(a:B=phone, b:B=plus, w:Int=228, h:Int=153) =
        ChatInputBubbleGeometry.place(a,b,w,h,12,7,11,28)
    for (count in listOf(1,2,3,8,30)) {
        val height=35 + 54*count + 10*(count-1)
        val p=checkNotNull(place(h=height))
        check(p.above && p.width==228 && p.top>=phone.top+12)
        check(p.height==minOf(height,743))
        check(p.top+p.height==plus.top-7)
        check(p.left+p.width<=phone.right-12)
        check(abs(p.left+p.tipX-372f)<.01f) // Point at the actual +, not a rounded-corner inset.
        check(abs(p.left+p.pivotX-372f)<.01f && abs(p.top+p.pivotY-806f)<.01f)
    }
    val keyboard=checkNotNull(place(a=B(0,24,400,510), b=B(352,452,392,492), h=450))
    check(keyboard.above && keyboard.top==36 && keyboard.height==409)
    val floating=checkNotNull(place(b=B(345,580,389,624)))
    check(floating.top+floating.height==573)
    val left=checkNotNull(place(b=B(5,786,45,826)))
    check(left.left==12 && abs(left.left+left.tipX-25f)<.01f)
    val top=checkNotNull(place(a=B(0,0,400,400), b=B(350,20,390,60)))
    check(!top.above && top.top==67 && top.pivotY<0)
    val landscape=checkNotNull(place(a=B(0,24,800,360), b=B(740,292,784,336), h=380))
    check(landscape.height==249 && landscape.top==36)
    val largeFont=checkNotNull(place(h=270))
    check(largeFont.height==270)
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
        check(p.width>0 && p.height>11)
        check(p.left>=a.left+margin && p.left+p.width<=a.right-margin)
        check(p.top>=a.top+margin && p.top+p.height<=a.bottom-margin)
        check(p.tipX in 0f..p.width.toFloat())
        check(abs(p.left+p.pivotX-(b.left+b.right)/2f)<.01f)
        check(abs(p.top+p.pivotY-(b.top+b.bottom)/2f)<.01f)
        if (p.above) check(p.top+p.height<=b.top-gap) else check(p.top>=b.bottom+gap)
    }
    check(checked>10000)
    println("PASS bubble geometry: 1/2/3/8/30 items; keyboard; floating footer; left/right; landscape; large font; invalid/offset bounds; $checked randomized placements")
}
'''

with tempfile.TemporaryDirectory(prefix='chat-bubble-geometry-') as directory:
    work = Path(directory)
    test = work / 'Main.kt'
    test.write_text(TEST, encoding='utf-8')
    classes = work / 'classes'
    subprocess.run([JAVA, '-Xmx256m', '-cp', str(LIB / '*'),
                    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                    '-classpath', str(STD), '-d', str(classes), str(SOURCE), str(test)], check=True, timeout=90)
    subprocess.run([JAVA, '-cp', os.pathsep.join(map(str, [classes, STD])),
                    't.mma.ui.miuix.MainKt'], check=True, timeout=30)
