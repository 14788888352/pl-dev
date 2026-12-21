#!/usr/bin/env python3
"""Run the production 1970 GroupBarStore on the JVM, without Gradle or device I/O.

Set JAVA_HOME, KOTLIN_LIB_DIR and JSON_JAR. Only Android preferences and logging
are fixtures; the group models, normalization and JSON codec are production code.
List projections and adapter behavior are covered by test_grouping_1970.py.
"""
from pathlib import Path
import os
import subprocess
import tempfile

from check_folded_header_sdk import compile_kotlin, write_stubs

ROOT = Path(__file__).resolve().parents[1]
STORE = ROOT / 'app/src/main/java/t/mma/hooks/items/groupbar/GroupBarStore.kt'

STUBS = {
    'Context.kt': '''package android.content
class Context(val prefs: Prefs = Prefs())
typealias SharedPreferences = Prefs
class Prefs(val data: MutableMap<String, String> = mutableMapOf()) {
    var writes = 0
    fun getBoolean(key: String, fallback: Boolean) = data[key]?.toBooleanStrict() ?: fallback
    fun getInt(key: String, fallback: Int) = data[key]?.toInt() ?: fallback
    fun getString(key: String, fallback: String?) = data[key] ?: fallback
    fun edit() = Editor()
    inner class Editor {
        private val pending = mutableMapOf<String, String>()
        fun putString(key: String, value: String) = apply { pending[key] = value }
        fun apply() { data.putAll(pending); writes++ }
    }
}
''',
    'Storage.kt': '''package t.mma.preferences
import android.content.Context
object HchatStorage {
    fun preferences(context: Context, name: String) = context.prefs.also {
        check(name == "Hchat_conversation_group_bar_config")
    }
}
''',
    'Log.kt': '''package t.mma.utils
object HLog {
    val errors = mutableListOf<Throwable>()
    fun e(message: String, error: Throwable) { errors += error }
}
''',
}

