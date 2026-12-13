package t.mma.hooks.items.quoteai

import android.content.Context
import android.net.Uri
import io.fastkv.FastKV
import org.json.JSONArray
import org.json.JSONObject
import t.mma.preferences.HchatStorage as Store
import t.mma.ui.miuix.HchatConfigBackup
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipFile

private var checks = 0
private var cases = 0
private lateinit var root: File
private fun expect(value: Boolean, label: String) { checks++; check(value) { label } }
private fun eq(actual: Any?, expected: Any?, label: String) = expect(actual == expected, "$label: expected=$expected actual=$actual")
private fun test(label: String, block: () -> Unit) { block(); cases++; println("PASS $label") }
private fun context(name: String) = Context(File(root, name), "com.quote.presets.$name")
private fun prefs(context: Context) = Store.preferences(context, QuoteAiSettings.PREFS_NAME)
private fun reopen(context: Context) = Context(context.dataDir, context.packageName + ".reopened." + java.util.UUID.randomUUID())
private fun config(index: Int) = QuoteAiConfig(
    baseUrl = "https://chat-$index.example/v1", apiKey = " chat-secret-$index ",
    protocol = listOf("openai_chat", "anthropic", "gemini", "openai_responses")[index % 4],
    model = "chat-model-$index", imageProtocol = listOf("openai_images", "ark_images", "gemini")[index % 3],
    imageModel = "image-model-$index", systemPrompt = "系统提示$index\n保留空格  ", timeoutSeconds = 120 + index,
    imageBaseUrl = "https://image-$index.example/v1", imageApiKey = " image-secret-$index ",
    imageRemoveWatermark = index % 2 == 1
)
private fun globals(context: Context) = prefs(context).all.filterKeys { it in setOf("enabled", "keyword", "image_keyword") }
private fun seedGlobals(context: Context) {
    prefs(context).edit().putBoolean("enabled", true).putString("keyword", "#聊自定义")
        .putString("image_keyword", "#画自定义").putString("unrelated-user-value", "KEEP").commit()
}
private inline fun fail(label: String, block: () -> Unit) {
    var error: Exception? = null
    try { block() } catch (caught: Exception) { error = caught }
    expect(error is IllegalArgumentException || error is IllegalStateException, label)
}
private fun stateJson(context: Context) = JSONObject(prefs(context).getString(QuoteAiSettings.KEY_PRESETS, null)!!)
private fun installJson(context: Context, value: String) { prefs(context).edit().putString(QuoteAiSettings.KEY_PRESETS, value).commit() }

