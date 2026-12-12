package t.mma.hooks.items.mentionextension

import android.content.Context
import t.mma.preferences.HchatStorage
import t.mma.utils.HLog
import java.security.MessageDigest

/** Bounded, ID-only picker history. Current membership/self filtering belongs to the picker. */
internal object MentionSelectionMemory {
    private const val PREFS = "Hchat_mention_selection_memory"
    private const val TEXT_PREFS = "Hchat_text_hidden_selection_memory"

    // Separate capacity and recovery: text mode must never evict or rebuild legacy picker history.
    private fun preferences(context: Context, kind: String) =
        HchatStorage.preferences(context, if (kind == "text_hidden") TEXT_PREFS else PREFS)
    private const val KEY = "selections_v1"
    private const val MAX_SCOPES = 64
    private const val MAX_USERS = 499
    private const val MAX_ID_LENGTH = 256
    private const val MAX_STORE_LENGTH = 2 + MAX_SCOPES * (66 + MAX_USERS * (MAX_ID_LENGTH + 1))
    private val userPattern = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]*(?:@openim)?")
    private val roomPattern = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]*@chatroom")
    private val hashPattern = Regex("[0-9a-f]{64}")
    private val excluded = setOf("weixin", "filehelper", "notify@all", "announcement@all")

    private fun validUser(id: String): Boolean = id.length in 1..MAX_ID_LENGTH &&
        id !in excluded && userPattern.matches(id)

    private fun validScope(kind: String, account: String, talker: String): Boolean =
        (kind == "anonymous" || kind == "text_hidden" || kind == "emoji") && validUser(account) &&
            talker.length in 10..MAX_ID_LENGTH && roomPattern.matches(talker)

    /** Length-prefix every component before hashing; no ambiguous concatenation or raw scope keys. */
    private fun scopeKey(kind: String, account: String, talker: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (part in listOf(kind, account, talker)) {
            val bytes = part.toByteArray(Charsets.UTF_8)
            digest.update(byteArrayOf((bytes.size ushr 24).toByte(), (bytes.size ushr 16).toByte(),
                (bytes.size ushr 8).toByte(), bytes.size.toByte()))
            digest.update(bytes)
        }
        val hex = "0123456789abcdef"
        return buildString(64) {
            digest.digest().forEach { byte ->
                val value = byte.toInt() and 255
                append(hex[value ushr 4]); append(hex[value and 15])
            }
        }
    }

    private fun decode(raw: String?): LinkedHashMap<String, List<String>> {
        if (raw == null) return linkedMapOf()
        check(raw.length <= MAX_STORE_LENGTH && raw.startsWith("1\n"))
        val result = linkedMapOf<String, List<String>>()
        val records = raw.substring(2).split('\n', limit = MAX_SCOPES + 1)
        check(records.size <= MAX_SCOPES)
        for (record in records) {
            check(record.length >= 65 && record[64] == ':')
            val hash = record.substring(0, 64)
            check(hashPattern.matches(hash) && !result.containsKey(hash))
            val value = record.substring(65)
            val users = if (value.isEmpty()) emptyList() else value.split(',', limit = MAX_USERS + 1)
            check(users.size <= MAX_USERS && users.all(::validUser) && users.distinct().size == users.size)
            result[hash] = users
        }
        return result
    }

    private fun encode(scopes: Map<String, List<String>>): String = "1\n" +
        scopes.entries.joinToString("\n") { (hash, users) -> "$hash:${users.joinToString(",")}" }

    // Storage exceptions may contain values/paths/credentials; never attach their messages or causes.
    private fun report(stage: String) {
        try { HLog.e("[Hchat:艾特选择记忆] $stage", IllegalStateException("Selection memory storage failure")) }
        catch (_: Throwable) { }
    }

    /** null means absent/unreadable; an empty list is an explicitly saved empty selection. */
    @JvmStatic @Synchronized
    fun load(context: Context, kind: String, account: String, talker: String): List<String>? {
        if (!validScope(kind, account, talker)) return null
        return try {
            val scopes = decode(preferences(context, kind).getString(KEY, null))
            scopes[scopeKey(kind, account, talker)]?.toList()
        } catch (_: Throwable) { report("读取失败"); null }
    }

    /** Commit synchronously so failed writes are reported honestly; callers may still proceed to send. */
    @JvmStatic @Synchronized
    fun save(context: Context, kind: String, account: String, talker: String, users: List<String>): Boolean {
        if (!validScope(kind, account, talker) || users.size > MAX_USERS) return false
        return try {
            val selected = users.toList()
            if (selected.size > MAX_USERS || selected.any { !validUser(it) } || selected.distinct().size != selected.size) return false
            val prefs = preferences(context, kind)
            val raw = prefs.getString(KEY, null)
            val scopes = try { decode(raw) }
                catch (_: Throwable) { report("旧记录损坏，重建记忆"); linkedMapOf() }
            val hash = scopeKey(kind, account, talker)
            scopes.remove(hash)
            scopes[hash] = selected
            while (scopes.size > MAX_SCOPES) scopes.remove(scopes.keys.first())
            val encoded = encode(scopes)
            if (!prefs.edit().putString(KEY, encoded).commit()) {
                report("写入失败"); false
            } else if (prefs.getString(KEY, null) != encoded) {
                report("写入校验失败"); false
            } else true
        } catch (_: Throwable) { report("写入失败"); false }
    }
}
