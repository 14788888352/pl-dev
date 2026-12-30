package t.mma.ui
interface FeatureSettingsProvider {
 fun featureId(): String
 fun category(): String = CATEGORY_PRACTICAL
 companion object { const val CATEGORY_PRACTICAL="practical"; const val CATEGORY_ENHANCE="enhance" }
}
