"""Execute production PageScaffold body with a measured-slot layout model; no device/Gradle."""
from pathlib import Path
import os,subprocess,tempfile,sys
repo=Path(__file__).resolve().parents[1]
s=(repo/'app/src/main/java/t/mma/ui/miuix/MiuixSettingsPagePart20.kt').read_text(encoding='utf-8')
theme=(repo/'app/src/main/java/t/mma/ui/miuix/MiuixSettingsPagePart02.kt').read_text(encoding='utf-8')
reference=(repo/'app/src/main/java/t/mma/ui/miuix/Reference1970.kt').read_text(encoding='utf-8')
a=s.index('public fun PageScaffold(');b=s.index('@Composable\npublic fun SettingsCard',a)
body=s[a:b].replace('@Composable ', '')
# Miuix 0.8.8 uses secondary for the enabled unchecked track; map every Miuix
# switch to the neutral surface palette and retain primary only for checked.
colors_at=theme.index('internal fun HchatSwitchColors()')
colors_end=theme.index('@OptIn(ExperimentalAnimationApi::class)',colors_at)
switch_colors=theme[colors_at:colors_end]
for token in (
    'checkedTrackColor = MiuixTheme.colorScheme.primary',
    'uncheckedTrackColor = MiuixTheme.colorScheme.surfaceContainerHighest',
    'disabledCheckedTrackColor = MiuixTheme.colorScheme.primary.copy(alpha = 0.38f)',
    'disabledUncheckedTrackColor = MiuixTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f)',
):
    assert token in switch_colors, token
assert 'uncheckedThumbColor = MiuixTheme.colorScheme.outline' in switch_colors
assert 'disabledUncheckedThumbColor = MiuixTheme.colorScheme.outline.copy(alpha = 0.38f)' in switch_colors
assert 'checkedThumbColor = MiuixTheme.colorScheme.onPrimary' in switch_colors
assert 'disabledCheckedThumbColor = MiuixTheme.colorScheme.onPrimary.copy(alpha = 0.38f)' in switch_colors
assert 'checkedTrackColor = colors.primary' in reference
assert 'uncheckedTrackColor = colors.surfaceContainerHighest' in reference

# All Miuix Switch call sites must use the shared light/dark/disabled palette.
import re
def switch_calls(text):
    for match in re.finditer(r'\bSwitch\s*\(', text):
        depth=1; pos=match.end()
        while depth and pos<len(text):
            if text[pos]=='(': depth+=1
            elif text[pos]==')': depth-=1
            pos+=1
        yield text[match.start():pos]
miuix_root=repo/'app/src/main/java'
miuix_switch_count=0
for path in miuix_root.rglob('*.kt'):
 text=path.read_text(encoding='utf-8')
 if 'import top.yukonga.miuix.kmp.basic.Switch' not in text: continue
 for call in switch_calls(text):
  miuix_switch_count+=1
  assert 'colors = HchatSwitchColors()' in call, f'{path}: Miuix Switch lacks Hchat colors'
assert miuix_switch_count>=6, miuix_switch_count

# A disabled SwitchRow blocks row taps, component taps and thumb dragging.
row_start=s.index('public fun SwitchRow(\n    checked: Boolean')
row_end=s.index('@Composable\ninternal fun OptionRow',row_start)
controlled_row=s[row_start:row_end]
assert 'if (enabled) {\n                Modifier.clickable' in controlled_row
assert 'enabled = enabled' in controlled_row
assert 'onCheckedChange = { if (enabled) onCheckedChange(it) }' in controlled_row

# The preference-backed row changes Compose state before writing preferences.
prefs_start=s.index('public fun SwitchRow(\n    sp: SharedPreferences')
prefs_end=s.index('@Composable\npublic fun SwitchRow(\n    checked: Boolean',prefs_start)
prefs_row=s[prefs_start:prefs_end]
assert prefs_row.index('checked = !checked') < prefs_row.index('sp.edit().putBoolean(key, checked).apply()')
assert prefs_row.index('checked = it') < prefs_row.index('sp.edit().putBoolean(key, it).apply()')

# Main settings update Compose state before persisting the preference value.
main_start=theme.index('internal fun MainSettingsPage(')
main_page=theme[main_start:]
assert main_page.index('floatingNav = it') < main_page.index('putBoolean(KEY_FLOATING_NAV, it)')
assert main_page.index('glassNav = it') < main_page.index('putBoolean(KEY_GLASS_NAV, it)')
if '--source-only' in sys.argv:
    print('PASS: settings switch colors, disabled semantics, direct Miuix call sites, Reference1970 palette, and immediate preference state')
    raise SystemExit(0)
# The production body must use the real scaffold slot, not an unmeasured outer overlay.
assert 'bottomBar = {}' not in body
assert '.align(Alignment.BottomCenter)' not in body
# Glass consumers cannot be descendants of the backdrop capture modifier.
scaffold_at=body.index('top.yukonga.miuix.kmp.basic.Scaffold(')
content_at=body.index('content = { padding ->', scaffold_at)
capture_at=body.index('.layerBackdrop(backdrop)')
assert capture_at > content_at
assert '.layerBackdrop(backdrop)' not in body[:scaffold_at]
assert body.count('.layerBackdrop(backdrop)') == 1
# Modifier order matters: background must be drawn inside the captured layer.
surface_at = body.index('.background(MiuixTheme.colorScheme.background)', capture_at)
assert capture_at < surface_at < body.index('content(', capture_at)

