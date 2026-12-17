package t.mma.hooks.items.homesidepanel

/** Verified homepage ABI profiles used before installing LauncherUI hooks. */
internal data class HomeSidePanelHostProfile(
    val versionName: String,
    val versionCode: Long,
    val mainUiListField: String,
    val mainUiListType: String,
    val conversationListAdapterType: String
) {
    val id: String get() = "$versionName/$versionCode"

    companion object {
        private val PROFILES = listOf(
            HomeSidePanelHostProfile(
                versionName = "8.0.78",
                versionCode = 3180L,
                mainUiListField = "x",
                mainUiListType = "com.tencent.mm.ui.conversation.r",
                conversationListAdapterType = "com.tencent.mm.ui.conversation.v5"
            ),
            HomeSidePanelHostProfile(
                versionName = "8.0.80",
                versionCode = 3220L,
                mainUiListField = "w",
                mainUiListType = "com.tencent.mm.ui.conversation.r",
                conversationListAdapterType = "com.tencent.mm.ui.conversation.b6"
            )
        )

        fun from(versionName: String?, versionCode: Long): HomeSidePanelHostProfile? =
            PROFILES.firstOrNull { it.versionName == versionName && it.versionCode == versionCode }
    }
}
