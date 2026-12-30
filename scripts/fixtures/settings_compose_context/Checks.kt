package t.mma.ui.miuix
import android.app.Activity
import android.content.ContextWrapper
import t.mma.hooks.items.homesidepanel.original.Factory

fun main() {
    for ((pkg,name,code) in listOf(Triple("com.tencent.mm","8.0.78",3180), Triple("com.tencent.mm","8.0.80",3180), Triple("other","8.0.80",3220))) {
        Factory.reset()
        val old=Activity().apply { packageName=pkg; pm.info.versionName=name; pm.info.versionCode=code }
        check(settingsComposeViewContext(old) === old && Factory.calls==0) { "legacy identity/module lookup changed" }
    }
    println("PASS legacy/wrongcode/wrongpkg same Activity and zero module factory")
    Factory.reset()
    val initialFailure=IllegalStateException("initial-factory-original")
    val host=Activity()
    val wrapped=settingsComposeViewContext(host)
    check(wrapped.packageName==host.packageName && wrapped.applicationContext===host.applicationContext)
    check(wrapped.classLoader===host.classLoader && wrapped.getSystemService("window")===host.service)
    check(wrapped.getSharedPreferences("settings",0)===host.prefs && wrapped.filesDir==host.filesDir)
    println("PASS host services/storage/package/application/classloader identity")
    if (wrapped === host || wrapped.resources === host.resources) {
        System.err.println("EXPECTED CONTEXT OWNER ASSERTION: exact3220 must use module resource owner")
        kotlin.system.exitProcess(42)
    }
    check((wrapped as ContextWrapper).baseContext===host)
    Factory.failure=initialFailure
    check(runCatching { settingsComposeViewContext(Activity()) }.exceptionOrNull()===initialFailure)
    Factory.failure=null
    val initialCalls=Factory.calls
    val module=Factory.modules.single()
    check(wrapped.resources===module.resources && wrapped.assets===module.assets && wrapped.theme===module.theme)
    check(Factory.calls==initialCalls)
    val first=wrapped.resources
    repeat(5) { check(wrapped.resources===first); wrapped.assets; wrapped.theme }
    check(Factory.calls==initialCalls && host.resources.owner=="host" && host.config.generation==0)
    host.config.generation=1
    check(first.configuration.generation==0) { "configuration was aliased instead of copied" }
    val second=wrapped.resources
    check(second!==first && second.configuration.generation==1 && Factory.calls==initialCalls+1)
    check(wrapped.assets===Factory.modules.last().assets && wrapped.theme===Factory.modules.last().theme && Factory.calls==initialCalls+1)
    println("PASS module resources/assets/theme, unchanged cache and configuration deep-copy rebuild")
    val failure=IllegalArgumentException("factory-original")
    Factory.failure=failure; host.config.generation=2
    check(runCatching { wrapped.resources }.exceptionOrNull()===failure)
    check(Factory.modules.size==2)
    // Revert config: a failed generation must not replace the still-valid old snapshot.
    host.config.generation=1
    val failedCalls=Factory.calls
    check(wrapped.resources===second && Factory.calls==failedCalls)
    Factory.failure=null; host.config.generation=2
    check(wrapped.resources!==second && Factory.modules.size==3)
    Factory.invalid=true; host.config.generation=3
    check(runCatching { wrapped.assets }.exceptionOrNull()?.message=="module package validation failed")
    host.config.generation=2
    val validationCalls=Factory.calls
    check(wrapped.resources===Factory.modules.last().resources && Factory.calls==validationCalls)
    Factory.invalid=false
    println("PASS original Throwable preserved and failed/invalid generations never published")
    val other=Activity()
    val another=settingsComposeViewContext(other)
    check(another!==wrapped && another.resources!==wrapped.resources && other.config.generation==0)
    check(host.resources===host.resources && host.resources.owner=="host")
    println("PASS per-wrapper cache and no host/global configuration pollution")
}
