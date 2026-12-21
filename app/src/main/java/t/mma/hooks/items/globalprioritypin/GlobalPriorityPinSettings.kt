/* Adapted from Ujhhgtg/WeKit SuperConversationPinning.kt, e09e52aabbfbf8370c1b149371821c76258c6c5d (GPL-3.0). */
package t.mma.hooks.items.globalprioritypin

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import t.mma.hooks.api.contact.WeChatAccountApi
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.items.conversationgroup.ConversationGroupRuntime
import t.mma.preferences.HchatStorage
import t.mma.utils.HLog
import java.security.MessageDigest

object GlobalPriorityPinSettings {
    const val ID = "global_priority_pin"
    const val PREFS_NAME = "Hchat_global_priority_pin"
    private const val ENABLED = "enabled_"
    private const val PRIORITIES = "super_conversation_pinning_priorities_"
    private const val LEGACY = "priority_order_v1_"
    private const val TAG = "[Hchat:SuperPin]"
    private val lock = Any()

    internal data class State(
        val account: String = "",
        val enabled: Boolean = false,
        val priorities: Map<String, Int> = emptyMap()
    )

    @JvmStatic
    fun preferences(context: Context): SharedPreferences =
        HchatStorage.preferences(context, PREFS_NAME)

    /** Read the live userinfo value; WeChatAccountApi.selfWxId() is process-cached. */
    @JvmStatic
    fun currentAccountKey(): String {
        val account = WeChatApis.account() ?: return ""
        return runCatching { account.getSelfProfileField(WeChatAccountApi.FIELD_WXID).trim() }
            .onFailure { HLog.e("$TAG 读取当前账号失败", it) }
            .getOrDefault("")
    }

    @JvmStatic
    fun isEnabled(context: Context): Boolean = read(context, includePriorities = false).enabled

    internal fun read(context: Context, includePriorities: Boolean = true): State {
        val account = currentAccountKey().ifBlank { return State() }
        return runCatching {
            synchronized(lock) {
                val prefs = preferences(context)
                val suffix = suffix(account)
                migrate(prefs, account, suffix)
                val enabled = prefs.getBoolean(ENABLED + suffix, false)
                val values = if (enabled && includePriorities) decode(prefs, suffix) else emptyMap()
                State(account, enabled, values)
            }
        }.onFailure { HLog.e("$TAG 读取优先级失败", it) }.getOrDefault(State(account))
    }

    internal fun setEnabled(context: Context, account: String, enabled: Boolean): Boolean =
        update(context, account) { prefs, suffix ->
            prefs.edit().putBoolean(ENABLED + suffix, enabled).commit()
        }

    internal fun setPriority(context: Context, account: String, talker: String, priority: Int): Boolean {
        val name = talker.trim().takeIf(::validTalker) ?: return false
        return update(context, account) { prefs, suffix ->
            if (!prefs.getBoolean(ENABLED + suffix, false)) return@update false
            val values = decode(prefs, suffix).toMutableMap()
            if (priority == 0) values.remove(name) else values[name] = priority.coerceIn(1, 10)
            if (currentAccountKey() != account) return@update false
            prefs.edit().putString(PRIORITIES + suffix, JSONObject(values).toString()).commit()
        }
    }

    private inline fun update(
        context: Context,
        expectedAccount: String,
        edit: (SharedPreferences, String) -> Boolean
    ): Boolean {
        if (expectedAccount.isBlank() || currentAccountKey() != expectedAccount) return false
        return runCatching {
            synchronized(lock) {
                val prefs = preferences(context)
                val suffix = suffix(expectedAccount)
                migrate(prefs, expectedAccount, suffix)
                currentAccountKey() == expectedAccount && edit(prefs, suffix)
            }
        }.onFailure { HLog.e("$TAG 保存优先级失败", it) }.getOrDefault(false)
    }

    internal fun validTalker(value: String): Boolean =
        value.isNotBlank() && !ConversationGroupRuntime.isVirtualTalker(value)

    private fun decode(prefs: SharedPreferences, suffix: String): Map<String, Int> {
        val json = JSONObject(prefs.getString(PRIORITIES + suffix, "{}") ?: "{}")
        return buildMap {
            for (key in json.keys()) {
                val value = json.opt(key) as? Int ?: continue
                val name = key.trim()
                if (value in 1..10 && validTalker(name)) put(name, value)
            }
        }
    }

    /** Older lists had arbitrary length. Preserve membership; entries from tenth onward tie at 1. */
    private fun migrate(prefs: SharedPreferences, account: String, suffix: String) {
        val legacy = prefs.getString(LEGACY + suffix, null) ?: return
        if (prefs.contains(PRIORITIES + suffix)) return
        val list = JSONArray(legacy)
        val values = linkedMapOf<String, Int>()
        for (index in 0 until minOf(10_000, list.length())) {
            val name = (list.opt(index) as? String)?.trim() ?: continue
            if (validTalker(name) && name !in values) values[name] = (10 - values.size).coerceAtLeast(1)
        }
        if (currentAccountKey() != account) return
        val editor = prefs.edit().putString(PRIORITIES + suffix, JSONObject(values).toString())
        if (!prefs.contains(ENABLED + suffix)) editor.putBoolean(ENABLED + suffix, values.isNotEmpty())
        check(editor.remove(LEGACY + suffix).commit()) { "旧会话优先级迁移失败" }
    }

    private fun suffix(account: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(account.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { byte -> "%02x".format(byte) }
    }
}
