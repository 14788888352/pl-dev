"""Execute production dismissal/touch handlers with deterministic JVM UI doubles.

Tests callback order and cleanup, not Android drawing, actual IME or vsync.
"""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'app/src/main/java/t/mma/ui/miuix/ChatInputBubbleMenu.kt'
LIB = Path(os.environ.get('PL_KOTLIN_LIBS', os.environ.get('KOTLIN_LIB_DIR', '/tmp/pl-kotlin-libs')))
STD = next(LIB.glob('kotlin-stdlib-[0-9]*.jar'))
JAVA = os.environ.get('JAVA') or shutil.which('java')
source = SOURCE.read_text(encoding='utf-8')


def block(text, start):
    first = text.index(start)
    opening = text.index('{', first)
    level = 1
    at = opening + 1
    while level:
        level += (text[at] == '{') - (text[at] == '}')
        at += 1
    return text[first:at]


session = source[source.index('        private fun dismiss('):source.index('    private class MenuOverlay(')]
session = session[:session.rfind('    }')]
overlay = block(source, '    private class MenuOverlay(').replace('private class MenuOverlay', 'class MenuOverlay', 1)

# Verify the tested callback receives the original validated touch View, after scripts,
# and that viewport/shape/measurement ownership did not drift to guessed coordinates.
hook = (ROOT / 'app/src/main/java/t/mma/hooks/items/script/ScriptSendButtonHook.kt').read_text(encoding='utf-8')
assert 'if (!scriptHandled && verifiedModuleFooter === footer)' in hook
assert 'dispatchLongPressHandlers(state.target, footer, view)' in hook
assert 'entry.handler.onLongPress(target, footer, anchor)' in hook
for required in ('anchor::getLocationOnScreen', 'root::getLocationOnScreen', 'getWindowVisibleDisplayFrame',
                 'WindowInsets.Type.ime()', 'scroll.measure(', 'ScrollView(activity)',
                 'body.pivotX = placement.pivotX', 'body.pivotY = placement.pivotY',
                 'skin.place(placement.above, placement.tipX, placement.tipY, placement.tailHeight.toFloat())', 'shape.cubicTo(',
                 'if (Build.VERSION.SDK_INT < 33) root.requestFocus()'):
    assert required in source, required
assert 'showSoftInput' not in source and 'hideSoftInput' not in source

