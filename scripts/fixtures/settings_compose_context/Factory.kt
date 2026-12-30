package t.mma.hooks.items.homesidepanel.original
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.content.res.AssetManager
object Factory {
    var calls=0
    var failure: Throwable?=null
    var invalid=false
    val modules=mutableListOf<Module>()
    fun reset() { calls=0; failure=null; invalid=false; modules.clear() }
}
class Module(host:Context): Context() {
    private val config=Configuration(host.resources.configuration)
    private val r=Resources("module-${Factory.calls}",config)
    private val a=AssetManager("module-${Factory.calls}")
    private val t=Resources.Theme("module-${Factory.calls}")
    override fun getResources()=r
    override fun getAssets()=a
    override fun getTheme()=t
}
// Explicit factory boundary: production factory itself is not compiled in this light suite.
fun homeSidePanelModuleContext(host:Context):Context {
    Factory.calls++
    Factory.failure?.let { throw it }
    check(!Factory.invalid) { "module package validation failed" }
    return Module(host).also { Factory.modules.add(it) }
}
