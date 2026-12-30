package t.mma.ui.miuix
import android.app.Activity
import t.mma.ui.FeatureSettingsProvider
import kotlinx.coroutines.runBlocking
fun main() {
 var checks=0
 fun verify(value:Boolean) { check(value); checks++ }
 fun provider(id:String)=object:FeatureSettingsProvider { override fun featureId()=id }
 val panel=DetailPage.Feature(provider("home_side_panel"))
 val other=DetailPage.Feature(provider("other"))
 val menu=DetailPage.Feature(provider("message_menu_extension"))
 UIRegistry.providers=listOf(panel.provider,other.provider)
 val exact=Activity()
 val first=shell(exact,panel)
 verify((first.detail() as DetailPage.FeatureGroup).group.focusFeatureId=="home_side_panel")
 verify(first.modal()==null)
 val next=shell(exact,other); verify(next.detail()===other)
 next.open(panel); verify(next.detail() is DetailPage.FeatureGroup)
 next.open(menu); verify(next.modal()===menu && next.detail() is DetailPage.FeatureGroup)
 val modal=shell(exact,menu); verify(modal.modal()===menu && modal.detail()==null)
 for(a in listOf(Activity("8.0.79",3220),Activity("8.0.80",3219),Activity().also{it.fail=true})) {
  verify(shell(a,panel).detail()===panel)
 }
 Probe.legacy=0; Probe.backs=0; androidx.compose.runtime.Effects.pending.clear()
 originalPanelFeatureBranch(exact,panel.provider){Probe.backs++}
 verify(Probe.legacy==0 && Probe.backs==0)
 verify(androidx.compose.runtime.Effects.pending.size==1)
 runBlocking { androidx.compose.runtime.Effects.pending.removeAt(0).invoke() }
 verify(Probe.backs==1)
 originalPanelFeatureBranch(Activity("8.0.79",3220),panel.provider){Probe.backs++}
 verify(Probe.legacy==1 && Probe.backs==1)
 println("PASS $checks executable settings shell/Part03 boundary assertions")
}
