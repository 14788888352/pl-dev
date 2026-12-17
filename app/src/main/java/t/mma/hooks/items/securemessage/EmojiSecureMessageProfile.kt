package t.mma.hooks.items.securemessage

/** 已从目标微信版本确认的表情 MsgSource 与 sendemoji 分发链路。 */
internal data class EmojiSecureMessageProfile(
    val sourceOwner: String,
    val messageClass: String,
    val emojiScene: String,
    val emojiRequestClass: String? = null,
    val emojiItemClass: String? = null
) {
    companion object {
        fun forVersion(name: String?, code: Long): EmojiSecureMessageProfile? = when {
            name == "8.0.76" && code == 3140L -> EmojiSecureMessageProfile(
                sourceOwner = "lq1.d1",
                messageClass = "com.tencent.mm.storage.e9",
                emojiScene = "o22.y"
            )
            name == "8.0.77" && code == 3160L -> EmojiSecureMessageProfile(
                sourceOwner = "ft1.d1",
                messageClass = "com.tencent.mm.storage.e9",
                emojiScene = "k52.y"
            )
            name == "8.0.78" && code == 3180L -> EmojiSecureMessageProfile(
                sourceOwner = "vu1.d1",
                messageClass = "com.tencent.mm.storage.e9",
                emojiScene = "c72.y"
            )
            name == "8.0.80" && code == 3220L -> EmojiSecureMessageProfile(
                sourceOwner = "aw1.d1",
                messageClass = "com.tencent.mm.storage.f9",
                emojiScene = "j82.y",
                emojiRequestClass = "gd5.c37",
                emojiItemClass = "gd5.el0"
            )
            else -> null
        }
    }
}
