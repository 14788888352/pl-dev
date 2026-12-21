/*
 * Adapted from Ujhhgtg/WeKit commit e09e52aabbfbf8370c1b149371821c76258c6c5d.
 * Licensed under GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
 */
package t.mma.hooks.items.monetengine.engine

import org.json.JSONArray
import org.json.JSONObject
import t.mma.utils.HLog
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.ZipFile

/**
 * Resolves Monet semantic roles to WeChat resource IDs and caches the result per loaded WeChat
 * resource set. The analysis (full ARSC/XML graph + DexKit) is far too heavy to repeat on every
 * theme change. Host resource changes and resolver revisions invalidate the binding fingerprint.
 */
object MonetResourceResolver {

    /** Bump when binding extraction changes so stale caches are re-resolved. */
    private const val VERSION = 8

    fun fingerprint(apks: List<File>, hostKey: String): String = sha256(buildString {
        append("v").append(VERSION).append('\n')
        append(hostKey).append('\n')
        apks.forEach { append(it.canonicalPath).append(':').append(it.length()).append(':').append(it.lastModified()).append('\n') }
        append(MONET_RULES.toString())
    })

    fun resolve(
        apks: List<File>,
        fingerprint: String,
        dexProvider: MonetDexEvidenceProvider,
        onProgress: (MonetResolveProgress) -> Unit,
    ): MonetBindings {
        onProgress(MonetResolveProgress(MonetResolveStage.LOADING_APKS, "读取微信资源 APK", 0, apks.size))
        val graph = MonetApkResourceGraphLoader.load(apks, PACKAGE_NAME) { detail, _, _ ->
            onProgress(MonetResolveProgress(MonetResolveStage.BUILDING_RESOURCE_GRAPH, detail, null, null))
        }
        val resolution = MonetStructureMatcher.resolveAvailable(graph, dexProvider) { completed, total, detail ->
            onProgress(MonetResolveProgress(MonetResolveStage.RESOLVING_ROLES, detail, completed, total))
        }
        val roleIds = resolution.resolved.values.mapTo(hashSetOf(), MonetResourceNode::id)
        return MonetBindings(
            fingerprint = fingerprint,
            typeNames = graph.typeNames,
            roles = resolution.resolved.mapValues { (_, node) -> graph.binding(node) },
            unresolved = resolution.unresolved,
            tints = brandTints(graph, roleIds),
            checkboxes = checkboxes(graph),
            layouts = categoryLayouts(graph, apks),
        )
    }

    /**
     * CategoryTipView's sibling text establishes the host's section-header style. Use that exact
     * style/ID relation for modern and legacy rows; never recolor their shared separator 9-patch.
     * Original compiled XML is retained so custom attributes, namespaces and strings stay intact.
     */
    fun categoryLayouts(graph: MonetResourceGraph, apks: List<File>): List<MonetLayout> {
        fun MonetXmlElement.reference(name: String) =
            (attributes.singleOrNull { it.name == name }?.value as? MonetResourceValue.Reference)?.resourceId
        // The legacy twin has no CategoryTipView. Keep each modern row's ID/style tuple intact.
        data class Header(val containerId: Int, val titleId: Int, val style: Int)
        fun MonetXmlElement.header(containerId: Int): Header? {
            if (name != "TextView") return null
            return Header(containerId, reference("id") ?: return null, reference("style") ?: return null)
        }
        val headers = hashSetOf<Header>()
        fun collect(element: MonetXmlElement) {
            if (element.children.any { it.name == "com.tencent.mm.ui.contact.CategoryTipView" }) {
                element.reference("id")?.let { id -> element.children.mapNotNullTo(headers) { it.header(id) } }
            }
            element.children.forEach(::collect)
        }
        val layouts = graph.nodes("layout")
        layouts.forEach { graph.xmlTrees(it.id).forEach(::collect) }
        if (headers.isEmpty()) return emptyList()
        val styles = headers.mapTo(hashSetOf()) { it.style }
        val enterpriseTexts = setOf("我的企业及企业联系人", "My Work & Work Contacts")
        val enterpriseTextIds = graph.nodes("string").filter { node -> node.values.any { configured ->
            (configured.value as? MonetResourceValue.Text)?.value in enterpriseTexts
        } }.mapTo(hashSetOf(), MonetResourceNode::id)
        fun paths(root: MonetXmlElement): List<List<Int>> = buildList {
            fun walk(element: MonetXmlElement, path: List<Int>) {
                val id = element.reference("id")
                val isContainer = id != null && element.children.any { it.header(id) in headers }
                val isEnterpriseLabel = element.name == "TextView" && element.reference("style") in styles &&
                    element.reference("text") in enterpriseTextIds
                if (isContainer || isEnterpriseLabel) add(path)
                else element.children.forEachIndexed { index, child -> walk(child, path + index) }
            }
            walk(root, emptyList())
        }
        val selected = layouts.mapNotNull { node ->
            if (styles.none { it in graph.outgoing(node.id) }) return@mapNotNull null
            val trees = graph.xmlTrees(node.id)
            // Check each raw config again below; a layout whose configs disagree about the
            // category-header shape is left entirely to the host.
            if (trees.none { paths(it).isNotEmpty() }) null else node
        }
        if (selected.isEmpty()) return emptyList()
        val result = linkedMapOf<Int, MutableMap<String, MonetLayoutConfig>>()
        apks.forEach { apk -> ZipFile(apk).use { zip ->
            selected.forEach { node -> node.values.forEach config@{ configured ->
                val file = configured.value as? MonetResourceValue.File ?: return@config
                val entry = zip.getEntry(file.path) ?: return@config
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                val document = com.reandroid.arsc.chunk.xml.ResXmlDocument().apply {
                    bytes.inputStream().use(::readBytes)
                }
                val tree = MonetBinaryXmlReader.read(document).root
                if (tree !in graph.xmlTrees(node.id)) return@config
                val targets = paths(tree)
                if (targets.isNotEmpty()) result.getOrPut(node.id, ::linkedMapOf)[configured.qualifiers] =
                    MonetLayoutConfig(configured.qualifiers, Base64.getEncoder().encodeToString(bytes), targets)
            } }
        } }
        return selected.mapNotNull { node ->
            val configs = result[node.id]?.values?.toList().orEmpty()
            if (configs.size != node.values.size) null else MonetLayout(graph.binding(node), configs)
        }
    }

