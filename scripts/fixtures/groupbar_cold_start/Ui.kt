package t.mma.ui

interface FeatureSettingsProvider { companion object { const val CATEGORY_ENHANCE = "enhance" } }
open class SimpleFeatureSettingsProvider(id: String, name: String, description: String, category: String, checked: Boolean)
