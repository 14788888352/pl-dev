package t.mma.hooks.items.monetengine.engine

import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import java.io.File
import java.util.zip.ZipFile

/**
 * JVM-only check for the one 1970 rule requiring DEX evidence. Use actual resource references and
 * strings in the suggestion-row method, never preselected IDs, names or synthetic positive hits.
 * Android production uses DexKit, which can additionally see strings on the method's callers.
 */
private fun evidence(apk: File, candidates: List<MonetDexCandidate>): List<MonetResourceDexEvidence> {
    val expectedShape = "(java.lang.String,object,object,int):void"
    check(MONET_RULES.single { it.requiredDexEvidence.isNotEmpty() }.requiredDexEvidence ==
        setOf("method-shape:$expectedShape", "string:text", "string:onClick"))
    val hits = candidates.associate { it.resourceId to mutableListOf<MonetMethodDexEvidence>() }
    val fields = candidates.associate { "Lcom/tencent/mm/R\$${it.type};->${it.name}:I" to it.resourceId }
    fun isObject(type: String) = type.startsWith('L') &&
        listOf("Landroid/", "Ljava/", "Ljavax/", "Lcom/tencent/mm/opensdk/").none(type::startsWith)
    var count = 0
    ZipFile(apk).use { zip ->
        for (entry in zip.entries()) {
            if (!entry.name.matches(Regex("classes[0-9]*\\.dex"))) continue
            count++
            val dex = zip.getInputStream(entry).use { DexBackedDexFile(null, it.readBytes()) }
            for (cls in dex.classes) for (method in cls.methods) {
                val params = method.parameterTypes
                if (params.size != 4 || params[0].toString() != "Ljava/lang/String;" ||
                    params[3].toString() != "I" || method.returnType != "V" ||
                    !isObject(params[1].toString()) || !isObject(params[2].toString())) continue
                val refs = mutableSetOf<Int>()
                val strings = mutableSetOf<String>()
                for (instruction in method.implementation?.instructions ?: continue) {
                    if (instruction is NarrowLiteralInstruction && instruction.narrowLiteral in hits) {
                        refs.add(instruction.narrowLiteral)
                    }
                    if (instruction is ReferenceInstruction) when (val ref = instruction.reference) {
                        is StringReference -> if (ref.string == "text" || ref.string == "onClick") strings.add(ref.string)
                        is FieldReference -> if (instruction.opcode == Opcode.SGET) fields[ref.toString()]?.let(refs::add)
                    }
                }
                for (id in refs) hits.getValue(id).add(MonetMethodDexEvidence(
                    method.toString(), cls.type.substringBeforeLast('/'), expectedShape, strings.toList(),
                    emptyList(), emptyList(), emptyList(),
                ))
            }
        }
    }
    val exact = hits.filterValues { users -> users.any { it.stableStrings.size == 2 } }
    println("DEX: files=$count candidates=${candidates.size} matching=${exact.keys.map { it.toString(16) }}")
    check(exact.size == 1) { "Expected a single real suggestion-row color; got $exact" }
    return hits.map { (id, methods) -> MonetResourceDexEvidence(id, methods) }
}

fun main(args: Array<String>) {
    require(args.size == 3) { "Usage: MonetSampleKt <apk> <hostKey> <output-dir>" }
    val apk = File(args[0])
    val dir = File(args[2])
    val fp = MonetResourceResolver.fingerprint(listOf(apk), args[1])
    val stages = linkedSetOf<MonetResolveStage>()
    val bindings = MonetResourceResolver.resolve(listOf(apk), fp, { evidence(apk, it) }) {
        if (stages.add(it.stage)) println("${it.stage}: ${it.detail}")
    }
    check(stages.toList() == listOf(MonetResolveStage.LOADING_APKS, MonetResolveStage.BUILDING_RESOURCE_GRAPH,
        MonetResolveStage.RESOLVING_ROLES))
    check(bindings.fingerprint == fp && bindings.roles.values.map { it.id }.distinct().size == bindings.roles.size)
    val targets = bindings.roles.values + bindings.tints.map { it.binding } + bindings.checkboxes.map { it.binding }
    check(targets.all { bindings.typeNames[(it.id ushr 16 and 255) - 1] == it.type && it.qualifiers.isNotEmpty() })
    check(targets.any { it.specFlags != 0 })
    check(bindings.roles.keys.intersect(bindings.unresolved.toSet()).isEmpty())
    MonetResourceResolver.store(dir, bindings)
    check(MonetResourceResolver.load(dir, fp) == bindings)
    println("Saved ${MonetResourceResolver.bindingsFile(dir, fp)}")
    println("types=${bindings.typeNames.size} roles=${bindings.roles.size}/${MONET_RULES.size} " +
        "tints=${bindings.tints.size} checkboxes=${bindings.checkboxes.size} " +
        "nonzeroFlags=${targets.count { it.specFlags != 0 }} unresolved=${bindings.unresolved}")
    for (id in listOf("chat.input.background", "menu.popup.background",
        "theme.color.system-surface-light--system-surface-container-high-dark.slot-01",
        "theme.color.system-surface-light--system-surface-container-high-dark.slot-02",
        "theme.color.system-surface-container-light--system-surface-container-dark.slot-27")) {
        println("$id: ${bindings.roles[id]}")
        check(id in bindings.roles)
    }
    check(bindings.tints.isNotEmpty() && bindings.checkboxes.isNotEmpty())
    when (args[1]) {
        "com.tencent.mm:8.0.78:3180" -> check(bindings.roles.size == 229 && bindings.unresolved.isEmpty())
        "com.tencent.mm:8.0.80:3220" -> check(bindings.roles.size == 225 && bindings.unresolved == listOf(
            "theme.color.system-surface-container-light--system-surface-container-dark.slot-05",
            "theme.color.system-surface-light--system-surface-dark.slot-07",
        ))
    }
}
