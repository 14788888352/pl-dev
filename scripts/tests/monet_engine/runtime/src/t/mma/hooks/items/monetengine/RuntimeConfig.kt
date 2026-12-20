package t.mma.hooks.items.monetengine

object RuntimeConfig {
    @JvmField var swapFailure: Boolean = false
    @JvmField var resolverFailure: Boolean = false
    @JvmField var resolverBindings: t.mma.hooks.items.monetengine.engine.MonetBindings =
        t.mma.hooks.items.monetengine.engine.MonetBindings("fp", listOf("color"), emptyMap(), emptyList())
    @JvmField var resolveGate: java.util.concurrent.CountDownLatch? = null
    @JvmField var resolveStarted: java.util.concurrent.CountDownLatch? = null
    @JvmField var tableBuildGate: java.util.concurrent.CountDownLatch? = null
    @JvmField var tableBuildStarted: java.util.concurrent.CountDownLatch? = null
    fun reset() {
        swapFailure = false; resolverFailure = false
        resolverBindings = t.mma.hooks.items.monetengine.engine.MonetBindings("fp", listOf("color"), emptyMap(), emptyList())
        resolveGate = null; resolveStarted = null; tableBuildGate = null; tableBuildStarted = null
    }
}