lib=Path(os.environ.get('KOTLIN_LIB_DIR','/tmp/pl-kotlin-libs'));std=next(lib.glob('kotlin-stdlib-[0-9]*.jar'))
code='''package check
class Dp(val value:Float){operator fun compareTo(other:Dp)=value.compareTo(other.value);operator fun plus(other:Dp)=Dp(value+other.value)}
val Int.dp get()=Dp(toFloat())
class PaddingValues(val top:Dp=0.dp,val bottom:Dp=0.dp){fun calculateTopPadding()=top;fun calculateBottomPadding()=bottom}
interface RowScope
class Backdrop
class ScrollBehavior
object Modifier {fun fillMaxSize()=this;fun fillMaxWidth()=this;fun background(v:Any)=this;fun layerBackdrop(v:Any)=this
 fun padding(bottom:Dp):Modifier {Measured.padding=bottom.value;return this}
 fun size(v:Dp)=this;fun responsiveTap(onClick:()->Unit)=this}
object Measured {var padding=0f;var bar=0f;var nav=0f;var gap=0f;var top=0f}
object MiuixTheme {object colorScheme{val background=0;val onSurface=0}}
fun RegisterSettingsBackHandler(v:(()->Unit)?){ }
fun rememberGraphicsLayer()=0
fun rememberLayerBackdrop(v:Any)=Backdrop()
fun navigationButtonBottomInset()=Dp(Measured.nav)
val NAVIGATION_BUTTON_EXTRA_GAP get()=Dp(Measured.gap)
fun Box(modifier:Modifier,contentAlignment:Any?=null,content:()->Unit){content()}
object Alignment{val Center=0}
fun WindowInsets(a:Int,b:Int,c:Int,d:Int)=0
fun TopAppBar(title:String,largeTitle:String,scrollBehavior:ScrollBehavior,navigationIcon:()->Unit,actions:RowScope.()->Unit,defaultWindowInsetsPadding:Boolean){}
object NavIcons{val Back=0}
object ColorFilter{fun tint(v:Int)=0}
fun Image(imageVector:Int,contentDescription:String,colorFilter:Int,modifier:Modifier){}
'''+body+'''
fun main(){
 for(bar in listOf(48f,68f,110f,164f))for(nav in listOf(0f,24f,48f)){
  Measured.bar=bar;Measured.nav=nav;Measured.gap=if(nav>0)8f else 0f
  var bottom=-1f
  PageScaffold("title","title",ScrollBehavior(),bottomBar={}){bottom=it.calculateBottomPadding().value}
  check(bottom==bar+nav+Measured.gap){"Measured bar missing or insets duplicated: $bottom"}
  // Scroll to end: final item's bottom must lie above the measured bar plus 12dp gap.
  val viewport=800f;val lastBottom=viewport-bottom-12f
  check(lastBottom<=viewport-bar-nav-Measured.gap-12f)
  Measured.bar=0f
  PageScaffold("title","title",ScrollBehavior()){bottom=it.calculateBottomPadding().value}
  check(bottom==nav+Measured.gap){"No-bar page reserves phantom bar"}
 }
 println("PASS: production PageScaffold measured bottom slot, variable bar/font sizes, navigation insets, absent bar; no duplicated avoidance")
}
'''
scaffold='''package top.yukonga.miuix.kmp.basic
import check.*
fun Scaffold(topBar:()->Unit,bottomBar:()->Unit,contentWindowInsets:Int,content:(PaddingValues)->Unit){
 Measured.padding=0f
 bottomBar()
 content(PaddingValues(top=32.dp,bottom=Dp(Measured.bar+Measured.padding)))
}
'''
with tempfile.TemporaryDirectory() as td:
 p=Path(td);(p/'Check.kt').write_text(code);(p/'Scaffold.kt').write_text(scaffold)
 classes=p/'classes';classes.mkdir()
 subprocess.run(['java','-Xmx256m','-cp',str(lib/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(classes),str(p/'Check.kt'),str(p/'Scaffold.kt')],check=True,timeout=60)
 subprocess.run(['java','-cp',os.pathsep.join(map(str,[classes,std])),'check.CheckKt'],check=True,timeout=15)
# Verify every lazy-list page in the new-feature UI family consumes measured bottom padding.
family=['DynamicBadge','MessageMenuExtension','HomeExtension','HomeSidePanel','HomeTextColor','CustomBottomBar','ChatToolbar','MentionExtension','AutoCache','StepMultiplier','MonetEngine','ConversationAnalysis']
for name in family:
 path=repo/'app/src/main/java/t/mma/ui/miuix'/f'{name}MiuixPage.kt'
 text=path.read_text(encoding='utf-8')
 if name=='CustomBottomBar':
  # The editor is a bounded modal, not a PageScaffold with a bottom slot.
  assert 'Reference1970Page(' in text and 'PageScaffold(' not in text,path
  modal=(path.parent/'Reference1970.kt').read_text(encoding='utf-8').split('internal fun Reference1970Card(')[0]
  assert 'windowInsetsPadding(WindowInsets.safeDrawing).imePadding()' in modal
  assert '.heightIn(max = maxHeight' in modal and '.weight(1f, fill = false).verticalScroll(' in modal
  assert modal.index('verticalScroll(')<modal.index('Text("关闭"') and 'onClick = onBack' in modal
  continue
 assert 'calculateBottomPadding()' in text, path
 assert 'calculateBottomPadding() + 84.dp' not in text and 'calculateBottomPadding()+84.dp' not in text,path
print('PASS: new-feature list pages use shared measured bottom padding')
