package org.luckypray.dexkit

import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.wrap.DexMethod

class DexKitBridge {
    var queries = 0
    var failQueries = false
    val candidates = mutableMapOf<String, List<String>>()
    init {
        candidates["consumer"] = listOf("Lcom/tencent/mm/plugin/hp/fixture/Consumer;->consume(Lcom/tencent/mm/plugin/hp/util/TinkerSyncResponse;)V")
        candidates["upgrade"] = listOf("Lcom/tencent/mm/plugin/hp/fixture/Upgrade;->apply(Ljava/io/File;)V")
        candidates["manual"] = listOf("Lcom/tencent/mm/plugin/hp/fixture/Manual;->run(Ljava/lang/String;Lcom/tencent/mm/plugin/hp/util/TinkerSyncResponse;)V")
    }
    fun findMethod(query: FindMethod): List<DexMethod> {
        check(t.mma.hooks.core.DexInstallScheduler.inQuery > 0) { "DexKit query outside production shared gate" }
        check(!failQueries) { "Unexpected DexKit query" }
        queries++
        val values = query.methodMatcher.strings
        val key = when {
            values.any { it.startsWith("before commandNewApkMd5HardCode") } -> "consumer"
            values.any { it == "start to run patch" } -> "manual"
            else -> "upgrade"
        }
        return candidates[key].orEmpty().map(::DexMethod)
    }
}
