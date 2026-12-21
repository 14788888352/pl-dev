// The runner compiles this same fixture in the production and optional upstream packages.
import com.reandroid.apk.ApkModule
import com.reandroid.arsc.coder.ComplexUtil
import com.reandroid.arsc.coder.UnitDimension
import com.reandroid.arsc.value.ValueType
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

private const val PRIMARY = "theme.color.system-primary-light--system-primary-dark.slot-01"
private const val NIGHT_ONLY = "theme.color.unknown--10ffffff.slot-01"
private const val INCOMING = "chat.bubble.incoming.normal"
private const val OUTGOING = "chat.bubble.outgoing.normal"
private val types = listOf("attr", "drawable", "mipmap", "layout", "anim", "color", "string", "style")

private fun fixture(): MonetBindings {
    val roles = MONET_RULES.filter { it.type == "drawable" || it.type == "color" }.mapIndexed { i, rule ->
        val binding = when (rule.id) {
            PRIMARY -> MonetBinding(0x7f060001, "color", "theme_primary", listOf("", "-night", "-zh-rCN"), 0)
            NIGHT_ONLY -> MonetBinding(0x7f060002, "color", "night_only", listOf(""), 0)
            INCOMING -> MonetBinding(0x7f020a17, "drawable", "bubble_in", listOf("-xxhdpi-v26"), 0x800)
            else -> MonetBinding((0x7f000000 or ((types.indexOf(rule.type) + 1) shl 16)) + 256 + i,
                rule.type, "host_$i", emptyList(), 0)
        }
        rule.id to binding
    }.toMap()
    return MonetBindings("fixture", types, roles, emptyList(), tints = listOf(
        MonetTint(MonetBinding(0x7f060004, "color", "highlight", listOf("", "-night"), 0), 77, 45),
        MonetTint(MonetBinding(0x7f060005, "color", "day_only", listOf("", "-night"), 0), 30, null),
    ), checkboxes = listOf(MonetCheckbox(
        MonetBinding(0x7f020011, "drawable", "tick", listOf(""), 0), 0x7f050020, 0x7f020021, 0x7f020022,
    )))
}

private fun MonetXmlElement.child(name: String) = children.single { it.name == name }
private fun MonetXmlElement.attr(name: String) = attributes.single { it.name == name }
private fun MonetXmlElement.literal(name: String) = (attr(name).value as MonetResourceValue.Literal).data.toInt()
private fun MonetXmlElement.color(name: String, expected: Int) {
    val value = if (expected ushr 24 == 1) MonetResourceValue.Reference(expected)
        else MonetResourceValue.Literal("COLOR_ARGB8", Integer.toUnsignedLong(expected))
    check(attr(name).value == value) { "$name: ${attr(name).value}, expected $value" }
}

