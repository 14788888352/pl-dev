package t.mma.ui

object FeatureSettingsProvider { const val CATEGORY_ENHANCE = "enhance" }
open class SimpleFeatureSettingsProvider(
    val featureId: String, val title: String, val summary: String,
    val category: String, val newFeature: Boolean
)