TEST = r'''package t.mma.hooks.items.groupbar
import android.content.Context
import android.content.Prefs
import org.json.JSONArray
import t.mma.utils.HLog
import t.mma.hooks.items.groupbar.GroupBarStore as Store

private const val ALL = "wekit_group_all"
private const val UNREAD = "wekit_group_unread"
private const val ROOMS = "wekit_group_rooms"
private const val FRIENDS = "wekit_group_friends"
private const val OFFICIAL = "wekit_group_official"
private val defaults = listOf(
    ChatGroup(ALL), ChatGroup(UNREAD, type = GroupType.PRESET_UNREAD),
    ChatGroup(ROOMS, type = GroupType.PRESET_GROUPS), ChatGroup(FRIENDS, type = GroupType.PRESET_FRIENDS),
    ChatGroup(OFFICIAL, type = GroupType.PRESET_OFFICIALS),
)
private fun stored(raw: String) = Context(Prefs(mutableMapOf("groups" to raw)))
private fun persisted(c: Context) = Store.load(stored(c.prefs.data.getValue("groups")))

private fun migration() {
    val fresh = Context()
    check(Store.load(fresh) == defaults && fresh.prefs.writes == 0)
    check(defaults.map { it.displayName } == listOf("全部", "未读", "群聊", "好友", "公众号"))
    val raw = """[
        {"id":"friends","name":" 好伙伴 "}, {"id":"rooms","name":"群聊"},
        {"id":"all","name":"全部","enabled":false,"members":["ignored"]},
        {"id":"official","name":"公众号"}, {"id":"unread","name":"未读"},
        {"id":"custom_1","name":" 我的朋友 ","members":["alice"," ","room@chatroom","alice"]},
        {"id":"custom_1","name":"duplicate"}, {"id":"hidden","enabled":false}, {"id":" "}
    ]"""
    val app = stored(raw)
    val expected = listOf(defaults[3].copy(name = "好伙伴"), defaults[2], defaults[0], defaults[4],
        defaults[1], ChatGroup("custom_1", "我的朋友", listOf("alice", "room@chatroom")))
    check(Store.load(app) == expected)
    check(app.prefs.data["groups"] == raw && app.prefs.writes == 0)
    Store.save(app, Store.load(app))
    check(app.prefs.writes == 1 && persisted(app) == expected)
    val saved = JSONArray(app.prefs.data.getValue("groups"))
    check(saved.length() == expected.size)
    expected.forEachIndexed { i, group ->
        val item = saved.getJSONObject(i)
        check(item.getString("id") == group.id && item.getString("type") == group.type.name)
        check(!item.has("enabled") && item.getJSONArray("members").length() == group.members.size)
    }
    val disabled = stored("""[{"id":"rooms","enabled":false},{"id":"friends"}]""")
    check(Store.load(disabled) == listOf(defaults[0], defaults[3]))
    check(Store.load(stored("[]")) == listOf(defaults[0]))
    // Explicitly typed IDs are not legacy preset names.
    check(Store.load(stored("""[{"id":"friends","type":"MANUAL"}]""")) ==
        listOf(ChatGroup(ALL), ChatGroup("friends")))
}

private fun edits() {
    val app = Context()
    val manual = ChatGroup("custom", "联络人", listOf("friend", "room@chatroom"))
    val sql = ChatGroup("query", "优先", type = GroupType.SQL,
        selectFields = "r.username AS username", whereClause = "r.type = 1")
    Store.save(app, listOf(manual.copy(name = " 联络人 ", members = manual.members + listOf("", "friend")),
        manual.copy(name = "duplicate"), ChatGroup(" "), sql))
    check(persisted(app) == listOf(ChatGroup(ALL), manual, sql))
    val renamed = manual.copy(name = "自定义昵称", members = listOf("bob"))
    Store.upsert(app, renamed)
    Store.upsert(app, sql.copy(whereClause = "r.type = 2"))
    Store.upsert(app, sql.copy(id = ALL, name = " 所有 ", members = listOf("ignored")))
    val entries = listOf(ChatGroup(ALL, "所有"), renamed, sql.copy(whereClause = "r.type = 2"))
    check(persisted(app) == entries)
    val ids = entries.reversed().map { it.id }
    Store.reorder(app, ids)
    check(persisted(app) == entries.reversed())
    val writes = app.prefs.writes
    for (invalid in listOf(ids.drop(1), ids + "extra", ids.dropLast(1) + ids.first(), ids.dropLast(1) + "foreign")) {
        check(runCatching { Store.reorder(app, invalid) }.exceptionOrNull() is IllegalArgumentException)
    }
    check(runCatching { Store.delete(app, ALL) }.exceptionOrNull() is IllegalArgumentException)
    check(app.prefs.writes == writes && persisted(app) == entries.reversed())
    Store.delete(app, manual.id)
    check(persisted(app) == listOf(entries.last(), entries.first()))
}

private fun capacity() {
    val app = Context()
    repeat(5) { i ->
        check(Store.add(app))
        check(persisted(app).last() == ChatGroup("wekit_group_custom_${i + 1}", "分组${i + 1}"))
    }
    val full = persisted(app)
    check(full.size == 10 && full.take(5) == defaults)
    check(!Store.add(app) && Store.create(app, "extra") == null)
    check(app.prefs.writes == 5 && persisted(app) == full)
    val hole = full[6]
    Store.delete(app, hole.id)
    check(Store.create(app, "  ") == hole && persisted(app) == full - hole + hole)
    Store.delete(app, hole.id)
    val longName = "名".repeat(25)
    val created = Store.create(app, "  $longName  ")!!
    check(created == hole.copy(name = longName.take(20)) && persisted(app).last() == created)
    check(persisted(app).map { it.id }.distinct().size == 10)
}

private fun corruptInput() {
    check(HLog.errors.isEmpty())
    for (raw in listOf("not JSON", "{}", "[{}]", """[{"id":"all"},{"id":"bad","type":"UNKNOWN"}]""")) {
        val app = stored(raw)
        check(Store.load(app) == defaults && app.prefs.data["groups"] == raw && app.prefs.writes == 0)
        check(HLog.errors.size == 1)
        HLog.errors.clear()
    }
}

private fun liveOptionsAndViewport() {
    val prefs = Prefs()
    val defaults = GroupBarOptions(false, false, true, true, false, true, false)
    check(GroupBarOptions.read(prefs) == defaults)
    prefs.data.putAll(mapOf(Store.ENABLE to "true", Store.STYLE to "1", Store.PIN to "false",
        Store.SWIPE to "false", Store.REMEMBER to "true", Store.UNREAD to "false", Store.OFFICIAL to "true"))
    check(GroupBarOptions.read(prefs) == GroupBarOptions(true, true, false, false, true, false, true))
    prefs.data.clear()
    check(GroupBarOptions.read(prefs) == defaults)
    for (base in listOf(-7, 0, 40)) for (title in listOf(70, 130, 320)) {
        val viewport = GroupBarViewport()
        var margin = base
        for (height in listOf(48, 62, 48, 96)) {
            margin = viewport.margin(margin, height)
            check(margin == base + height)
            repeat(500) { check(viewport.margin(margin, height) == margin) }
            check(viewport.top(title, null, false) == title)
            for (scroll in listOf(-90, 0, 14, height, 1000)) {
                val first = title + margin - base - scroll
                check(viewport.top(title, first, true) == title)
                check(viewport.top(title, first, false) == title - maxOf(scroll, 0))
                if (scroll == 0) check(first == viewport.top(title, first, true) + height)
            }
        }
        check(viewport.margin(margin, 0) == base)
        check(viewport.margin(base, 0) == base)
        check(viewport.margin(base, 48) == base + 48)
        check(viewport.margin(123, 48) == 171)
        check(viewport.margin(171, 0) == 123)
    }
    println("PASS production seven live options and viewport: pin, scroll, resize, reset, host replacement, teardown")
}

fun main() {
    liveOptionsAndViewport()
    migration()
    edits()
    capacity()
    corruptInput()
    println("PASS production GroupBarStore: 1970 legacy IDs, typed JSON, edit/delete/reorder, " +
        "10-group cap, numbering, integrity and corrupt-input preservation")
}
'''


def main():
    json_jar = Path(os.environ.get('JSON_JAR') or '/tmp/backup-json.jar')
    if not json_jar.is_file():
        raise FileNotFoundError('Set JSON_JAR to an existing org.json jar')
    with tempfile.TemporaryDirectory(prefix='groupbar-store-', dir=os.getenv('HCHAT_TEST_TMP')) as folder:
        temp = Path(folder)
        fixtures = write_stubs(temp, {**STUBS, 'Test.kt': TEST})
        java, stdlib, classes = compile_kotlin(temp, [STORE, STORE.with_name('GroupBarOptions.kt'),
            STORE.with_name('GroupBarViewport.kt'), *fixtures], [json_jar])
        classpath = os.pathsep.join(map(str, [classes, stdlib, json_jar]))
        subprocess.run([java, '-cp', classpath, 't.mma.hooks.items.groupbar.TestKt'],
                       check=True, timeout=15)


if __name__ == '__main__':
    main()
