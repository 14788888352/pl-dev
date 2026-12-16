package t.mma.hooks.items.backgroundbeauty

/** Separate from Me-page preference rows; user options default to false. */
internal object ExtraEntryVisibility {
    const val COMPUTER = "hide_home_computer_login"
    const val VOICE = "hide_input_voice_icon"
    val keys = setOf(COMPUTER, VOICE)

    fun profile(versionName: String, versionCode: Long): Profile? = when {
        versionName == "8.0.78" && versionCode == 3180L -> Profile(
            versionName = versionName,
            versionCode = versionCode,
            voiceInitialize = "Z0",
            voiceStatus = "c",
            rightVoiceId = 0x7f0a64c1,
            bannerBaseClass = "qb5.b",
            bannerHelperField = "x",
            computerIconTags = setOf(0x7f11028b, 0x7f110289)
        )
        versionName == "8.0.80" && versionCode == 3220L -> Profile(
            versionName = versionName,
            versionCode = versionCode,
            voiceInitialize = "U0",
            voiceStatus = "e",
            rightVoiceId = 0x7f0a6372,
            bannerBaseClass = "hc5.b",
            bannerHelperField = "w",
            computerIconTags = setOf(0x7f110295, 0x7f110293)
        )
        else -> null
    }

    data class Profile(
        val versionName: String,
        val versionCode: Long,
        val voiceInitialize: String,
        val voiceStatus: String,
        val rightVoiceId: Int,
        val bannerBaseClass: String,
        val bannerHelperField: String,
        val computerIconTags: Set<Int>
    ) {
        fun isComputerIcon(tag: Any?): Boolean = (tag as? Number)?.toInt() in computerIconTags
    }
}
