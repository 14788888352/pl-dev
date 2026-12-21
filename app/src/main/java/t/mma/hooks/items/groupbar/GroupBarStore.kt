// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from WeKit 1970, e09e52aabbfbf8370c1b149371821c76258c6c5d.
package t.mma.hooks.items.groupbar

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import t.mma.preferences.HchatStorage
import t.mma.utils.HLog

internal const val GROUP_PREFIX = "wekit_group_"
internal const val ALL_TAB_ID = "wekit_group_all"
internal enum class GroupType(val label: String) {
    MANUAL(""), PRESET_UNREAD("未读"), PRESET_GROUPS("群聊"), PRESET_FRIENDS("好友"),
    PRESET_OFFICIALS("公众号"), SQL("")
}
internal data class ChatGroup(
    val id: String,
    val name: String = "",
    val members: List<String> = emptyList(),
    val type: GroupType = GroupType.MANUAL,
    val selectFields: String = "r.username",
    val whereClause: String = "",
) {
    val displayName: String get() = name.ifBlank {
        if (id == ALL_TAB_ID) "全部" else type.label.ifBlank { "分组" }
    }
}

object GroupBarStore {
    const val ID = "conversation_group_bar"
    const val PREFS = "Hchat_conversation_group_bar_config"
    const val ENABLE = "enable"
    const val STYLE = "style"
    const val GROUPS = "groups"
    const val PIN = "conversation_grouping_pin_tabs"
    const val SWIPE = "conversation_grouping_take_over_horizontal_scroll"
    const val REMEMBER = "conversation_grouping_remember_scroll_state"
    const val UNREAD = "conversation_grouping_show_unread"
    const val OFFICIAL = "conversation_grouping_include_official_unread"
    fun prefs(context: Context) = HchatStorage.preferences(context, PREFS)

    private val presets = linkedMapOf(
        "unread" to GroupType.PRESET_UNREAD, "rooms" to GroupType.PRESET_GROUPS,
        "friends" to GroupType.PRESET_FRIENDS, "official" to GroupType.PRESET_OFFICIALS,
    )
    private fun defaults() = listOf(ChatGroup(ALL_TAB_ID)) + presets.map { (key, type) ->
        ChatGroup(id = GROUP_PREFIX + key, type = type)
    }
    private fun normalize(input: List<ChatGroup>): List<ChatGroup> {
        val distinct = input.filter { it.id.isNotBlank() }.distinctBy { it.id }.map { group ->
            if (group.id == ALL_TAB_ID) ChatGroup(ALL_TAB_ID, group.name.trim())
            else group.copy(name = group.name.trim(), members = group.members.filter(String::isNotBlank).distinct())
        }
        return if (distinct.any { it.id == ALL_TAB_ID }) distinct else listOf(ChatGroup(ALL_TAB_ID)) + distinct
    }
    @Synchronized internal fun load(context: Context): List<ChatGroup> {
        val stored = prefs(context).getString(GROUPS, null) ?: return defaults()
        return runCatching {
            val array = JSONArray(stored)
            normalize(buildList {
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    val oldId = item.getString("id")
                    val legacy = !item.has("type")
                    if (legacy && oldId != "all" && !item.optBoolean("enabled", true)) continue
                    val id = when {
                        oldId == "all" -> ALL_TAB_ID
                        legacy && oldId in presets -> GROUP_PREFIX + oldId
                        else -> oldId
                    }
                    val type = if (legacy) presets[oldId] ?: GroupType.MANUAL
                        else GroupType.valueOf(item.getString("type"))
                    val name = item.optString("name").takeUnless {
                        legacy && (it == type.label || id == ALL_TAB_ID && it == "全部")
                    }.orEmpty()
                    val members = item.optJSONArray("members") ?: JSONArray()
                    add(ChatGroup(id, name, List(members.length()) { members.getString(it) }, type,
                        item.optString("selectFields", "r.username"), item.optString("whereClause")))
                }
            })
        }.getOrElse { error ->
            HLog.e("[Hchat:GroupBar] 分组配置损坏，保留原值并使用预设", error)
            defaults()
        }
    }
    internal fun save(context: Context, groups: List<ChatGroup>) {
        val array = JSONArray()
        normalize(groups).forEach { group ->
            array.put(JSONObject().put("id", group.id).put("name", group.name).put("type", group.type.name)
                .put("selectFields", group.selectFields).put("whereClause", group.whereClause)
                .put("members", JSONArray(group.members)))
        }
        prefs(context).edit().putString(GROUPS, array.toString()).apply()
    }
    @Synchronized internal fun upsert(context: Context, group: ChatGroup) {
        val entries = load(context).toMutableList()
        val index = entries.indexOfFirst { it.id == group.id }
        if (index < 0) entries.add(group) else entries[index] = group
        save(context, entries)
    }
    @Synchronized internal fun add(context: Context): Boolean {
        val entries = load(context)
        if (entries.size >= 10) return false
        var number = 1
        while (entries.any { it.id == GROUP_PREFIX + "custom_" + number }) number++
        save(context, entries + ChatGroup(GROUP_PREFIX + "custom_" + number, "分组$number"))
        return true
    }
    @Synchronized internal fun create(context: Context, name: String): ChatGroup? {
        val entries = load(context)
        if (entries.size >= 10) return null
        var number = 1
        while (entries.any { it.id == GROUP_PREFIX + "custom_" + number }) number++
        return ChatGroup(GROUP_PREFIX + "custom_" + number, name.trim().take(20).ifBlank { "分组$number" })
            .also { save(context, entries + it) }
    }
    @Synchronized internal fun delete(context: Context, id: String) {
        require(id != ALL_TAB_ID)
        save(context, load(context).filterNot { it.id == id })
    }
    @Synchronized internal fun reorder(context: Context, ids: List<String>) {
        val entries = load(context).associateBy { it.id }
        require(ids.size == entries.size && ids.toSet() == entries.keys)
        save(context, ids.map(entries::getValue))
    }
}
