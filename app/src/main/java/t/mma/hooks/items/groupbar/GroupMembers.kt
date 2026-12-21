// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from WeKit 1970, e09e52aabbfbf8370c1b149371821c76258c6c5d.
package t.mma.hooks.items.groupbar

import java.nio.ByteBuffer
import java.nio.ByteOrder
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.items.conversationgroup.ConversationGroupRuntime
import t.mma.utils.HLog

internal data class ConversationUnreadState(
    val normalCount: Long = 0,
    val hasMutedUnread: Boolean = false,
)

/** Query a contact snapshot, never rewrite a host SQL statement or re-sort a host row. */
internal object GroupMembers {
    private fun query(sql: String) = requireNotNull(WeChatApis.database()?.rawQuery(sql, null))

    fun resolve(group: ChatGroup): List<String> = runCatching {
        val sql = when (group.type) {
            GroupType.MANUAL -> return group.members.filterNot { ConversationGroupRuntime.isVirtualTalker(it) }
            GroupType.PRESET_UNREAD -> "SELECT c.username FROM rconversation c WHERE c.unReadCount > 0 OR c.unReadMuteCount > 0"
            GroupType.PRESET_GROUPS -> "SELECT r.username FROM rcontact r WHERE r.username LIKE '%@chatroom'"
            GroupType.PRESET_FRIENDS -> "SELECT r.username FROM rcontact r WHERE r.username NOT LIKE '%@chatroom' " +
                "AND r.username NOT LIKE 'gh_%' AND r.username NOT IN ('officialaccounts', 'service_officialaccounts')"
            GroupType.PRESET_OFFICIALS -> "SELECT r.username FROM rcontact r WHERE r.username LIKE 'gh_%' " +
                "OR r.username IN ('officialaccounts', 'service_officialaccounts')"
            GroupType.SQL -> {
                val select = group.selectFields.ifBlank { "r.username" }
                val where = group.whereClause.ifBlank { "1=1" }
                require(';' !in select && ';' !in where)
                "SELECT $select FROM rcontact r LEFT JOIN img_flag i ON r.username = i.username " +
                    "LEFT JOIN rconversation c ON r.username = c.username WHERE $where"
            }
        }
        query(sql).use { cursor ->
            val column = cursor.getColumnIndex("username").coerceAtLeast(0)
            buildList {
                while (cursor.moveToNext()) {
                    val name = cursor.getString(column) ?: continue
                    if (!ConversationGroupRuntime.isVirtualTalker(name)) add(name)
                }
            }
        }
    }.getOrElse { error ->
        HLog.e("[Hchat:GroupBar] 分组成员查询失败 ${group.id}", error)
        emptyList()
    }

    fun parseChatRoomNotify(lvbuff: ByteArray?): Int? {
        if (lvbuff == null || lvbuff.size < 2 || lvbuff[0].toInt() != 0x7B) return null
        return runCatching {
            val buf = ByteBuffer.wrap(lvbuff).order(ByteOrder.BIG_ENDIAN)
            buf.position(1) // skip 0x7B header
            fun skipStr() {
                val len = buf.short.toInt() and 0xFFFF
                buf.position(buf.position() + len)
            }
            buf.int          // H
            buf.int          // I
            skipStr()        // J
            buf.long         // K
            buf.int          // L
            skipStr()        // M
            skipStr()        // N
            buf.int          // P
            buf.int          // Q
            skipStr()        // R
            skipStr()        // S
            buf.int          // T (ChatRoomNotify)
        }.getOrNull()
    }

    fun isOfficial(username: String): Boolean =
        username.startsWith("gh_") || username == "officialaccounts" || username == "service_officialaccounts"


    fun unread(groups: List<ChatGroup>, countOfficialUnread: Boolean): Map<String, ConversationUnreadState> {
        val unreadByUsername = mutableMapOf<String, ConversationUnreadState>()
        // Public-account child counts can outlive the container's consumed dot. Other folders
        // count their children instead of the summary row; both cases are counted only once.
        query(
            "SELECT c.username, c.unReadCount, c.unReadMuteCount, r.type, r.lvbuff, c.attrflag " +
                "FROM rconversation c LEFT JOIN rcontact r ON r.username = c.username " +
                "WHERE (c.unReadCount > 0 OR c.unReadMuteCount > 0) " +
                "AND (c.parentRef IS NULL OR c.parentRef NOT IN ('officialaccounts', 'service_officialaccounts')) " +
                "AND (c.username IN ('officialaccounts', 'service_officialaccounts') " +
                "OR NOT EXISTS (SELECT 1 FROM rconversation child WHERE child.parentRef = c.username))"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val username = cursor.getString(0) ?: continue
                if (ConversationGroupRuntime.isVirtualTalker(username) || !countOfficialUnread && isOfficial(username)) continue
            // Muted conversations can store unread in unReadCount too. Use the same
            // contact settings as WeConversationApi.isDnd, without another DB lookup.
            val muted = if (username.endsWith("@chatroom")) {
                val lvbuff = if (cursor.isNull(4)) null else cursor.getBlob(4)
                parseChatRoomNotify(lvbuff) == 0
            } else {
                cursor.getInt(3) and 512 != 0
            }
            val unreadCount = cursor.getLong(1).coerceAtLeast(0)
            val muteCount = cursor.getLong(2)
            val state = if (username == "officialaccounts" || username == "service_officialaccounts") {
                // ConversationUnreadHelper (8.0.65 q3.a / 8.0.76 w3.b): these entries
                // display dots, and consuming the hint need not clear unReadCount.
                val flags = cursor.getInt(5)
                val showDot = when {
                    unreadCount == 0L -> muteCount > 0 && flags and (8388608 or 2097152) != 0
                    username == "officialaccounts" ->
                        flags and (16 or 64) != 0 && !(flags and 64 != 0 && flags and 2048 != 0)
                    else -> flags and (512 or 1024 or 32768) != 0
                }
                ConversationUnreadState(hasMutedUnread = showDot)
            } else {
                ConversationUnreadState(
                    normalCount = if (muted) 0 else unreadCount,
                    hasMutedUnread = muteCount > 0 || muted && unreadCount > 0,
                )
            }
                unreadByUsername[username] = state
            }
        }
        return groups.associate { group ->
            val members = when {
                group.id == ALL_TAB_ID -> unreadByUsername.keys
                group.type == GroupType.MANUAL -> group.members.toSet()
                group.type == GroupType.SQL -> resolve(group).toSet()
                else -> unreadByUsername.keys.filter { username ->
                    when (group.type) {
                        GroupType.MANUAL, GroupType.SQL -> false
                        GroupType.PRESET_UNREAD -> true
                        GroupType.PRESET_GROUPS -> username.endsWith("@chatroom")
                        GroupType.PRESET_FRIENDS -> !username.endsWith("@chatroom") && !isOfficial(username)
                        GroupType.PRESET_OFFICIALS -> isOfficial(username)
                    }
                }
            }
            var normalCount = 0L
            var hasMutedUnread = false
            for (username in members) {
                val unread = unreadByUsername[username] ?: continue
                normalCount += unread.normalCount
                hasMutedUnread = hasMutedUnread || unread.hasMutedUnread
            }
            group.id to ConversationUnreadState(normalCount, hasMutedUnread)
        }
    }
}
