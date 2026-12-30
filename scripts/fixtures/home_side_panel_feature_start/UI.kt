package t.mma.ui
interface FeatureSettingsProvider {
    fun featureId(): String
    fun title(): String
    fun subtitle(): String
    fun category(): String
    fun isNewFeature(): Boolean
    companion object { const val CATEGORY_PRACTICAL = "practical" }
}

/** Older complete Feature revisions still construct this registration-only base. */
open class SimpleFeatureSettingsProvider(
    private val id: String,
    private val label: String,
    private val description: String,
    private val group: String,
    private val fresh: Boolean,
) : FeatureSettingsProvider {
    override fun featureId() = id
    override fun title() = label
    override fun subtitle() = description
    override fun category() = group
    override fun isNewFeature() = fresh
}
