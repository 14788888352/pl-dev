package t.mma.hooks.items.monetengine.engine

import org.json.JSONObject
import t.mma.utils.HLog
import java.io.File
import java.nio.file.Files

private fun checkGraph() {
    fun node(id: Int, day: Long, night: Long? = null) = MonetResourceNode(id, MonetResourceKey("color", "c$id"),
        buildList {
            add(MonetConfiguredValue("", MonetResourceValue.Literal("COLOR_ARGB8", day)))
            if (night != null) add(MonetConfiguredValue("-night", MonetResourceValue.Literal("COLOR_ARGB8", night)))
        })
    val graph = MonetResourceGraph(
        listOf(node(1, 0x1107c160), node(2, 0x8007c160, 0xcc07c160), node(3, 0x2207c160, 0xff999999),
            node(4, 0xff07c160), node(5, 0x5507c160), node(6, 0x9907c161)),
        typeNames = listOf("color", "?2"), specFlags = mapOf(1 to 0x44000000),
    ).withXmlTree(2, MonetXmlElement("item", attributes = listOf(
        MonetXmlAttribute(null, "color", null, "REFERENCE", MonetResourceValue.Reference(1)),
    ), children = emptyList()))
    check(graph.typeNames == listOf("color", "?2") && graph.specFlags(1) == 0x44000000 && graph.specFlags(6) == 0)
    check(graph.incoming(1) == setOf(2) && graph.outgoing(2) == setOf(1))
    val tints = MonetResourceResolver.brandTints(graph, setOf(5))
    check(tints.map { Triple(it.binding.id, it.lightAlpha, it.nightAlpha) } ==
        listOf(Triple(1, 17, 17), Triple(2, 128, 204), Triple(3, 34, null)))
    check(tints.first().binding.specFlags == 0x44000000)
    check(MonetResourceResolver.checkboxes(graph).isEmpty())
    check(MonetStructureMatcher.roleIds.size == MONET_RULES.size)
}

private fun checkCache(dir: File) = with(MonetResourceResolver) {
    val apk = File(dir, "base.apk").apply { writeText("base") }
    val split = File(dir, "split.apk").apply { writeText("split") }
    val paths = listOf(apk, split)
    val fp = fingerprint(paths, "host")
    check(fp.matches(Regex("[0-9a-f]{32}")))
    check(fp == fingerprint(listOf(File(dir, "./base.apk"), split), "host"))
    check(fp != fingerprint(paths, "other") && fp != fingerprint(paths.reversed(), "host"))
    check(fp != fingerprint(listOf(apk), "host"))
    check(split.setLastModified(split.lastModified() - 60_000))
    check(fp != fingerprint(paths, "host"))
    val changed = fingerprint(paths, "host")
    split.appendText("!")
    check(changed != fingerprint(paths, "host"))
    check(load(dir, fp) == null && HLog.errors == 0)

    val color = MonetBinding(0x7f010001, "color", "色值", listOf("", "-night"), Int.MIN_VALUE)
    val drawable = MonetBinding(0x7f020002, "drawable", "selector", listOf("-xxhdpi"), 0)
    val bare = MonetBindings(fp, listOf("color", "drawable"), mapOf("test" to color), listOf("missing"))
    val full = bare.copy(tints = listOf(MonetTint(color, 99, null), MonetTint(color, 128, 0)),
        checkboxes = listOf(MonetCheckbox(drawable, 1, 2, 3)), layouts = listOf(MonetLayout(
            MonetBinding(0x7f030003, "layout", "contact_row", listOf("", "-land"), 0x400), listOf(
                MonetLayoutConfig("", "AAECAw==", listOf(listOf(0), listOf(1, 2))),
                MonetLayoutConfig("-land", "BAUGBw==", listOf(emptyList())),
            ),
        )))
    val file = bindingsFile(dir, fp)
    check(file.name == "bindings-$fp.json")
    store(dir, bare)
    check(load(dir, fp) == bare)
    val json = JSONObject(file.readText())
    check(!json.has("tints") && !json.has("checkboxes") && !json.has("layouts"))
    file.writeText(json.put("futureKey", 1).toString())
    check(load(dir, fp) == bare)
    store(dir, full)
    check(load(dir, fp) == full)
    val encoded = JSONObject(file.readText())
    check(encoded.getJSONArray("tints").getJSONObject(0).get("nightAlpha") == JSONObject.NULL)
    file.writeText(encoded.put("fingerprint", "stale").toString())
    check(load(dir, fp) == null && HLog.errors == 0)
    val badCases = listOf(
        "{",
        json.put("tints", true).toString(),
        json.apply { remove("tints"); remove("roles") }.toString(),
    )
    for (bad in badCases) {
        file.writeText(bad)
        check(load(dir, fp) == null)
    }
    check(HLog.errors == badCases.size)
    store(dir, full)
    check(load(dir, fp) == full && dir.listFiles().orEmpty().none { it.extension == "tmp" })
}

fun main(args: Array<String>) {
    checkGraph()
    val dir = File(args.single()).apply { mkdirs() }
    checkCache(Files.createTempDirectory(dir.toPath(), "bindings-").toFile())
    println("PASS: type pool, spec flags, XML references, brand alpha, fingerprint invalidation, cache round trips and recovery")
}