TEST = r'''package t.mma.ui.miuix
import java.lang.ref.WeakReference

object Build { object VERSION { var SDK_INT=36 } }
class AccelerateInterpolator
class Context
open class View {
    var isAttachedToWindow=true; var isShown=true; var parent:Any?=null
    var focused=true; var focusCalls=0; var listeners=1
    fun hasFocus()=focused
    fun requestFocus():Boolean { focusCalls++; return true }
    fun removeOnAttachStateChangeListener(listener:Any) { listeners-- }
    interface OnAttachStateChangeListener {
        fun onViewAttachedToWindow(view:View)
        fun onViewDetachedFromWindow(view:View)
    }
}
open class ViewGroup:View() {
    val frames=mutableListOf<()->Unit>()
    fun removeView(v:View) { check(v.parent===this); v.parent=null }
    fun postOnAnimation(action:()->Unit) { frames+=action }
    fun frame() { frames.toList().also { frames.clear() }.forEach { it() } }
}
class Observer {
    var isAlive=true; var removals=0
    fun removeOnGlobalLayoutListener(v:Any) { removals++ }
    fun removeOnPreDrawListener(v:Any) { removals++ }
    fun removeOnWindowFocusChangeListener(v:Any) { removals++ }
}
class Back { var removed=0; fun unregisterOnBackInvokedCallback(v:Any) { removed++ } }
class Activity { var isFinishing=false; var isDestroyed=false; val onBackInvokedDispatcher=Back() }
class Animator {
    var end:(()->Unit)?=null; var running=false; var starts=0
    fun cancel() { if(running) { running=false; val old=end; end=null; old?.invoke() } }
    fun alpha(v:Float)=this
    fun scaleX(v:Float)=this
    fun scaleY(v:Float)=this
    fun setDuration(v:Long)=this
    fun setInterpolator(v:Any)=this
    fun withEndAction(action:()->Unit)=apply { end=action }
    fun start() { running=true; starts++ }
    fun complete() { running=false; val action=end; end=null; action?.invoke() }
}
class Body { val animation=Animator(); fun animate()=animation }
interface Handle { fun isShowing():Boolean; fun close() }
class Session(start:Boolean=true):Handle,View.OnAttachStateChangeListener {
    val activity=Activity(); val decor=ViewGroup(); val anchor=View()
    val root=View().apply { parent=decor }; val body=Body(); val focus=View()
    val oldFocus=WeakReference(focus); val watched=Observer()
    var observer:Observer?=watched; var back:Any?=Any()
    val layout=Any(); val draw=Any(); val windowFocus=Any()
    var closed=false; var exiting=false; var started=start; var selected:Int?=null
    val events=mutableListOf<String>()
    val onDismiss:()->Unit = { check(root.parent==null); events+="dismiss" }
    val onCancel:()->Unit = { events+="cancel" }
    val onSelected:(Int)->Unit = { check(root.parent==null); events+="select:$it" }
    fun outside()=dismiss()
    fun choose(index:Int)=dismiss(index)
    // Production below.
''' + session + r'''
}
open class FrameLayout(context:Context):ViewGroup() {
    var touchCalls=0; var keyCalls=0; var preImeCalls=0
    open fun dispatchTouchEvent(event:MotionEvent):Boolean { touchCalls++; return true }
    open fun dispatchKeyEvent(event:KeyEvent):Boolean { keyCalls++; return false }
    open fun onKeyPreIme(code:Int,event:KeyEvent):Boolean { preImeCalls++; return false }
}
class MotionEvent(val actionMasked:Int) { companion object {
    const val ACTION_DOWN=0; const val ACTION_UP=1; const val ACTION_MOVE=2; const val ACTION_CANCEL=3
} }
class KeyEvent(val keyCode:Int,val action:Int,val isCanceled:Boolean=false) { companion object {
    const val KEYCODE_BACK=4; const val KEYCODE_ESCAPE=111; const val ACTION_UP=1; const val ACTION_DOWN=0
} }
''' + overlay + r'''
fun main() {
    fun cleaned(s:Session) {
        check(!s.isShowing() && s.root.parent==null && s.observer==null && s.back==null)
        check(s.anchor.listeners==0 && s.root.listeners==0 && s.watched.removals==3)
        check(s.activity.onBackInvokedDispatcher.removed==1)
    }
    for (selected in listOf<Int?>(null,0,7)) {
        val s=Session()
        if(selected==null) s.outside() else s.choose(selected)
        check(s.isShowing() && s.events.isEmpty() && s.body.animation.starts==1)
        s.choose(99); s.outside(); check(s.body.animation.starts==1)
        s.body.animation.complete(); cleaned(s)
        check(s.events==if(selected==null) listOf("dismiss","cancel") else listOf("dismiss"))
        s.decor.frame()
        check(s.events==if(selected==null) listOf("dismiss","cancel") else listOf("dismiss","select:$selected"))
        s.close(); s.body.animation.complete(); s.decor.frame()
        check(s.events.size==2 && s.focus.focusCalls==1)
    }
    for (reason in 0..3) {
        val s=Session(); s.choose(1)
        when(reason) {
            0 -> s.close()
            1 -> s.onViewDetachedFromWindow(s.anchor)
            2 -> s.onViewDetachedFromWindow(s.root)
            3 -> { s.activity.isDestroyed=true; s.close() }
        }
        s.body.animation.complete(); s.decor.frame(); cleaned(s)
        check(s.events==listOf("dismiss","cancel")) // Cancellation never sends, even if Animator.cancel runs its end action.
    }
    val pending=Session(); pending.choose(0); pending.body.animation.complete()
    pending.activity.isFinishing=true; pending.decor.frame()
    check(pending.events==listOf("dismiss","cancel"))
    val hidden=Session(false); hidden.outside(); cleaned(hidden)
    check(hidden.events==listOf("dismiss","cancel") && hidden.body.animation.starts==0)
    val editor=Session(); editor.root.focused=false; editor.close(); check(editor.focus.focusCalls==0)
    val detachedFocus=Session(); detachedFocus.focus.isAttachedToWindow=false
    detachedFocus.close(); check(detachedFocus.focus.focusCalls==0)

    var dismissed=0; val overlay=MenuOverlay(Context()) { dismissed++ }
    for(action in listOf(MotionEvent.ACTION_MOVE,MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL))
        check(overlay.dispatchTouchEvent(MotionEvent(action)))
    check(overlay.touchCalls==0) // Activating long-press tail cannot tap/dismiss the new layer.
    overlay.dispatchTouchEvent(MotionEvent(MotionEvent.ACTION_DOWN))
    overlay.dispatchTouchEvent(MotionEvent(MotionEvent.ACTION_MOVE))
    overlay.dispatchTouchEvent(MotionEvent(MotionEvent.ACTION_UP))
    check(overlay.touchCalls==3)
    overlay.dispatchTouchEvent(MotionEvent(MotionEvent.ACTION_UP)); check(overlay.touchCalls==3)
    check(overlay.dispatchKeyEvent(KeyEvent(KeyEvent.KEYCODE_BACK,KeyEvent.ACTION_DOWN)))
    check(dismissed==0)
    check(overlay.onKeyPreIme(KeyEvent.KEYCODE_BACK,KeyEvent(KeyEvent.KEYCODE_BACK,KeyEvent.ACTION_UP)))
    check(dismissed==1)
    overlay.dispatchKeyEvent(KeyEvent(KeyEvent.KEYCODE_ESCAPE,KeyEvent.ACTION_UP,true)); check(dismissed==1)
    overlay.dispatchKeyEvent(KeyEvent(KeyEvent.KEYCODE_ESCAPE,KeyEvent.ACTION_UP)); check(dismissed==2)
    check(!overlay.dispatchKeyEvent(KeyEvent(42,KeyEvent.ACTION_UP)) && overlay.keyCalls==1)
    println("PASS bubble lifecycle: animated select/outside; duplicate taps; unmount then next frame; cancellation/detach/destroy; cancel end-action reentry; focus; stale long-press UP; back/pre-IME/escape")
}
'''
with tempfile.TemporaryDirectory(prefix='chat-bubble-lifecycle-') as directory:
    work = Path(directory)
    test = work / 'Main.kt'
    test.write_text(TEST, encoding='utf-8')
    classes = work / 'classes'
    subprocess.run([JAVA, '-Xmx256m', '-cp', str(LIB / '*'),
                    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                    '-classpath', str(STD), '-d', str(classes), str(test)], check=True, timeout=90)
    subprocess.run([JAVA, '-cp', os.pathsep.join(map(str, [classes, STD])),
                    't.mma.ui.miuix.MainKt'], check=True, timeout=30)
