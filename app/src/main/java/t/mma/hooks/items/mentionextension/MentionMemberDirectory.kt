package t.mma.hooks.items.mentionextension

import t.mma.hooks.api.core.WeChatApis
import t.mma.ui.miuix.MentionSelectionDialogs

/** One group snapshot per picker, loaded off the UI thread. No global roster cache. */
internal object MentionMemberDirectory {
    private val excluded = setOf("weixin", "filehelper", "notify@all", "announcement@all")
    fun load(talker: String): List<MentionSelectionDialogs.Member> {
        require(talker.endsWith("@chatroom")) { "请选择当前群聊" }
        val self = WeChatApis.contact().account()?.selfWxId().orEmpty()
        check(self.isNotBlank()) { "当前账号未就绪" }
        val contacts = checkNotNull(WeChatApis.contact().contacts()) { "联系人服务未就绪" }
        val raw = WeChatApis.contact().chatrooms()?.getMemberIds(talker).orEmpty()
            .ifEmpty { contacts.getGroupMemberIds(talker).orEmpty() }
        // Do not take(499) here: every eligible member must remain reachable.
        val ids = raw.map(String::trim).filter { validId(it, self) }.distinct()
        val names = contacts.getGroupMemberRoomDisplayNames(talker)
        // Bound each SQL IN batch rather than one lookup per visible row.
        val profiles = ids.chunked(200).flatMap { contacts.getContactsByIds(it).orEmpty() }
            .associateBy { it.wxId }
        check(WeChatApis.contact().account()?.selfWxId() == self) { "当前账号已切换" }
        return ids.map { id ->
            val contact = profiles[id]
            MentionSelectionDialogs.Member(id,
                names[id]?.takeIf { it.isNotBlank() }
                    ?: contact?.nickname?.takeIf { it.isNotBlank() } ?: id,
                contact?.avatarUrl.orEmpty(), contact?.avatarBackupUrl.orEmpty())
        }
    }

    fun validId(id: String, self: String): Boolean = self.isNotBlank() &&
        id.isNotBlank() && id != self && id !in excluded &&
        !id.endsWith("@chatroom") && !id.endsWith("@im.chatroom") &&
        id.none { it in ",<>&]\"'" || it.isWhitespace() || it.isISOControl() }
}
