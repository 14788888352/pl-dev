package t.mma.hooks.items.monetengine.engine

import java.io.File
import java.io.ObjectInputStream
import java.io.ObjectOutputStream

/** Offline inspection of real host resources, retained separately from synthetic renderer tests. */
fun main(args: Array<String>) {
    val apk = File(args[0])
    val directory = File(args[1]).apply { mkdirs() }
    val cache = File(directory, "graph-${apk.name}-${apk.length()}-${apk.lastModified()}.bin")
    val graph = if (cache.isFile) ObjectInputStream(cache.inputStream().buffered()).use {
        it.readObject() as MonetResourceGraph
    } else MonetApkResourceGraphLoader.load(listOf(apk), "com.tencent.mm").also {
        ObjectOutputStream(cache.outputStream().buffered()).use { stream -> stream.writeObject(it) }
    }
    val roles = MonetStructureMatcher.structuralAudit(graph).flatMap { (role, nodes) -> nodes.map { it.id to role } }
        .groupBy({ it.first }, { it.second })
    fun label(id: Int): String = graph.node(id)?.let { "0x${id.toUInt().toString(16)} ${it.key}" } ?: id.toString(16)
    fun MonetXmlElement.flatten(): List<MonetXmlElement> = listOf(this) + children.flatMap { it.flatten() }
    fun treeText(tree: MonetXmlElement, depth: Int = 0): String = buildString {
        append("  ".repeat(depth)).append(tree.name)
        for (attr in tree.attributes) {
            append(" ").append(attr.name).append("=").append(when (val value = attr.value) {
                is MonetResourceValue.Reference -> label(value.resourceId)
                is MonetResourceValue.Literal -> "${value.valueType}:0x${value.data.toString(16)}"
                else -> value.toString()
            })
        }
        appendLine()
        tree.children.forEach { append(treeText(it, depth + 1)) }
    }
    fun dump(node: MonetResourceNode) = buildString {
        appendLine(label(node.id))
        appendLine("  roles=${roles[node.id]}")
        node.values.forEach { appendLine("  value=$it") }
        appendLine("  incoming=${graph.incoming(node.id).map(::label)}")
        graph.xmlTrees(node.id).forEach { append(treeText(it)) }
    }
    val gray = graph.nodes("color").filter { node -> node.values.any {
        val value = it.value as? MonetResourceValue.Literal
        value != null && value.data in setOf(0xffedededL, 0xfff2f2f2L, 0xffe5e5e5L, 0xfff7f7f7L)
    } }
    File(directory, "gray-resources.txt").writeText(gray.joinToString("\n", transform = ::dump))
    val layouts = graph.nodes("layout").filter { node -> graph.xmlTrees(node.id).any { tree ->
        tree.flatten().any { it.name.contains("MMSwitch") || it.name.contains("Alphabet") ||
            it.name.contains("Contact") || it.name.contains("Address") }
    } }
    File(directory, "contact-switch-layouts.txt").writeText(layouts.joinToString("\n", transform = ::dump))
    val inline = (graph.nodes("layout") + graph.nodes("drawable")).filter { node ->
        graph.xmlTrees(node.id).any { tree -> tree.flatten().any { element -> element.attributes.any {
            val value = it.value as? MonetResourceValue.Literal
            it.name in setOf("background", "color") && value?.data in setOf(0xffedededL, 0xfff2f2f2L, 0xffe5e5e5L)
        } } }
    }
    File(directory, "inline-surfaces.txt").writeText(inline.joinToString("\n", transform = ::dump))
    val wanted = args.drop(2) + listOf("0x7f0e00d9", "0x7f0e00d7", "0x7f060215", "0x7f060216", "0x7f060217")
    val selected = (gray + wanted.flatMap { token ->
        graph.nodes("color").filter { it.key.name == token } +
            graph.nodes("layout").filter { it.key.name == token } +
            graph.nodes("drawable").filter { it.key.name == token } +
            listOfNotNull(token.removePrefix("0x").toIntOrNull(16)?.let(graph::node))
    }).distinctBy { it.id }.toMutableList()
    repeat(3) {
        selected.addAll(selected.toList().flatMap { graph.outgoing(it.id).mapNotNull(graph::node) })
        val unique = selected.distinctBy { it.id }
        selected.clear()
        selected.addAll(unique)
    }
    File(directory, "selected-resources.txt").writeText(selected.joinToString("\n", transform = ::dump))
    val attr = graph.node(MonetResourceKey("attr", "gp"))
    val items = graph.nodes("style").flatMap { style -> style.values.flatMap { configured ->
        (configured.value as? MonetResourceValue.Complex)?.items.orEmpty().filter { it.nameId == attr?.id }.map {
            "${label(style.id)} ${configured.qualifiers} $it\n" +
                ((it.value as? MonetResourceValue.Reference)?.resourceId?.let(graph::node)?.let(::dump) ?: "")
        }
    } }
    File(directory, "contact-header-style.txt").writeText(items.joinToString("\n"))
    val categoryLayouts = graph.nodes("layout").filter { node -> graph.xmlTrees(node.id).any { tree ->
        tree.flatten().any { it.name == "com.tencent.mm.ui.contact.CategoryTipView" }
    } }
    val titleStyles = categoryLayouts.flatMap { node -> graph.xmlTrees(node.id).flatMap { tree ->
        tree.flatten().filter { parent -> parent.children.any { it.name == "com.tencent.mm.ui.contact.CategoryTipView" } }
            .flatMap { parent -> parent.children.filter { it.name == "TextView" }.flatMap { child ->
                child.attributes.filter { it.name == "style" }.mapNotNull { (it.value as? MonetResourceValue.Reference)?.resourceId }
            } }
    } }.toSet()
    val titleLayouts = titleStyles.flatMap { graph.incoming(it) }.mapNotNull(graph::node).filter { it.key.type == "layout" }
    File(directory, "contact-title-layouts.txt").writeText(titleLayouts.joinToString("\n", transform = ::dump))
    val enterprise = graph.nodes("string").filter { node -> node.values.any {
        (it.value as? MonetResourceValue.Text)?.value?.contains("我的企业及企业联系人") == true
    } }
    File(directory, "enterprise-header-resources.txt").writeText((enterprise + enterprise.flatMap { graph.incoming(it.id).mapNotNull(graph::node) }).distinctBy { it.id }.joinToString("\n", transform = ::dump))
    println("AUDIT ${apk.name}: gray=${gray.size} contact/switch layouts=${layouts.size}; saved $directory")
}