fun main(args: Array<String>) {
    root = File(args[0]).apply { mkdirs() }
    if (args.getOrNull(1) == "restart") {
        val active = context("restart-active")
        val state = QuoteAiSettings.loadPresets(active)
        eq(state.presets.size, 5, "five sets survive real JVM restart")
        eq(state.activeId, state.presets[2].id, "active ID survives real restart")
        eq(QuoteAiSettings.load(active), config(3), "active flat fields survive real restart")
        val empty = context("restart-empty")
        eq(QuoteAiSettings.loadPresets(empty), QuoteAiPresetState(emptyList(), null), "deleted sets remain deleted after real restart")
        eq(QuoteAiSettings.load(empty), QuoteAiConfig(), "deleted active fields stay cleared after real restart")
        val draft = context("restart-empty-draft")
        eq(QuoteAiSettings.loadPresets(draft), QuoteAiPresetState(emptyList(), null), "nonempty flat draft never revives deleted sets")
        eq(QuoteAiSettings.load(draft), config(9), "post-deletion draft preserved")
        println("PASS restart checks=$checks (fresh JVM, file-backed preferences)")
        return
    }

    test("empty migration marker, global separation and no repeated migration") {
        val c = context("empty"); seedGlobals(c)
        val before = globals(c)
        val start = FastKV.commits.size
        eq(QuoteAiSettings.loadPresets(c), QuoteAiPresetState(emptyList(), null), "fresh table")
        expect(prefs(c).contains(QuoteAiSettings.KEY_PRESETS), "explicit empty marker")
        eq(FastKV.commits.size - start, 1, "one migration transaction")
        eq(globals(c), before, "migration globals untouched")
        val after = FastKV.commits.size
        QuoteAiSettings.loadPresets(c)
        eq(FastKV.commits.size, after, "read-only repeat")
        QuoteAiSettings.save(c, config(1))
        eq(QuoteAiSettings.loadPresets(reopen(c)).presets.size, 0, "flat draft does not revive marker")
        eq(QuoteAiSettings.load(c), config(1), "flat draft still used")
    }
    test("legacy migration keeps independent fields and does not alter global trigger tokens") {
        val c = context("legacy"); seedGlobals(c)
        prefs(c).edit().putString("base_url", "https://old.example/v1").putString("api_key", "old-key")
            .putString("model", "old-model").putString("protocol", "anthropic").putString("image_protocol", "gemini")
            .putString("system_prompt", "legacy prompt").putInt("timeout_seconds", 321)
            .putBoolean("image_remove_watermark", true).commit()
        val global = globals(c)
        val start = FastKV.commits.size
        val state = QuoteAiSettings.loadPresets(c)
        eq(FastKV.commits.size - start, 1, "single atomic migration")
        val migrated = state.presets.single()
        eq(migrated.name, "默认方案", "migration name")
        eq(migrated.id, state.activeId, "migration active ID")
        eq(migrated.config.imageBaseUrl, migrated.config.baseUrl, "old shared site migrated")
        eq(migrated.config.imageApiKey, migrated.config.apiKey, "old shared key migrated")
        eq(migrated.config.imageModel, "old-model", "old shared model migrated")
        expect(migrated.config.imageRemoveWatermark, "legacy watermark retained")
        eq(QuoteAiSettings.load(c), migrated.config, "runtime flat compatibility")
        eq(QuoteAiSettings.loadPresets(reopen(c)), state, "migration ID stable after reopening")
        eq(globals(c), global, "migration globals retained")
        val blank = context("legacy-image-explicit-blank")
        QuoteAiSettings.save(blank, config(1).copy(imageBaseUrl = "", imageApiKey = "", imageModel = ""))
        val blankState = QuoteAiSettings.loadPresets(blank)
        eq(blankState.presets.single().config.imageBaseUrl, "", "intentional blank image URL")
        eq(blankState.presets.single().config.imageApiKey, "", "intentional blank image key")
        eq(blankState.presets.single().config.imageModel, "", "intentional blank image model")
        val whitespace = context("legacy-normalize")
        prefs(whitespace).edit().putString("base_url", "  https://trim-old.example  ")
            .putString("model", "  trim-model  ").putString("protocol", " ").commit()
        val normalized = QuoteAiSettings.loadPresets(whitespace).presets.single().config
        eq(normalized.baseUrl, "https://trim-old.example", "legacy normalization")
        eq(QuoteAiSettings.load(whitespace), normalized, "migration normalized JSON and flat fields agree")
    }
    test("legacy flat-only save stays flat-only until presets are opened") {
        val c = context("flat-only")
        QuoteAiSettings.save(c, config(1))
        expect(!prefs(c).contains(QuoteAiSettings.KEY_PRESETS), "old flat save has no preset side effect")
        eq(QuoteAiSettings.load(c), config(1), "flat API compatibility")
        val state = QuoteAiSettings.loadPresets(c)
        eq(state.presets.single().config, config(1), "later UI migration uses latest flat settings")
    }
    test("five complete sets, explicit sixth failure, no ID replacement or global changes") {
        val c = context("five"); seedGlobals(c)
        val global = globals(c)
        var state = QuoteAiSettings.loadPresets(c)
        for (index in 1..5) {
            val start = FastKV.commits.size
            state = QuoteAiSettings.savePreset(c, null, "方案$index", config(index))
            eq(FastKV.commits.size - start, 1, "one save transaction")
            eq(state.presets.size, index, "set count")
            eq(state.activeId, state.presets.last().id, "save activates")
            eq(QuoteAiSettings.load(c), config(index), "all active fields updated")
            val changed = FastKV.commits.last().second
            expect("presets_json" in changed && "image_remove_watermark" in changed, "JSON and flat fields share editor")
            expect(changed.none { it in global.keys }, "no global field in transaction")
        }
        val before = prefs(c).all
        fail("sixth set must fail") { QuoteAiSettings.savePreset(c, null, "第六套", config(6)) }
        eq(prefs(c).all, before, "sixth failure exact unchanged prefs")
        eq(QuoteAiSettings.loadPresets(c), state, "fifth set retained")
        eq(globals(c), global, "all global settings unchanged")
        eq(prefs(c).getString("unrelated-user-value", ""), "KEEP", "unrelated prefs untouched")
    }
    test("editing stable ID at capacity, normalization and independent secrets") {
        val c = context("five")
        val original = QuoteAiSettings.loadPresets(c)
        val id = original.presets[1].id
        val dirty = config(20).copy(baseUrl = "  https://trim.example/v1  ", apiKey = " secret with spaces ",
            model = " model-20 ", protocol = "  ", imageModel = " image-20 ", imageProtocol = " ",
            imageBaseUrl = " https://image-trim.example/v1 ", timeoutSeconds = 999)
        val state = QuoteAiSettings.savePreset(c, id, "  修改名称  ", dirty)
        eq(state.presets.map { it.id }, original.presets.map { it.id }, "stable identity and order")
        eq(state.presets[1].name, "修改名称", "trim name")
        val saved = state.presets[1].config
        eq(saved.baseUrl, "https://trim.example/v1", "trim site")
        eq(saved.apiKey, dirty.apiKey, "secret bytes preserved")
        eq(saved.imageApiKey, dirty.imageApiKey, "independent image secret")
        eq(saved.protocol, "openai_chat", "default blank chat protocol")
        eq(saved.imageProtocol, "openai_images", "default blank image protocol")
        eq(saved.timeoutSeconds, 900, "timeout clamped")
        eq(QuoteAiSettings.load(c), saved, "runtime reflects edit")
        eq(state.presets[0], original.presets[0], "other complete set unchanged")
        fail("unknown edit ID") { QuoteAiSettings.savePreset(c, "missing", "name", config(6)) }
        fail("blank name") { QuoteAiSettings.savePreset(c, id, "  ", config(6)) }
    }
    test("switch every saved field immediately; flat save updates only active preset") {
        val c = context("five")
        var state = QuoteAiSettings.loadPresets(c)
        for (preset in state.presets) {
            state = QuoteAiSettings.selectPreset(c, preset.id)
            eq(state.activeId, preset.id, "active selection")
            eq(QuoteAiSettings.load(c), preset.config, "whole config applied")
        }
        val old = state
        val selected = state.activeId!!
        QuoteAiSettings.save(c, config(21))
        state = QuoteAiSettings.loadPresets(c)
        eq(state.presets.first { it.id == selected }.config, config(21), "flat save syncs active")
        eq(state.presets.filter { it.id != selected }, old.presets.filter { it.id != selected }, "flat save leaves inactive")
        val before = prefs(c).all
        fail("unknown selection") { QuoteAiSettings.selectPreset(c, "missing") }
        fail("unknown deletion") { QuoteAiSettings.deletePreset(c, "missing") }
        eq(prefs(c).all, before, "unknown IDs do not mutate")
    }
    test("delete inactive preserves active flat config and never clears another set") {
        val c = context("five")
        val state = QuoteAiSettings.loadPresets(c)
        val active = QuoteAiSettings.load(c)
        val victim = state.presets.first { it.id != state.activeId }
        val next = QuoteAiSettings.deletePreset(c, victim.id)
        eq(next.activeId, state.activeId, "active unchanged")
        eq(QuoteAiSettings.load(c), active, "flat remains unchanged")
        eq(next.presets, state.presets.filter { it.id != victim.id }, "only whole victim removed")
        eq(FastKV.commits.last().second, setOf("presets_json"), "inactive delete writes only JSON")
    }
    test("delete active chooses next, tail wraps to first, delete all clears runtime and restart") {
        val c = context("delete-active"); seedGlobals(c)
        val global = globals(c)
        var state = QuoteAiSettings.loadPresets(c)
        for (index in 1..4) state = QuoteAiSettings.savePreset(c, null, "删除测试$index", config(index))
        state = QuoteAiSettings.selectPreset(c, state.presets[1].id)
        val successor = state.presets[2]
        state = QuoteAiSettings.deletePreset(c, state.activeId!!)
        eq(state.activeId, successor.id, "select original next slot")
        eq(QuoteAiSettings.load(c), successor.config, "successor whole config")
        state = QuoteAiSettings.selectPreset(c, state.presets.last().id)
        val first = state.presets.first()
        state = QuoteAiSettings.deletePreset(c, state.activeId!!)
        eq(state.activeId, first.id, "tail wraps to first")
        while (state.presets.isNotEmpty()) state = QuoteAiSettings.deletePreset(c, state.activeId!!)
        eq(state, QuoteAiPresetState(emptyList(), null), "explicit empty state")
        eq(QuoteAiSettings.load(c), QuoteAiConfig(), "all connection/request fields cleared")
        eq(globals(c), global, "delete never changes global switches/keywords")
        eq(QuoteAiSettings.loadPresets(reopen(c)), state, "empty remains empty on reopen")
        QuoteAiSettings.save(c, config(9))
        eq(QuoteAiSettings.loadPresets(reopen(c)), state, "new nonempty draft cannot resurrect sets")
    }
    test("missing optional JSON fields remain compatible and explicit image blanks remain independent") {
        val c = context("schema")
        val entry = JSONObject().put("id", "stable-old-id").put("name", "旧方案")
            .put("config", JSONObject().put("baseUrl", "https://old.example").put("apiKey", "old-key").put("model", "old-model"))
        installJson(c, JSONObject().put("presets", JSONArray().put(entry)).toString())
        var state = QuoteAiSettings.loadPresets(c)
        eq(state.activeId, "stable-old-id", "missing active chooses first")
        eq(state.presets.single().config.imageBaseUrl, "https://old.example", "missing image site legacy fallback")
        eq(state.presets.single().config.imageModel, "old-model", "missing image model legacy fallback")
        expect(!state.presets.single().config.imageRemoveWatermark, "missing watermark defaults off")
        eq(state.presets.single().config.timeoutSeconds, 120, "missing timeout default")
        entry.getJSONObject("config").put("imageBaseUrl", "").put("imageApiKey", "").put("timeoutSeconds", 0)
        installJson(c, JSONObject().put("schemaVersion", 1).put("activeId", "stable-old-id").put("presets", JSONArray().put(entry)).toString())
        state = QuoteAiSettings.selectPreset(c, "stable-old-id")
        eq(state.presets.single().config.imageBaseUrl, "", "explicit image blank preserved")
        eq(state.presets.single().config.imageModel, "", "independent missing image model default")
        eq(state.presets.single().config.timeoutSeconds, 1, "old timeout normalized")
        eq(QuoteAiSettings.load(c), state.presets.single().config, "compatible select writes runtime")
    }
    test("corrupt JSON, unknown versions and invalid references fail without destroying original bytes") {
        val c = context("corrupt"); seedGlobals(c); QuoteAiSettings.save(c, config(1))
        val valid = QuoteAiSettings.loadPresets(c)
        val raw = prefs(c).getString("presets_json", "")!!
        val corrupt = listOf(
            "", "{bad json", "[]", raw + " trailing", "null",
            JSONObject(raw).put("schemaVersion", 2).toString(),
            JSONObject(raw).put("schemaVersion", "1").toString(),
            JSONObject(raw).put("activeId", "missing").toString(),
            JSONObject(raw).put("presets", JSONArray().put(JSONObject(raw).getJSONArray("presets").get(0)).put(JSONObject(raw).getJSONArray("presets").get(0))).toString(),
            JSONObject(raw).apply { getJSONArray("presets").getJSONObject(0).getJSONObject("config").put("imageRemoveWatermark", "true") }.toString(),
            JSONObject(raw).apply { getJSONArray("presets").getJSONObject(0).getJSONObject("config").put("timeoutSeconds", 1.5) }.toString(),
            JSONObject(raw).put("presets", JSONArray().apply { repeat(6) { put(JSONObject().put("id", "id-$it").put("name", "n").put("config", JSONObject())) } }).toString()
        )
        for (value in corrupt) {
            installJson(c, value)
            val before = prefs(c).all
            fail("load invalid JSON") { QuoteAiSettings.loadPresets(c) }
            fail("save must not overwrite invalid JSON") { QuoteAiSettings.savePreset(c, null, "x", config(2)) }
            fail("flat save must not overwrite invalid JSON") { QuoteAiSettings.save(c, config(2)) }
            fail("delete must not overwrite invalid JSON") { QuoteAiSettings.deletePreset(c, valid.activeId!!) }
            eq(prefs(c).all, before, "invalid JSON exact preserved")
            eq(QuoteAiSettings.load(c), config(1), "flat runtime remains readable despite damaged presets")
        }
    }
    test("commit failures before/after mutation, thrown errors and readback mismatch restore exact prefs") {
        val c = context("faults"); seedGlobals(c)
        var state = QuoteAiSettings.loadPresets(c)
        state = QuoteAiSettings.savePreset(c, null, "一", config(1))
        state = QuoteAiSettings.savePreset(c, null, "二", config(2))
        for (fault in listOf("false-clean", "false-mutated", "throw-mutated", "readback")) {
            val operations: List<() -> Unit> = listOf(
                { QuoteAiSettings.savePreset(c, null, "新", config(3)) },
                { QuoteAiSettings.savePreset(c, state.activeId, "改", config(4)) },
                { QuoteAiSettings.selectPreset(c, state.presets.first().id) },
                { QuoteAiSettings.deletePreset(c, state.activeId!!) },
                { QuoteAiSettings.save(c, config(5)) }
            )
            for (operation in operations) {
                val before = prefs(c).all
                FastKV.fault = fault
                fail("$fault transaction reported failure", operation)
                eq(prefs(c).all, before, "$fault exact memory rollback")
                eq(prefs(reopen(c)).all, before, "$fault exact disk rollback")
            }
        }
        for (fault in listOf("false-clean", "false-mutated", "throw-mutated")) {
            val legacy = context("migration-$fault")
            prefs(legacy).edit().putString("base_url", "https://legacy.example").putString("model", "legacy").commit()
            val before = prefs(legacy).all
            FastKV.fault = fault
            fail("migration failure") { QuoteAiSettings.loadPresets(legacy) }
            eq(prefs(legacy).all, before, "migration marker and image fallback rolled back")
            expect(!prefs(legacy).contains("presets_json"), "failed migration keeps marker absent")
        }
    }
    test("synchronized concurrent creation enforces five-set capacity") {
        val c = context("concurrent"); QuoteAiSettings.loadPresets(c)
        val gate = CountDownLatch(1); val errors = CopyOnWriteArrayList<Throwable>()
        val threads = (1..12).map { index -> Thread {
            gate.await()
            try { QuoteAiSettings.savePreset(c, null, "并发$index", config(index)) } catch (error: Throwable) { errors.add(error) }
        }.apply { start() } }
        gate.countDown(); threads.forEach { it.join() }
        val state = QuoteAiSettings.loadPresets(c)
        eq(state.presets.size, 5, "concurrent table bounded")
        eq(state.presets.map { it.id }.distinct().size, 5, "concurrent stable identities")
        eq(errors.size, 7, "seven explicit overflow errors")
        expect(errors.all { it is IllegalArgumentException }, "overflow error type")
        eq(QuoteAiSettings.load(c), state.presets.first { it.id == state.activeId }.config, "flat and selected table agree")
    }
    test("production HchatStorage discovers JSON and watermark; production ZIP backup round trip") {
        val c = context("backup-source"); seedGlobals(c)
        var state = QuoteAiSettings.loadPresets(c)
        for (index in 1..5) state = QuoteAiSettings.savePreset(c, null, "备份$index", config(index))
        state = QuoteAiSettings.selectPreset(c, state.presets[2].id)
        expect(QuoteAiSettings.PREFS_NAME in Store.backupPreferenceNames(c), "production storage automatic discovery")
        val raw = prefs(c).getString("presets_json", null)
        val zip = File(root, "presets.zip")
        eq(HchatConfigBackup.exportToUri(c, Uri(zip)).stores, 1, "production export one store")
        ZipFile(zip).use { archive ->
            val manifest = JSONObject(archive.getInputStream(archive.getEntry("config.json")).bufferedReader().readText())
            val fields = manifest.getJSONObject("prefs").getJSONObject(QuoteAiSettings.PREFS_NAME)
            eq(fields.getJSONObject("presets_json").getString("value"), raw, "exact JSON bytes in archive")
            expect(fields.getJSONObject("image_remove_watermark").getBoolean("value"), "watermark boolean in archive")
        }
        val restored = context("backup-restored")
        eq(HchatConfigBackup.importFromUri(restored, Uri(zip)).stores, 1, "production import")
        eq(QuoteAiSettings.loadPresets(restored), state, "all IDs names complete configs restored")
        eq(QuoteAiSettings.load(restored), config(3), "flat active restored")
        eq(globals(restored), globals(c), "global switches/keywords restored separately")
        eq(prefs(restored).getString("presets_json", null), raw, "exact JSON persisted after import")
        while (state.presets.isNotEmpty()) state = QuoteAiSettings.deletePreset(c, state.activeId!!)
        val emptyZip = File(root, "empty-presets.zip")
        HchatConfigBackup.exportToUri(c, Uri(emptyZip))
        HchatConfigBackup.importFromUri(restored, Uri(emptyZip))
        eq(QuoteAiSettings.loadPresets(reopen(restored)), state, "empty backup never revives old five sets")
        eq(QuoteAiSettings.load(restored), QuoteAiConfig(), "empty backup clears active connections")
    }
    test("prepare actual fresh-JVM restart fixtures") {
        val active = context("restart-active")
        var state = QuoteAiSettings.loadPresets(active)
        for (index in 1..5) state = QuoteAiSettings.savePreset(active, null, "重启$index", config(index))
        QuoteAiSettings.selectPreset(active, state.presets[2].id)
        for (name in listOf("restart-empty", "restart-empty-draft")) {
            val empty = context(name)
            val only = QuoteAiSettings.savePreset(empty, null, "删除", config(1))
            QuoteAiSettings.deletePreset(empty, only.activeId!!)
            if (name.endsWith("draft")) QuoteAiSettings.save(empty, config(9))
        }
    }
    println("PASS quote-ai presets cases=$cases checks=$checks (production Models + HchatStorage + ConfigBackup; real org.json)")
}
