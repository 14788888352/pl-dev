package t.mma.hooks.items.monetengine.engine

import com.reandroid.apk.ApkModule
import com.reandroid.arsc.chunk.xml.ResXmlDocument
import com.reandroid.arsc.chunk.xml.ResXmlElement
import com.reandroid.arsc.value.ValueType
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** No APK needed: exact headers, same-ID MVVM twin, unrelated labels, config twins and XML fidelity. */
fun main(args: Array<String>) {
    val dir = File(args.single())
    val host = File(dir, "category-host.apk")
    val style = 0x7f030001
    val titleId = 0x7f040001
    val headerId = 0x7f040002
    val enterpriseTitleId = 0x7f040003
    val enterpriseTextId = 0x7f060000
    fun ResXmlElement.int(name: String, id: Int, data: Int, type: ValueType = ValueType.REFERENCE) {
        createAndroidAttribute(name, id).apply { valueType = type; this.data = data }
    }
    fun ResXmlElement.title(width: Int, id: Int? = null, textId: Int? = null, titleStyle: Int = style) = newElement("TextView").apply {
        createAttribute("style", 0).apply { valueType = ValueType.REFERENCE; data = titleStyle }
        int("layout_width", 0x010100f4, width, ValueType.DEC)
        id?.let { int("id", 0x010100d0, it) }
        textId?.let { int("text", 0x0101014f, it) }
    }
    val originals = linkedMapOf<String, ByteArray>()
    for (name in listOf("legacy", "modern", "catalog", "unrelated", "day_qualified", "enterprise",
            "wrong_parent", "wrong_title", "crossed", "wrong_text", "wrong_style")) {
        val document = ResXmlDocument()
        val root = document.newElement("LinearLayout")
        if (name in listOf("legacy", "modern", "day_qualified", "wrong_parent", "wrong_title", "crossed")) {
            root.newElement("RelativeLayout").apply {
                int("id", 0x010100d0, when (name) {
                    "wrong_parent" -> headerId + 10
                    "day_qualified", "crossed" -> headerId + 20
                    else -> headerId
                })
                title(-2, when (name) {
                    "wrong_title" -> titleId + 10
                    "day_qualified" -> titleId + 20
                    else -> titleId
                })
                if (name == "modern" || name == "day_qualified") newElement("com.tencent.mm.ui.contact.CategoryTipView")
            }
            root.newElement("com.example.CustomView").apply {
                createAttribute("specialMode", 0x7f010001).apply { valueType = ValueType.HEX; data = 99 }
                createAndroidAttribute("contentDescription", 0x01010273).valueAsString = "保留原始文本 & icon"
                int("background", 0x010100d4, 0x7f020888)
            }
        } else if (name == "enterprise") root.title(-1, enterpriseTitleId, enterpriseTextId)
        else if (name == "wrong_text") root.title(-1, enterpriseTitleId, enterpriseTextId + 1)
        else if (name == "wrong_style") root.title(-1, enterpriseTitleId, enterpriseTextId, style + 1)
        else root.title(if (name == "unrelated") -2 else -1)
        document.refreshFull()
        originals["res/layout/$name.xml"] = document.bytes
    }
    ZipOutputStream(host.outputStream()).use { zip -> originals.forEach { (path, data) ->
        zip.putNextEntry(ZipEntry(path)); zip.write(data); zip.closeEntry()
    } }
    val nodes = originals.keys.mapIndexed { index, path ->
        MonetResourceNode(0x7f050000 + index, MonetResourceKey("layout", path.substringAfterLast('/').removeSuffix(".xml")),
            listOf(MonetConfiguredValue(if (path.endsWith("day_qualified.xml")) "-land-notnight-v26" else "", MonetResourceValue.File(path, null))))
    } + MonetResourceNode(enterpriseTextId, MonetResourceKey("string", "enterprise_header"),
        listOf(MonetConfiguredValue("", MonetResourceValue.Text("我的企业及企业联系人"))))
    val trees = nodes.filter { it.key.type == "layout" }.associate { node -> node.id to listOf(MonetBinaryXmlReader.read(ResXmlDocument().apply {
        originals.getValue((node.values.single().value as MonetResourceValue.File).path).inputStream().use(::readBytes)
    }).root) }
    val graph = MonetResourceGraph(nodes, trees, listOf("attr", "drawable", "style", "id", "layout", "string"))
    val extracted = MonetResourceResolver.categoryLayouts(graph, listOf(host))
    check(extracted.map { it.binding.name }.toSet() == setOf("legacy", "modern", "day_qualified", "enterprise")) {
        "Unexpected exact-title layout set: ${extracted.map { it.binding.name }}"
    }
    check(extracted.all { it.configs.single().headerPaths == listOf(listOf(0)) })
    val bindings = MonetBindings("category-fixture", graph.typeNames, emptyMap(), emptyList(), layouts = extracted)
    MonetResourceResolver.store(dir, bindings)
    check(MonetResourceResolver.load(dir, bindings.fingerprint) == bindings)
    for (framework in listOf(false, true)) {
        fun source(name: String) = if (framework) 0x01060000 or (name.hashCode() and 0xfff)
            else 0xff000000.toInt() or (name.hashCode() and 0xffffff)
        val palette = MonetThemeRenderer.palette(::source)
        val rendered = MonetThemeRenderer.render(bindings, palette, MonetThemeRenderer.Options(MonetBubbleStyle.MODERN, true), ::source)
        val output = File(dir, "category-$framework.apk")
        MonetRuntimePackageWriter.write(output, graph.typeNames, rendered.colors, rendered.drawables, "category", rendered.layouts)
        ApkModule.loadApkFile(output).apply { setLoadDefaultFramework(false) }.use { module ->
            val pkg = module.tableBlock.listPackages().single()
            check(pkg.resources.asSequence().filterNot { it.isEmpty }.map { it.resourceId }.toSet() == extracted.map { it.binding.id }.toSet())
            extracted.forEach { layout ->
                val entries = pkg.getResource(layout.binding.id).asSequence().associateBy { it.resConfig.qualifiers }
                val qualified = layout.binding.name == "day_qualified"
                check(entries.keys == if (qualified) setOf("-land-notnight-v26", "-land-night-v26") else setOf("", "-night"))
                for (night in listOf(false, true)) {
                    val key = if (qualified) "-land-${if (night) "night" else "notnight"}-v26" else if (night) "-night" else ""
                    val entry = entries.getValue(key)
                    val document = module.loadResXmlDocument(entry.resValue.valueAsString)
                    val actual = MonetBinaryXmlReader.read(document).root
                    val before = trees.getValue(layout.binding.id).single()
                    val value = if (night) palette.surfaceContainerDark else palette.surfaceContainerLight
                    val expected = if (framework) MonetResourceValue.Reference(value) else
                        MonetResourceValue.Literal("COLOR_ARGB8", Integer.toUnsignedLong(value))
                    check(actual.children[0].attributes.single { it.name == "background" }.value == expected)
                    fun strip(tree: MonetXmlElement) = tree.copy(children = tree.children.mapIndexed { index, child ->
                        if (index == 0) child.copy(attributes = child.attributes.filterNot { it.name == "background" }) else child
                    })
                    check(strip(actual) == strip(before)) { "A non-target node, namespace, value type or string changed" }
                    if (layout.binding.name in listOf("legacy", "modern")) {
                        val custom = document.documentElement.elements.asSequence().single { it.name == "com.example.CustomView" }
                        check(custom.attributes.asSequence().single { it.name == "contentDescription" }.valueAsString == "保留原始文本 & icon")
                    }
                }
            }
        }
    }
    println("PASS category layouts: legacy/MVVM and enterprise exact nodes, unrelated jt labels excluded, cached XML, literal/framework colors, day/night package and non-target fidelity")
}
