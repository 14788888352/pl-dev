"""Run the production navigation migration and quick-read hit test on the JVM."""
import os
from pathlib import Path
import subprocess
import tempfile

from check_folded_header_sdk import compile_kotlin, write_stubs

SRC = Path(__file__).resolve().parents[1] / 'app/src/main/java/t/mma/hooks/items/custombottombar'
FILES = [SRC / name for name in ('CustomBottomBarSettings.kt', 'NavBarConfig.kt', 'FloatingBottomBarTouchState.kt')]
STUBS = {
    'Prefs.kt': '''package android.content
class SharedPreferences {
    val values = mutableMapOf<String, Any>()
    fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
    fun getInt(key: String, default: Int) = values[key] as? Int ?: default
    fun getString(key: String, default: String?) = values[key] as? String ?: default
    fun getStringSet(key: String, default: Set<String>?) = values[key] as? Set<String> ?: default
    fun edit() = Editor()
    inner class Editor {
        val pending = mutableMapOf<String, Any>()
        fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
        fun putInt(key: String, value: Int) = apply { pending[key] = value }
        fun putString(key: String, value: String) = apply { pending[key] = value }
        fun putStringSet(key: String, value: Set<String>) = apply { pending[key] = value.toSet() }
        fun apply() { values.putAll(pending) }
    }
}
''',
    'Rect.kt': '''package android.graphics
class Rect(var left:Int=0, var top:Int=0, var right:Int=0, var bottom:Int=0)
class RectF(var left:Float, var top:Float, var right:Float, var bottom:Float) {
    constructor(r:Rect): this(r.left.toFloat(),r.top.toFloat(),r.right.toFloat(),r.bottom.toFloat())
    fun contains(x:Float,y:Float) = x >= left && x < right && y >= top && y < bottom
    fun offset(x:Float,y:Float) { left+=x; right+=x; top+=y; bottom+=y }
}
''',
    'View.kt': '''package android.view
import android.graphics.Rect
class View {
    var isAttachedToWindow = true
    var isShown = true
    var alpha = 1f
    var rootView:View = this
    var screen = intArrayOf(0,0)
    var window = intArrayOf(0,0)
    var visible:Rect? = null
    fun getLocationOnScreen(out:IntArray) { screen.copyInto(out) }
    fun getLocationInWindow(out:IntArray) { window.copyInto(out) }
    fun getGlobalVisibleRect(out:Rect):Boolean {
        val r = visible ?: return false
        out.left=r.left; out.top=r.top; out.right=r.right; out.bottom=r.bottom
        return true
    }
}
''',
    'Compose.kt': 'package androidx.compose.runtime\nannotation class Immutable',
    'Icons.kt': 'package androidx.compose.ui.graphics.vector\nclass ImageVector',
    'Coords.kt': '''package androidx.compose.ui.layout
import android.graphics.RectF
class LayoutCoordinates(var badge: RectF, var isAttached:Boolean=true)
fun LayoutCoordinates.boundsInWindow() = badge
''',
    'Session.kt': '''package t.mma.hooks.items.custombottombar
import android.view.View
import androidx.compose.ui.graphics.vector.ImageVector
object NavSymbols {
    val Home=ImageVector(); val FilledHome=ImageVector(); val Contacts=ImageVector(); val FilledContacts=ImageVector()
    val Explore=ImageVector(); val FilledExplore=ImageVector(); val Person=ImageVector(); val FilledPerson=ImageVector()
}
object CustomBottomBarIconStore {
    const val TAB_WECHAT="wechat"; const val TAB_CONTACTS="contacts"; const val TAB_DISCOVER="discover"; const val TAB_ME="me"
}
class NativeTab { val container=View(); val iconBox=View(); val unread=View(); val dot=View() }
class State(var value:Boolean=false, var intValue:Int=0)
class Runtime(var config:NavBarConfig) {
    var enabled=true; var chatVisible=false
    val unreadCountState=State(intValue=7); val recentPageHiddenState=State(); val barScrollHiddenState=State()
}
class NavBarSession(val runtime:Runtime) {
    var editor:Any?=null
    val composeBar=View()
    var barView:View?=composeBar
    val nativeTabs=mutableMapOf(TAB_HOME to NativeTab(), TAB_DISCOVER to NativeTab())
}
''',
}

