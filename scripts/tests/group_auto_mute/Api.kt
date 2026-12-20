package t.mma.hooks.api.core

import t.mma.hooks.api.contact.WeChatAccountApi

data class Row(val members: String?, val version: Int? = 1)

class Cursor(private val row: Row?, private val onClose: () -> Unit) : AutoCloseable {
    fun moveToFirst(): Boolean = row != null
    fun getString(index: Int): String? { check(index == 0); return row!!.members }
    fun isNull(index: Int): Boolean { check(index == 1); return row!!.version == null }
    fun getInt(index: Int): Int { check(index == 1); return row!!.version!! }
    override fun close() { onClose() }
}

class Database {
    val rows = mutableMapOf<String, Row?>()
    val reads = arrayListOf<String>()
    var unavailable = false
    var failure = false
    var openCursors = 0
    fun rawQuery(sql: String, args: Array<String>): Cursor? {
        check(sql == "SELECT memberlist, chatroomVersion FROM chatroom WHERE chatroomname = ?")
        val room = args.single()
        reads.add(room)
        if (unavailable) return null
        if (failure) error("fixture database failure")
        openCursors++
        return Cursor(rows[room]) { openCursors-- }
    }
}

class ConversationsApi {
    val calls = arrayListOf<String>()
    var state: (String) -> Boolean? = { false }
    var submit: (String) -> Boolean = { true }
    fun getWechatDoNotDisturbState(group: String): Boolean? = state(group)
    fun setWechatDoNotDisturb(group: String, enabled: Boolean): Boolean {
        check(enabled)
        calls.add(group)
        return submit(group)
    }
}

object WeChatApis {
    var accountApi: WeChatAccountApi? = null
    var conversationsApi: ConversationsApi? = null
    var db: Database? = null
    fun contact() = this
    fun message() = this
    fun runtime() = this
    fun account() = accountApi
    fun conversations() = conversationsApi
    fun database() = db
}
