package t.mma.hooks.core

class FeatureContext {
    fun hostClassLoader(): ClassLoader = javaClass.classLoader ?: ClassLoader.getSystemClassLoader()
    fun dexKitManager() = TestDexKitManager()
}

class TestDexKitManager {
    fun <T> withCurrentBridge(block: (Any?) -> T): T = block(null)
}
