package t.mma.hooks.core

import org.luckypray.dexkit.DexKitBridge
import java.util.function.Function

object BridgeManager {
    fun <T> withCurrentBridge(action: Function<DexKitBridge, T>): T = error("compile-only")
}