    /** The selected SVG contains a literal green path, so recolor its enclosing selector. */
    fun checkboxes(graph: MonetResourceGraph): List<MonetCheckbox> {
        val selected = graph.node(MonetResourceKey("raw", "checkbox_selected")) ?: return emptyList()
        return graph.incoming(selected.id).mapNotNull { id ->
            val node = graph.node(id)!!
            if (node.key.type != "drawable") return@mapNotNull null
            val tree = graph.xmlTrees(id).distinct().singleOrNull() ?: return@mapNotNull null
            if (tree.name != "selector" || tree.children.size != 4) return@mapNotNull null
            val states = tree.children.map { item ->
                if (item.name != "item" || item.children.isNotEmpty()) return@mapNotNull null
                item.attributes.filter { it.name != "drawable" }.associate { attribute ->
                    attribute.name to (attribute.value as? MonetResourceValue.Literal)?.data
                }
            }
            if (states != listOf(
                    mapOf("state_enabled" to 0L, "state_checked" to 0xffffffffL),
                    mapOf("state_enabled" to 0L, "state_checked" to 0L),
                    mapOf("state_checked" to 0xffffffffL),
                    emptyMap(),
                )) return@mapNotNull null
            val drawables = tree.children.map { item ->
                (item.attributes.singleOrNull { it.name == "drawable" }?.value as? MonetResourceValue.Reference)
                    ?.resourceId ?: return@mapNotNull null
            }
            if (drawables[2] != selected.id) return@mapNotNull null
            MonetCheckbox(graph.binding(node), drawables[0], drawables[1], drawables[3])
        }
    }

    /**
     * Colors whose own literal value is WeChat's brand green with alpha. Only plain day/night
     * configs are considered; a color without a night config that is green by default is green at
     * night too. Colors reached through references are covered by their target.
     */
    fun brandTints(graph: MonetResourceGraph, excludedIds: Set<Int>): List<MonetTint> =
        graph.nodes("color").filter { it.id !in excludedIds }.mapNotNull { node ->
            val byQualifier = node.values.associate { it.qualifiers to it.value }
            if (!byQualifier.keys.all { it == "" || it == "-night" }) return@mapNotNull null
            val light = byQualifier[""]?.brandAlpha()
            val night = if ("-night" in byQualifier) byQualifier.getValue("-night").brandAlpha() else light
            if (light == null) null else MonetTint(graph.binding(node), light, night)
        }

    private fun MonetResourceValue.brandAlpha(): Int? {
        if (this !is MonetResourceValue.Literal || valueType != "COLOR_ARGB8") return null
        val argb = data.toInt()
        val alpha = argb ushr 24
        return alpha.takeIf { argb and 0xffffff == BRAND_GREEN && it != 0xff }
    }

