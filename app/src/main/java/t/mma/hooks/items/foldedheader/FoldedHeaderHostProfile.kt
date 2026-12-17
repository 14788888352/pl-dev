package t.mma.hooks.items.foldedheader

/**
 * Static APK profile for the folded conversation page.
 *
 * The resource names are present in both verified APKs.  The 8.0.80 APK
 * moved the margin writer from s(Activity, View) to v(Activity, View), while
 * its s(Boolean, Boolean) method is unrelated.
 */
internal enum class FoldedHeaderHostProfile(
    val versionName: String,
    val versionCode: Long,
    val barIdName: String,
    val listIdName: String,
    val homeWriterName: String?,
) {
    WX_8078("8.0.78", 3180L, "ei", "odk", "s"),
    WX_8080("8.0.80", 3220L, "ei", "odk", "v"),
    ;

    companion object {
        fun from(versionName: String, versionCode: Long): FoldedHeaderHostProfile? =
            entries.firstOrNull { it.versionName == versionName && it.versionCode == versionCode }
    }
}
