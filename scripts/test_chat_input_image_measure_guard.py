"""Execute production underlay + media guard with a shrinking WRAP_CONTENT media fixture."""
from pathlib import Path
import ast
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
# Reuse the existing controller fixture; execute both production Kotlin sources unchanged.
parsed = ast.parse((root / 'scripts/test_chat_input_underlay.py').read_text())
files = next(ast.literal_eval(node.value) for node in parsed.body
             if isinstance(node, ast.Assign) and any(isinstance(t, ast.Name) and t.id == 'files' for t in node.targets))
files['Main.kt'] = '''package t.mma.hooks.items.backgroundbeauty
import android.view.*
import android.widget.*
import android.graphics.drawable.Drawable
import com.tencent.mm.pluginsdk.ui.chat.*
import com.tencent.mm.ui.chatting.view.MMChattingListView

fun main() {
    val scroll = ChattingScrollLayout()
    val content = ChattingContent().apply { id="bki".hashCode(); layoutParams=LinearLayout.LayoutParams() }
    content.measure(1164,2000); content.layout(0,0,1164,2000)
    val footer=ChatFooter().apply { id="k52".hashCode(); layout(0,2000,1164,2500) }
    val strip=ViewGroup().apply { id="ssr".hashCode(); layout(0,0,1164,171) }; footer.add(strip)
    val list=ViewGroup().apply { layout(0,0,1164,2000) }
    val wrapper=MMChattingListView(list).apply { id="bm6".hashCode() }; wrapper.add(list); content.add(wrapper)
    scroll.add(content); scroll.add(footer)
    val row=ViewGroup().apply { tag=Any(); layout(0,0,1164,600) }; list.add(row)
    val lp=ViewGroup.LayoutParams(-2,-2)
    val image=ImageView().apply { layoutParams=lp; drawable=Drawable(); measuredWidth=326; measuredHeight=600; layout(0,0,326,600) }
    row.add(image)
    // Negative control: ordinary WRAP_CONTENT remeasurement really selects the small preview.
    image.measure(0,0)
    check(image.measuredWidth==135 && image.measuredHeight==300)
    image.measuredWidth=326; image.measuredHeight=600
    val controller=ChatInputMessageUnderlay()
    var observedPin=false
    content.measured={
        observedPin=lp.width==326 && lp.height==600
        image.measure(0,0)
        controller.onContentMeasured(it)
    }
    content.resized={
        image.layout(0,0,image.measuredWidth,image.measuredHeight)
        row.height=image.height
    }
    controller.apply(scroll)
    check(observedPin && image.width==326 && image.height==600 && row.height==600)
    check(lp.width==-2 && lp.height==-2)
    val measurements=content.measureCalls
    repeat(10000) { controller.apply(scroll) }
    check(content.measureCalls==measurements && lp.width==-2 && lp.height==-2)
    // Restoring native content height before layout must preserve the same image too.
    repeat(5) {
        controller.beforeLayout(scroll)
        check(image.measuredWidth==326 && image.measuredHeight==600)
        check(lp.width==-2 && lp.height==-2)
        content.layout(0,0,content.width,content.measuredHeight)
        controller.apply(scroll)
        check(image.width==326 && image.height==600 && row.height==600)
    }
    // Ordinary native remeasure is untouched; no permanent width override is left behind.
    image.desiredWidth=240; image.desiredHeight=480; image.measure(0,0)
    check(image.measuredWidth==240 && image.measuredHeight==480)
    image.layout(0,0,240,480)
    // A fresh image requiring native layout must not be frozen to the previous bitmap size.
    image.drawable=Drawable(); image.isLayoutRequested=true
    image.desiredWidth=280; image.desiredHeight=520
    ImageMeasureGuard.protect(content,list,content.width) { image.measure(0,0) }
    check(image.measuredWidth==280 && image.measuredHeight==520 && lp.width==-2)
    image.isLayoutRequested=false; image.layout(0,0,280,520)
    // Rotation / content width change allows the host to pick a new media size.
    image.desiredWidth=140; image.desiredHeight=260
    ImageMeasureGuard.protect(content,list,720) { image.measure(0,0) }
    check(image.measuredWidth==140 && image.measuredHeight==260)
    image.layout(0,0,140,260)
    // Both axes unwind when binding replaces drawable / row identity during an exception.
    try {
        ImageMeasureGuard.protect(content,list,content.width) {
            check(lp.width==140 && lp.height==260)
            image.drawable=Drawable(); row.tag=Any()
            throw IllegalStateException("synthetic content failure")
        }
        error("Expected content failure")
    } catch (error: IllegalStateException) { check(error.message=="synthetic content failure") }
    check(lp.width==-2 && lp.height==-2)
    // Preserve native replacement LP and a native dimension change on one pinned axis.
    val replacement=ViewGroup.LayoutParams(88,99)
    ImageMeasureGuard.protect(content,list,content.width) { image.layoutParams=replacement }
    check(image.layoutParams===replacement && replacement.width==88 && replacement.height==99)
    check(lp.width==-2 && lp.height==-2)
    image.layoutParams=lp
    ImageMeasureGuard.protect(content,list,content.width) { lp.width=222 }
    check(lp.width==222 && lp.height==-2)
    // Fixed / MATCH_PARENT axes retain native constraints.
    val fixed=ViewGroup.LayoutParams(-1,96); image.layoutParams=fixed
    ImageMeasureGuard.protect(content,list,content.width) { check(fixed.width==-1 && fixed.height==96) }
    check(fixed.width==-1 && fixed.height==96)
    // An unbound row is excluded from stabilization.
    image.layoutParams=ViewGroup.LayoutParams(-2,-2); row.tag=null
    image.desiredWidth=100; image.desiredHeight=200
    ImageMeasureGuard.protect(content,list,content.width) { image.measure(0,0) }
    check(image.measuredWidth==100 && image.measuredHeight==200)
    println("PASS production underlay transaction prevents stable image shrink without shrinking parent row")
    println("PASS native remeasure/new bitmap/rotation/fixed axes/unbound row, LP replacement, partial mutation, exceptions, 10000 idle updates")
}
'''
libs = Path('/tmp/pl-kotlin-libs')
stdlib = next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
with tempfile.TemporaryDirectory() as temp:
    folder = Path(temp)
    for name, text in files.items():
        (folder / name).write_text(text)
    jar = folder / 'test.jar'
    subprocess.run(['java', '-Xmx256m', '-cp', ':'.join(map(str, libs.glob('*.jar'))),
                    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                    '-classpath', str(stdlib), '-d', str(jar), *map(str, folder.glob('*.kt')),
                    str(root/'app/src/main/java/t/mma/hooks/items/backgroundbeauty/ChatInputMessageUnderlay.kt'),
                    str(root/'app/src/main/java/t/mma/hooks/items/backgroundbeauty/ImageMeasureGuard.kt')],
                   check=True, timeout=60)
    subprocess.run(['java', '-cp', f'{jar}:{stdlib}', 't.mma.hooks.items.backgroundbeauty.MainKt'],
                   check=True, timeout=20)
