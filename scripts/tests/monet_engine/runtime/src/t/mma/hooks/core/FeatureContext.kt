package t.mma.hooks.core

class FeatureContext {
    fun hostClassLoader(): ClassLoader = javaClass.classLoader
    fun dexKitManager(): DexKitManager = DexKitManager()
}

class DexKitManager {
    fun <T> withCurrentBridge(block: (Any?) -> T): T = block(null)
}