    private fun MonetResourceGraph.binding(node: MonetResourceNode) = MonetBinding(
        id = node.id,
        type = node.key.type,
        name = node.key.name,
        qualifiers = node.values.map(MonetConfiguredValue::qualifiers),
        specFlags = specFlags(node.id),
    )

    fun load(dir: File, fingerprint: String): MonetBindings? {
        val file = bindingsFile(dir, fingerprint)
        if (!file.isFile) return null
        return try {
            val json = JSONObject(file.readText())
            if (json.get("fingerprint") != fingerprint) return null
            val roles = json.getJSONObject("roles")
            MonetBindings(
                fingerprint = fingerprint,
                typeNames = json.strings("typeNames"),
                roles = roles.keys().asSequence().associateWith { roles.getJSONObject(it).binding() },
                unresolved = json.strings("unresolved"),
                tints = json.optionalList("tints") {
                    val night = get("nightAlpha")
                    MonetTint(getJSONObject("binding").binding(), get("lightAlpha") as Int,
                        if (night == JSONObject.NULL) null else night as Int)
                },
                checkboxes = json.optionalList("checkboxes") {
                    MonetCheckbox(getJSONObject("binding").binding(), get("disabledChecked") as Int,
                        get("disabledUnchecked") as Int, get("unchecked") as Int)
                },
                layouts = json.optionalList("layouts") {
                    MonetLayout(getJSONObject("binding").binding(), optionalList("configs") {
                        val paths = getJSONArray("headerPaths")
                        MonetLayoutConfig(getString("qualifiers"), getString("binaryXml"), List(paths.length()) { i ->
                            val path = paths.getJSONArray(i)
                            List(path.length()) { path.getInt(it) }
                        })
                    })
                },
            )
        } catch (e: Exception) {
            HLog.e("莫奈资源绑定缓存读取失败，将重新解析", e)
            null
        }
    }

    fun store(dir: File, bindings: MonetBindings) {
        dir.mkdirs()
        val file = bindingsFile(dir, bindings.fingerprint)
        val temp = File.createTempFile(".${file.name}.", ".tmp", dir)
        try {
            temp.writeText(bindings.json().toString())
            Files.move(temp.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    fun bindingsFile(dir: File, fingerprint: String) = File(dir, "bindings-$fingerprint.json")

    // Keep the original JSON field names independent of R8 and omit empty default lists.
    private fun MonetBindings.json() = JSONObject().apply {
        put("fingerprint", fingerprint)
        put("typeNames", JSONArray(typeNames))
        put("roles", JSONObject().apply { roles.forEach { (role, binding) -> put(role, binding.json()) } })
        put("unresolved", JSONArray(unresolved))
        if (tints.isNotEmpty()) put("tints", JSONArray(tints.map {
            JSONObject().put("binding", it.binding.json()).put("lightAlpha", it.lightAlpha)
                .put("nightAlpha", it.nightAlpha ?: JSONObject.NULL)
        }))
        if (checkboxes.isNotEmpty()) put("checkboxes", JSONArray(checkboxes.map {
            JSONObject().put("binding", it.binding.json()).put("disabledChecked", it.disabledChecked)
                .put("disabledUnchecked", it.disabledUnchecked).put("unchecked", it.unchecked)
        }))
        if (layouts.isNotEmpty()) put("layouts", JSONArray(layouts.map { layout ->
            JSONObject().put("binding", layout.binding.json()).put("configs", JSONArray(layout.configs.map {
                JSONObject().put("qualifiers", it.qualifiers).put("binaryXml", it.binaryXml)
                    .put("headerPaths", JSONArray(it.headerPaths.map(::JSONArray)))
            }))
        }))
    }

    private fun MonetBinding.json() = JSONObject()
        .put("id", id).put("type", type).put("name", name)
        .put("qualifiers", JSONArray(qualifiers)).put("specFlags", specFlags)

    private fun JSONObject.binding() = MonetBinding(
        id = get("id") as Int,
        type = get("type") as String,
        name = get("name") as String,
        qualifiers = strings("qualifiers"),
        specFlags = get("specFlags") as Int,
    )

    private fun JSONObject.strings(key: String): List<String> = getJSONArray(key).run {
        List(length()) { get(it) as String }
    }

    private fun <T> JSONObject.optionalList(key: String, decode: JSONObject.() -> T): List<T> {
        if (!has(key)) return emptyList()
        val items = getJSONArray(key)
        return List(items.length()) { items.getJSONObject(it).decode() }
    }

    fun sha256(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray())
        .joinToString("") { "%02x".format(it) }
        .take(32)

    private const val PACKAGE_NAME = "com.tencent.mm"
    private const val BRAND_GREEN = 0x07c160
}
