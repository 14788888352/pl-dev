package t.mma.ui.miuix

import android.content.Context
import kotlin.reflect.KProperty
import t.mma.hooks.items.chatinputmenu.ChatInputMenuSettings as Settings
import t.mma.preferences.HchatStorage

// Compose and UI are deterministic doubles; the entire settings-page function is production.
class UiState<T>(var value:T)
operator fun <T> UiState<T>.getValue(owner:Any?, property:KProperty<*>):T = value
operator fun <T> UiState<T>.setValue(owner:Any?, property:KProperty<*>, value:T) { this.value=value }
fun <T> mutableStateOf(value:T) = UiState(value)
fun <T> remember(vararg keys:Any?, calculation:()->T):T = SettingsUi.remember(calculation)
class FeatureSettingsProvider { fun title()="聊天输入栏菜单" }
class MiuixScrollBehavior { val nestedScrollConnection=Any() }
object Modifier {
    fun fillMaxSize()=this
    fun nestedScroll(connection:Any)=this
}
val Int.dp get()=this
class PaddingValues(val top:Int=0,val bottom:Int=0) {
    fun calculateTopPadding()=top
    fun calculateBottomPadding()=bottom
}
class LazyItems { fun item(content:()->Unit)=content() }
fun LazyColumn(modifier:Modifier,contentPadding:PaddingValues,content:LazyItems.()->Unit) {
    check(contentPadding.bottom==84 && contentPadding.top==40)
    LazyItems().content()
}
fun SmallTitle(text:String) {}
fun PageScaffold(title:String,largeTitle:String,scrollBehavior:MiuixScrollBehavior,onBack:()->Unit,
                 bottomBar:()->Unit,content:(PaddingValues)->Unit) {
    SettingsUi.back=onBack
    bottomBar();content(PaddingValues(32,72))
}
fun BottomActionBar(primaryText:String,onPrimaryClick:()->Unit,secondaryText:String,onSecondaryClick:()->Unit,
                    middleText:String,onMiddleClick:()->Unit) {
    check(primaryText=="保存" && secondaryText=="重置" && middleText=="取消")
    SettingsUi.save=onPrimaryClick;SettingsUi.reset=onSecondaryClick;SettingsUi.cancel=onMiddleClick
}
fun SettingsCard(content:()->Unit)=content()
fun InsetDivider() {}
fun InfoRow(label:String,value:String) {}
fun SwitchRow(checked:Boolean,title:String,summary:String,onCheckedChange:(Boolean)->Unit) {
    if (title=="天天动听") check("完整面板" in summary)
    SettingsUi.switches[title]=checked to onCheckedChange
}
fun InputRow(title:String,summary:String,value:String,minLines:Int=1,onValueChange:(String)->Unit) {
    check(title=="原插件音乐接口 Key" && "默认留空" in summary && minLines==1)
    SettingsUi.inputs[title]=value;SettingsUi.inputChange[title]=onValueChange
}
fun Reference1970Slider(title:String,value:Int,range:IntRange,unit:String,onChange:(Int)->Unit) {
    check(title=="背景透明度" && range==0..100 && unit=="%")
    SettingsUi.sliderValue=value;SettingsUi.slider=onChange
}
fun ColorPickerRow(title:String,summary:String,value:String,allowGradient:Boolean=true,onReset:(()->Unit)?=null,
                   threeColorGradient:Boolean=false,showSummary:Boolean=true,onValueChange:(String)->Unit) {
    check(!allowGradient && !threeColorGradient && showSummary && onReset!=null)
    SettingsUi.colors[title]=value;SettingsUi.colorChange[title]=onValueChange;SettingsUi.colorReset[title]=onReset
}
object SettingsUi {
    val memory=mutableListOf<Any?>()
    private var cursor=0
    lateinit var save:()->Unit;lateinit var reset:()->Unit;lateinit var cancel:()->Unit;lateinit var back:()->Unit
    var slider:((Int)->Unit)?=null
    var sliderValue=-1
    val switches=linkedMapOf<String,Pair<Boolean,(Boolean)->Unit>>()
    val colors=linkedMapOf<String,String>()
    val colorChange=linkedMapOf<String,(String)->Unit>()
    val colorReset=linkedMapOf<String,()->Unit>()
    val inputs=linkedMapOf<String,String>()
    val inputChange=linkedMapOf<String,(String)->Unit>()
    @Suppress("UNCHECKED_CAST")
    fun <T> remember(calculation:()->T):T {
        val index=cursor++
        if(index==memory.size) memory+=calculation()
        return memory[index] as T
    }
    fun render(context:Context,onBack:()->Unit) {
        cursor=0;slider=null;sliderValue=-1;switches.clear();colors.clear();colorChange.clear();colorReset.clear()
        inputs.clear();inputChange.clear()
        ChatInputMenuMiuixPage(context,FeatureSettingsProvider(),onBack)
    }
}
internal fun checkSettingsUi(context:Context) {
    val prefs=HchatStorage.prefs
    val musicPrefs=HchatStorage.musicPrefs
    val keyName="tiantian_legacy_api_key_music"
    val keyTitle="原插件音乐接口 Key"
    var backs=0
    fun render()=SettingsUi.render(context) { backs++ }
    fun reopen() { SettingsUi.memory.clear();render() }
    val writes=prefs.writes
    val musicWrites=musicPrefs.writes
    reopen()
    check(SettingsUi.slider==null && SettingsUi.colors.isEmpty() && SettingsUi.inputs.isEmpty())
    SettingsUi.switches.getValue("聊天输入栏菜单").second(true);render()
    check(SettingsUi.sliderValue==10 && SettingsUi.colors.size==3)
    SettingsUi.slider!!(37)
    SettingsUi.colorChange.getValue("气泡背景颜色")("#80123456")
    SettingsUi.colorChange.getValue("胶囊条目颜色")("#abcdef")
    SettingsUi.colorChange.getValue("文字与图标颜色")("#ff112233")
    render()
    check(SettingsUi.sliderValue==37 && SettingsUi.colors.getValue("气泡背景颜色")=="#80123456")
    check(prefs.isEmpty() && prefs.writes==writes && musicPrefs.isEmpty() && musicPrefs.writes==musicWrites)
    SettingsUi.cancel();check(backs==1 && prefs.isEmpty() && prefs.writes==writes && musicPrefs.isEmpty())
    reopen();check(SettingsUi.colors.isEmpty())

    prefs[Settings.KEY_ENABLE]=true
    prefs[Settings.KEY_CARD]=false
    prefs[Settings.KEY_VOICE]=true
    prefs["unrelated_setting"]="kept"
    musicPrefs["unrelated_music_setting"]="kept"
    reopen()
    check(!SettingsUi.switches.getValue("天天动听").first && SettingsUi.inputs.isEmpty())
    SettingsUi.slider!!(37)
    SettingsUi.switches.getValue("天天动听").second(true)
    render();check(SettingsUi.inputs.getValue(keyTitle).isEmpty())
    SettingsUi.inputChange.getValue(keyTitle)("  fixture-user-key  ")
    SettingsUi.colorChange.getValue("气泡背景颜色")("#80123456")
    SettingsUi.colorChange.getValue("胶囊条目颜色")("#abcdef")
    SettingsUi.colorChange.getValue("文字与图标颜色")("#ff112233")
    render();SettingsUi.save()
    val saved=HashMap(prefs)
    val savedMusic=HashMap(musicPrefs)
    check(prefs.writes==writes+1 && prefs[Settings.KEY_ENABLE]==true && prefs[Settings.KEY_CARD]==false)
    check(prefs[Settings.KEY_VOICE]==true && prefs["unrelated_setting"]=="kept")
    check(prefs[Settings.KEY_MUSIC]==true)
    check(keyName !in prefs && musicPrefs[keyName]=="fixture-user-key" && musicPrefs["unrelated_music_setting"]=="kept")
    check(musicPrefs.writes==musicWrites+1)
    check(prefs[Settings.KEY_BUBBLE_TRANSPARENCY]==37 && prefs[Settings.KEY_BUBBLE_BACKGROUND]=="#123456")
    check(prefs[Settings.KEY_BUBBLE_CAPSULE]=="#ABCDEF" && prefs[Settings.KEY_BUBBLE_FOREGROUND]=="#112233")
    reopen();check(SettingsUi.sliderValue==37 && SettingsUi.colors.getValue("气泡背景颜色")=="#123456")
    check(SettingsUi.inputs.getValue(keyTitle)=="fixture-user-key")
    SettingsUi.inputChange.getValue(keyTitle)("unsaved-key")
    SettingsUi.colorReset.getValue("气泡背景颜色")();render()
    check(SettingsUi.colors.getValue("气泡背景颜色").isEmpty() && prefs==saved)
    SettingsUi.back();check(backs==2 && prefs==saved && musicPrefs==savedMusic)
    reopen();SettingsUi.reset();render()
    check(SettingsUi.colors.isEmpty() && SettingsUi.switches.values.none { it.first } && SettingsUi.inputs.isEmpty() && prefs==saved)
    SettingsUi.cancel();check(backs==3 && prefs==saved && prefs.writes==writes+1 && musicPrefs==savedMusic)
    reopen();SettingsUi.reset();render();SettingsUi.save()
    check(prefs[Settings.KEY_ENABLE]==false && prefs[Settings.KEY_CARD]==false && prefs[Settings.KEY_VOICE]==false)
    check(prefs[Settings.KEY_MUSIC]==false)
    check(musicPrefs[keyName]=="" && musicPrefs["unrelated_music_setting"]=="kept" && musicPrefs.writes==musicWrites+2)
    check(Settings.appearance(prefs)==Settings.Appearance() && prefs["unrelated_setting"]=="kept")
    check(prefs.writes==writes+2)
    SettingsUi.memory.clear();prefs.clear();musicPrefs.clear()
    println("PASS production input-menu settings page: hidden-until-enabled palette/key; independent empty-default API key; draft/save/reset/cancel/back; colors normalized; unrelated keys preserved")
}
