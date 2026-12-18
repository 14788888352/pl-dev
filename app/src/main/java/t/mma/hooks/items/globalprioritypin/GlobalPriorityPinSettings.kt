package t.mma.hooks.items.globalprioritypin

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import t.mma.hooks.api.contact.WeChatAccountApi
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.items.conversationgroup.ConversationGroupRuntime
import t.mma.preferences.HchatStorage
import t.mma.utils.HLog
import java.security.MessageDigest

object GlobalPriorityPinSettings {
    const val ID = "global_priority_pin"
    const val PREFS_NAME = "Hchat_global_priority_pin"
    private const val KEY_ORDER_PREFIX = "priority_order_v1_"
    private const val MAX_PRIORITIES = 10_000
    private const val TAG = "[Hchat:GlobalPriorityPin]"
    private val lock = Any()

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
    fun load(context: Context): List<String> = load(context, currentAccountKey())

    @JvmStatic
    fun load(context: Context, account: String): List<String> {
        if (account.isBlank()) return emptyList()
        val prefs = preferences(context)
        val raw = prefs.getString(keyForAccount(account), "[]").orEmpty()
        return try {
            val json = JSONArray(raw)
            buildList(minOf(json.length(), MAX_PRIORITIES)) {
                val seen = HashSet<String>()
                for (index in 0 until minOf(json.length(), MAX_PRIORITIES)) {
                    val value = json.opt(index) as? String ?: continue
                    val talker = value.trim()
                    if (talker.isNotEmpty() && !ConversationGroupRuntime.isVirtualTalker(talker) &&
                        seen.add(talker)
                    ) add(talker)
                }
            }
        } catch (error: Throwable) {
            HLog.e("$TAG 读取优先级清单失败", error)
            emptyList()
        }
    }

    @JvmStatic
    fun save(context: Context, talkers: List<String>): Boolean =
        save(context, talkers, currentAccountKey())

    @JvmStatic
    fun save(context: Context, talkers: List<String>, expectedAccount: String): Boolean {
        if (expectedAccount.isBlank() || currentAccountKey() != expectedAccount) return false
        val normalized = talkers.asSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .filterNot(ConversationGroupRuntime::isVirtualTalker)
            .distinct()
            .take(MAX_PRIORITIES)
            .toList()
        return synchronized(lock) {
            if (currentAccountKey() != expectedAccount) return@synchronized false
            preferences(context).edit()
                .putString(keyForAccount(expectedAccount), JSONArray(normalized).toString())
                .commit()
        }
    }

    private fun keyForAccount(account: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(account.toByteArray(Charsets.UTF_8))
        val suffix = digest.joinToString("") { byte -> "%02x".format(byte) }
        return KEY_ORDER_PREFIX + suffix
    }
}
