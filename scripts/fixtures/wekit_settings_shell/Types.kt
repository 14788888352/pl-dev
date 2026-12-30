package t.mma.ui.miuix
import t.mma.ui.FeatureSettingsProvider
data class FeatureGroupEntry(val title: String, val providers: List<FeatureSettingsProvider>, val focusFeatureId: String? = null)
sealed class DetailPage {
 data class Feature(val provider: FeatureSettingsProvider): DetailPage()
 data class FeatureGroup(val group: FeatureGroupEntry): DetailPage()
}
fun previousDetailPage(page: DetailPage?): DetailPage? = null