BEHAVIOR = '''package t.mma.hooks.items.custombottombar
import android.content.SharedPreferences
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import androidx.compose.ui.layout.LayoutCoordinates
import t.mma.hooks.items.custombottombar.FloatingBottomBarSettings as Legacy
import t.mma.hooks.items.custombottombar.CustomBottomBarSettings as Custom

fun main() {
    val custom = SharedPreferences(); val floating = SharedPreferences()
    fun load() = NavBarPrefs.load(custom, floating)
    check(!NavBarPrefs.enabled(custom, floating))
    check(load().visibleTabs == listOf(0,1,2,3) && load().badgeTabs == setOf(0,1,2))
    floating.edit().putBoolean(Legacy.KEY_ENABLE,true).putBoolean(Legacy.KEY_SHOW_BADGES,false)
        .putBoolean(Legacy.KEY_HIDE_LABELS,true).putInt(Legacy.KEY_BLUR_RADIUS,65).apply()
    check(NavBarPrefs.enabled(custom, floating) && load().style == NavBarStyle.LIQUID_GLASS)
    check(load().labelMode == NavLabelMode.ICON && load().badgeTabs.isEmpty() && load().blurRadius == 40)
    floating.edit().putBoolean(Legacy.KEY_GLASS,false).apply()
    check(load().style == NavBarStyle.FLOATING)
    custom.edit().putBoolean(Custom.KEY_ENABLE,true).apply()
    check(load().style == NavBarStyle.NATIVE && load().labelMode == NavLabelMode.ICON_AND_TEXT)
    custom.edit().putBoolean(Custom.KEY_HIDE_BAR,true).putBoolean(Custom.KEY_HIDE_TITLES,true).apply()
    check(load().style == NavBarStyle.HIDDEN && load().labelMode == NavLabelMode.ICON)
    custom.edit().putString("nav_bar_style","?").putString("nav_bar_tab_order","2,-1,2,x,5,1")
        .putStringSet("nav_bar_enabled_tabs",setOf("-1","404","x")).putInt("nav_bar_scale",300).apply()
    check(load().style == NavBarStyle.HIDDEN && load().visibleTabs == listOf(2,1,0,3) && load().scalePercent == 150)
    val base = load().copy(style=NavBarStyle.DOCKED, iconStyle=NavIconStyle.MATERIAL, labelMode=NavLabelMode.TEXT,
        order=listOf(2,3,1,0), enabledTabs=setOf(0,2,3), badgeTabs=setOf(0,2,3,-1), autoHide=true,
        gravityHighlight=true, scalePercent=20, blurRadius=-1, animatePageChange=false).normalized()
    check(base.visibleTabs == listOf(2,3,0) && base.scalePercent == 50 && base.blurRadius == 0)
    check(base.badgeTabs == setOf(0,2,3) && !base.showsBadge(TAB_ME))
    for (style in NavBarStyle.entries) {
        val cfg = base.copy(style=style)
        NavBarPrefs.save(custom, cfg)
        check(load() == cfg)
        floating.edit().putBoolean(Legacy.KEY_ENABLE,false).apply()
        check(NavBarPrefs.enabled(custom, floating) && load() == cfg)
    }
    val runtime=Runtime(base); val session=NavBarSession(runtime); val hit=FloatingBottomBarTouchState(session)
    val view=session.composeBar
    view.screen=intArrayOf(147,940); view.window=intArrayOf(17,700)
    val coords=LayoutCoordinates(RectF(290.5f,710f,310f,730f)); hit.homeBadge=coords
    fun current() = hit.hit(425f,960f)
    for (style in listOf(NavBarStyle.DOCKED, NavBarStyle.FLOATING, NavBarStyle.LIQUID_GLASS)) {
        runtime.config=base.copy(style=style)
        val target=checkNotNull(current())
        check(target.nativeView == null && target.screen.left == 420.5f && target.screen.top == 950f)
        check(hit.hit(420.5f,950f)!=null && hit.hit(440f,960f)==null && hit.hit(425f,970f)==null)
        check(hit.hit(295f,720f)==null && hit.hit(160f,960f)==null) // window-local and old first tab
        runtime.barScrollHiddenState.value=true
        check((current()==null) == (style!=NavBarStyle.DOCKED))
        runtime.config=runtime.config.copy(autoHide=false); check(current()!=null)
        runtime.barScrollHiddenState.value=false
    }
    for (cfg in listOf(base.copy(style=NavBarStyle.HIDDEN), base.copy(enabledTabs=setOf(2,3)), base.copy(badgeTabs=setOf(2)))) {
        runtime.config=cfg; check(current()==null)
    }
    runtime.config=base
    session.editor=Any(); check(current()==null); session.editor=null
    runtime.chatVisible=true; check(current()==null); runtime.chatVisible=false
    runtime.enabled=false; check(current()==null); runtime.enabled=true
    runtime.recentPageHiddenState.value=true; check(current()==null); runtime.recentPageHiddenState.value=false
    runtime.unreadCountState.intValue=0; check(current()==null); runtime.unreadCountState.intValue=1
    view.isAttachedToWindow=false; check(current()==null); view.isAttachedToWindow=true
    view.isShown=false; check(current()==null); view.isShown=true
    view.alpha=0f; check(current()==null); view.alpha=1f
    coords.isAttached=false; check(current()==null); coords.isAttached=true
    coords.badge=RectF(310f,710f,335f,730f); check(current()==null && hit.hit(450f,960f)!=null)
    session.barView=null; check(hit.hit(450f,960f)==null)
    runtime.config=base.copy(style=NavBarStyle.NATIVE)
    session.barView=View().apply { rootView=View().apply { screen=intArrayOf(130,240) } }
    val home=session.nativeTabs.getValue(TAB_HOME)
    session.nativeTabs.getValue(TAB_DISCOVER).unread.visible=Rect(20,710,40,730)
    home.unread.visible=Rect(290,710,310,730); home.dot.visible=Rect(312,710,322,720)
    check(current()?.nativeView === home.unread && hit.hit(160f,960f)==null)
    check(hit.hit(444f,955f)?.nativeView === home.dot && hit.hit(295f,720f)==null)
    home.iconBox.alpha=0f; check(current()==null); home.iconBox.alpha=1f
    home.container.alpha=0f; check(current()==null); home.container.alpha=1f
    home.unread.isShown=false; check(current()==null); home.unread.isShown=true
    home.unread.visible=null; check(current()==null)
    hit.clear(); check(hit.homeBadge==null && hit.hit(444f,955f)==null)
    println("PASS navigation 1970: legacy preferences, five styles, reordered badges, split screen, chat/editor and release")
}
'''


def main():
    with tempfile.TemporaryDirectory(prefix='nav-1970-') as folder:
        temp = Path(folder)
        stubs = write_stubs(temp, {**STUBS, 'Behavior.kt': BEHAVIOR})
        java, stdlib, classes = compile_kotlin(temp, [*FILES, *stubs])
        subprocess.run([java, '-cp', os.pathsep.join(map(str, [classes, stdlib])),
                        't.mma.hooks.items.custombottombar.BehaviorKt'], check=True, timeout=30)


if __name__ == '__main__':
    main()
