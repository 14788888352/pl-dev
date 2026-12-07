#!/usr/bin/env python3
"""Execute exact production Capsule recovery/binding/restore methods on the remote JVM."""
from pathlib import Path
import argparse, os, subprocess, tempfile


def build_code(s):
    def block(a,b): return s[s.index(a):s.index(b,s.index(a))]
    recovery=block('    // Ownership survives', '    private fun findVerifiedMore')
    lifecycle=block('    private fun releaseSafely(', '    private fun collectMenuActions')
    ancestor=block('    private fun clickableAncestor(', '    private fun dp(')
    return r'''
object Gravity {const val TOP=48}
open class LP(var width:Int=-1,var height:Int=56)
object FrameLayout {class LayoutParams(w:Int,h:Int,val gravity:Int):LP(w,h)}
open class View {
 companion object {const val VISIBLE=0;const val GONE=8;const val IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS=4}
 var parent:ViewGroup?=null; var visibility=VISIBLE;var alpha=1f;var importantForAccessibility=0
 var isEnabled=true;var isClickable=true;var height=56;var isLayoutRequested=false;var requests=0;var writes=0;var clicks=0
 var layoutParams:LP=LP(); set(v){field=v;writes++;isLayoutRequested=true}
 var listener:((View)->Unit)?=null
 fun setOnClickListener(x:((View)->Unit)?){listener=x;isClickable=x!=null}
 fun performClick(){clicks++;listener?.invoke(this)}
 fun requestLayout(){requests++;isLayoutRequested=true}
 fun bringToFront(){val p=parent?:return;p.children.remove(this);p.children.add(this);p.orderingWrites++;p.requestLayout()}
}
open class ViewGroup:View(){
 val children=mutableListOf<View>();val childCount get()=children.size;var adds=0;var orderingWrites=0;var background:Any?=Any()
 fun getChildAt(i:Int)=children[i]
 fun addView(v:View,lp:LP=LP()){check(v.parent==null);children.add(v);v.parent=this;v.layoutParams=lp;adds++}
 fun removeView(v:View){children.remove(v);if(v.parent===this)v.parent=null}
 fun removeAllViews(){children.toList().forEach(::removeView)}
}
class ChildState(val alpha:Float,val accessibility:Int)
class State {val row=ViewGroup();val title=View();val back=View();val more=View();val center=View()
 val surfaces=arrayOf(back,center,more);val baseHeight=56;val originalHeight=56;val background=Any()
 val hidden=linkedMapOf<View,ChildState>();var backTarget:View?=null;var moreTarget:View?=null;var titleTarget:View?=null
 var backRoot:View?=null;var moreRoot:View?=null;var titleRoot:View?=null
}
object FloatingChatHeaderShadow {fun restore(v:View){};fun releaseOverflow(v:View){}}
object FloatingChatCardVisuals {fun releasePresentation(v:View){}}
object HLog {fun e(s:String,t:Throwable){}}
class Capsule {val states=linkedMapOf<ViewGroup,State>();var closed=false;var hostVersionName:String?="8.0.78";val resourceIds=mutableMapOf<Int,Int>()
 var shadows=0
 fun applyShadows(header:ViewGroup,state:State,strength:Int){shadows++}
 fun recover(h:ViewGroup,excluded:View?=null)=fail(h,50,excluded)
 fun bind(h:ViewGroup,s:State,b:View,m:View,t:View)=bindTargets(h,s,b,m,t)
 // Production successful apply uses this exact helper after binding/appearance.
 fun applyHidden(h:ViewGroup,s:State,excluded:View?)=hideNativeChildren(h,s,excluded)
'''+recovery+lifecycle+ancestor+r'''
}
fun main(){
 val c=Capsule();val h=ViewGroup();val s=State();c.states[h]=s
 val native=ViewGroup();native.alpha=.6f;native.importantForAccessibility=2;h.addView(native)
 val back=View();val more=View();val title=View();native.addView(back);native.addView(more);native.addView(title)
 c.bind(h,s,back,more,title);s.back.performClick();check(back.clicks==1)
 val stats=View();h.addView(stats);check(c.recover(h,stats));check(h.adds==3&&s.row.parent===h)
 check(native.alpha==0f&&stats.alpha==1f&&stats.importantForAccessibility==0)
 native.alpha=1f;check(c.needsRecovery(h));c.recover(h,stats);check(native.alpha==0f)
 native.importantForAccessibility=0;check(c.needsRecovery(h));c.recover(h,stats);check(native.importantForAccessibility==4)
 h.background=Any();check(c.needsRecovery(h));c.recover(h,stats);check(h.background==null)
 val adds=h.adds;val writes=s.row.writes;repeat(120){check(!c.needsRecovery(h));check(c.recover(h,stats))}
 check(h.adds==adds&&s.row.writes==writes)
 // Surface puts statistics last; both success and fail must preserve this order.
 stats.bringToFront();h.isLayoutRequested=false
 val ordering=h.orderingWrites;val layoutRequests=h.requests
 repeat(120){
  c.applyHidden(h,s,stats);if(h.getChildAt(h.childCount-1)!==stats)stats.bringToFront()
  check(c.recover(h,stats));if(h.getChildAt(h.childCount-1)!==stats)stats.bringToFront()
 }
 check(h.getChildAt(h.childCount-1)===stats&&h.orderingWrites==ordering&&h.requests==layoutRequests)
 check(!h.isLayoutRequested&&h.adds==adds&&s.row.writes==writes)
 h.removeAllViews();s.row.visibility=View.GONE;s.row.alpha=0f;s.row.height=0;s.row.layoutParams=LP(-1,0)
 val replacement=ViewGroup();replacement.alpha=.8f;replacement.importantForAccessibility=1;h.addView(replacement);h.addView(stats)
 check(c.hasPresentation(h)&&c.needsRecovery(h));check(c.recover(h,stats));check(c.states[h]===s)
 check(s.row.parent===h&&s.row.alpha==1f&&s.row.visibility==View.VISIBLE&&s.row.layoutParams.height==56)
 check(replacement.alpha==0f&&stats.alpha==1f)
 check(s.backTarget==null&&s.moreTarget==null&&s.titleTarget==null)
 check(!s.back.isClickable&&!s.more.isClickable&&!s.center.isClickable)
 val before=back.clicks;s.back.performClick();check(back.clicks==before)
 val b2=View();val m2=View();val t2=View();replacement.addView(b2);replacement.addView(m2);replacement.addView(t2)
 c.bind(h,s,b2,m2,t2);s.back.performClick();s.more.performClick();s.center.performClick()
 check(b2.clicks==1&&m2.clicks==1&&t2.clicks==1)
 replacement.removeView(b2);check(c.needsRecovery(h));s.back.performClick();check(b2.clicks==1)
 c.recover(h,stats);check(!s.back.isClickable)
 s.row.height=0;s.row.isLayoutRequested=false;check(c.needsRecovery(h));c.recover(h,stats);val requests=s.row.requests
 repeat(120){check(!c.needsRecovery(h));c.recover(h,stats)};check(s.row.requests==requests)
 // Exclusion that was previously owned is returned before statistics paints it.
 s.hidden[stats]=ChildState(.7f,3);stats.alpha=0f;stats.importantForAccessibility=4;c.recover(h,stats)
 check(stats.alpha==.7f&&stats.importantForAccessibility==3&&!s.hidden.containsKey(stats))
 c.restore(h);check(!c.hasPresentation(h)&&!c.needsRecovery(h)&&!c.recover(h,stats))
 check(native.alpha==.6f&&native.importantForAccessibility==2&&replacement.alpha==.8f&&replacement.importantForAccessibility==1)
 check(s.row.parent==null&&s.backTarget==null&&s.moreTarget==null&&s.titleTarget==null)
 val c2=Capsule();val s2=State();c2.states[h]=s2;c2.recover(h);c2.destroy();check(c2.closed&&!c2.recover(h)&&!c2.hasPresentation(h));c2.destroy()
 println("PASS production Capsule: native replacement; same row reattach; alpha/GONE/height; stable 120 frames; stale click guard/rebind; statistics exclusion; restore/destroy")
}
'''


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--kotlin-lib',type=Path,default=Path('/tmp/pl-kotlin-libs'))
    parser.add_argument('--emit-only',type=Path)
    args=parser.parse_args()
    repo=Path(__file__).resolve().parents[1]
    s=(repo/'app/src/main/java/t/mma/hooks/items/floatingchat/FloatingChatHeaderCapsule.kt').read_text(encoding='utf-8')
    assert 'if (!repairPresentation(header, state)) return false' in s
    assert 'bindTargets(header, state, nativeBack, nativeMore, nativeTitle)' in s
    assert 'return fail(header, shadowStrength, excluded)' in s
    code=build_code(s)
    if args.emit_only:
        args.emit_only.write_text(code,encoding='utf-8');return
    libs=args.kotlin_lib;std=next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
    with tempfile.TemporaryDirectory(prefix='capsule-recovery-') as td:
        out=Path(td);source=out/'Test.kt';source.write_text(code,encoding='utf-8');target=out/'test.jar'
        subprocess.run(['java','-Xmx256m','-cp',os.pathsep.join(map(str,libs.glob('*.jar'))),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(target),str(source)],check=True,timeout=90)
        subprocess.run(['java','-cp',str(target)+os.pathsep+str(std),'TestKt'],check=True,timeout=30)

if __name__=='__main__':main()
