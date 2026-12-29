package t.mma.dexkit
class DexKitBridgeManager(private val bridge: org.luckypray.dexkit.DexKitBridge?) {
    var reads = 0
    fun <T> withCurrentBridge(action: (org.luckypray.dexkit.DexKitBridge) -> T): T? {
        reads++
        return bridge?.let(action)
    }
}