private fun verify(dir: File, bindings: MonetBindings, style: MonetBubbleStyle, corners: Boolean, system: Boolean) {
    fun source(name: String) = if (system) 0x01060000 or (name.hashCode() and 0xfff)
        else 0xff000000.toInt() or (name.hashCode() and 0xffffff)
    val options = MonetThemeRenderer.Options(style, corners)
    val palette = MonetThemeRenderer.palette(::source)
    val result = MonetThemeRenderer.render(bindings, palette, options, ::source)
    val prefix = "m_${style.name.lowercase()}_${if (corners) 1 else 0}_${if (system) 1 else 0}"
    val apk = File(dir, "$prefix.apk")
    MonetRuntimePackageWriter.write(apk, types, result.colors, result.drawables, prefix)
    val paths = ZipFile(apk).use { zip ->
        check(zip.getEntry("resources.arsc").method == ZipEntry.STORED)
        zip.entries().asSequence().map { it.name }.filter { it != "resources.arsc" }.toMutableSet()
    }
    ApkModule.loadApkFile(apk).apply { setLoadDefaultFramework(false) }.use { module ->
        val pkg = module.tableBlock.listPackages().single()
        check(pkg.id == 0x7f && pkg.name == "com.tencent.mm")
        types.forEachIndexed { i, name -> check(pkg.typeNameOf(i + 1) == name) }
        val targets = result.colors.map { it.binding } + result.drawables.map { it.binding }
        val actual = pkg.resources.asSequence().filterNot { it.isEmpty }.associate { it.resourceId to it.name }
        val expected = targets.associate { it.id to it.name }
        check(actual == expected) { "Missing or renamed IDs: ${expected.filter { actual[it.key] != it.value }}; extra IDs: ${actual.keys - expected.keys}" }
        val ids = targets.map { it.id }.toSet()
        fun id(role: String) = bindings.roles.getValue(role).id
        for (role in MonetThemeRenderer.ERROR_ROLES + "main.tab.background") check(id(role) !in ids)
        for (role in listOf("chat.input.background", "chat.quote.background", "payment.key.pressed")) {
            check((id(role) in ids) == corners)
        }
        check((id("chat.bubble.incoming.pro") in ids) == (style == MonetBubbleStyle.PRO))
        fun entries(id: Int) = pkg.getResource(id).asSequence().associateBy { it.resConfig.qualifiers }
        val primary = entries(id(PRIMARY))
        check(primary.keys == setOf("", "-night", "-zh-rCN"))
        check(entries(id(NIGHT_ONLY)).keys == setOf("-night"))
        check(entries(id(NIGHT_ONLY)).getValue("-night").resValue.data == 0x10ffffff)
        val bubble = entries(id(INCOMING))
        check(bubble.keys == setOf("-xxhdpi-v26", "-night-xxhdpi-v26"))
        check(bubble.values.first().specFlag.integer and 0x1d00 == 0x1d00)
        check(entries(0x7f060005).keys == setOf(""))
        val trees = result.drawables.associate { target ->
            target.binding.id to entries(target.binding.id).mapValues { (_, entry) ->
                val path = entry.resValue.valueAsString
                check(path.startsWith("res/$prefix/") && paths.remove(path)) { path }
                MonetBinaryXmlReader.read(module.loadResXmlDocument(path)).root
            }
        }
        check(paths.isEmpty()) { "Unreferenced XML: $paths" }
        for (night in listOf(false, true)) {
            val mode = if (night) "-night" else ""
            val theme = source(if (night) "system_primary_dark" else "system_primary_light")
            val color = primary.getValue(mode).resValue
            check(color.valueType == (if (system) ValueType.REFERENCE else ValueType.COLOR_ARGB8) && color.data == theme)
            val item = trees.getValue(0x7f060004).getValue(mode).child("item")
            item.color("color", theme)
            check(Float.fromBits(item.literal("alpha")) == (if (night) 45 else 77) / 255f)
            val states = trees.getValue(0x7f020011).getValue(mode).children
            check(states.size == 4 && states[0].literal("state_enabled") == 0 && states[0].literal("state_checked") != 0)
            check(states[1].literal("state_checked") == 0 && states[2].literal("state_checked") != 0)
            listOf(0, 1, 3).zip(listOf(0x7f050020, 0x7f020021, 0x7f020022)).forEach { (index, res) ->
                check(states[index].attr("drawable").value == MonetResourceValue.Reference(res))
            }
            val vector = states[2].child("vector").child("path")
            check(vector.literal("fillType") == 1 && vector.attr("pathData").valueType == "STRING")
            vector.color("fillColor", theme)
            val incoming = trees.getValue(id(INCOMING)).getValue("$mode-xxhdpi-v26")
            val outgoing = trees.getValue(id(OUTGOING)).getValue(mode)
            fun dp(n: Int) = ComplexUtil.encodeComplex(n.toFloat(), UnitDimension.DP)
            when (style) {
                MonetBubbleStyle.MODERN -> check(incoming.child("corners").literal("radius") == dp(16))
                MonetBubbleStyle.CLASSIC -> {
                    check(incoming.child("corners").literal("topLeftRadius") == dp(6))
                    check(outgoing.child("corners").literal("topLeftRadius") == dp(16))
                }
                MonetBubbleStyle.PRO -> {
                    check(incoming.child("corners").literal("radius") == dp(20))
                    check(incoming.child("stroke").literal("width") == dp(1))
                }
            }
            val surface = if (style == MonetBubbleStyle.PRO) "system_surface_container_high" else "system_surface"
            incoming.child("solid").color("color", source(surface + if (night) "_dark" else "_light"))
            for (role in listOf("main.surface.header.primary", "main.surface.header.secondary")) {
                val header = trees.getValue(id(role)).getValue(mode)
                val surface = (source("system_surface" + if (night) "_dark" else "_light") and 0x00ffffff) or 0x55000000
                val accent = (source("system_surface_container" + if (night) "_dark" else "_light") and 0x00ffffff) or 0x55000000
                header.children[0].child("shape").child("solid").color("color", surface)
                header.children[1].child("shape").child("solid").color("color", accent)
            }
            if (corners) check(trees.getValue(id("chat.input.background")).getValue(mode).child("corners").literal("radius") == dp(12))
        }
    }
}

fun main(args: Array<String>) {
    val bindings = fixture()
    for (style in MonetBubbleStyle.entries) for (corners in listOf(false, true)) for (system in listOf(false, true)) {
        verify(File(args.single()), bindings, style, corners, system)
    }
    println("PASS: 12 runtime packages; host IDs/types, config flags, day/night colors, tints, selectors, bubbles and corners")
}
