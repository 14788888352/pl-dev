package t.mma.resources.fixture

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import io.github.libxposed.api.XposedModuleInterface
import java.lang.reflect.Modifier
import java.util.Locale
import t.mma.Api102ModuleEntry
import t.mma.R
import t.mma.hooks.items.homesidepanel.original.homeSidePanelModuleContext
import t.mma.resources.ModuleResourceContext

private fun failure(block: () -> Unit): Throwable =
    runCatching(block).exceptionOrNull() ?: error("expected failure")

private fun initialize(): ApplicationInfo = Fixture.trustedInfo().also(ModuleResourceContext::initialize)

private fun hiddenHost(): Fixture.Host = Fixture.Host().apply {
    pm.hidden = true
    packageFailure = PackageManager.NameNotFoundException("original-createPackageContext-hidden")
}

private fun uninitialized() {
    val host = Fixture.Host()
    check(failure { ModuleResourceContext.create(host) } is IllegalStateException)
    check(host.applicationCalls == 0 && host.pm.receivedInfo.isEmpty() && host.pm.resourceNames.isEmpty())
    val hidden = hiddenHost()
    val missing = hidden.packageFailure!!
    val cause = IllegalArgumentException("original-query-cause")
    missing.initCause(cause)
    check(failure { homeSidePanelModuleContext(hidden) } === missing)
    check(missing.cause === cause)
    check(missing.suppressed.size == 1 && missing.suppressed.single() is IllegalStateException)
    println("PASS uninitialized helper fails before loading; hidden factory keeps original missing/cause and suppresses metadata failure")
}

private fun metadata() {
    val info = initialize()
    val source = info.sourceDir
    val publicSource = info.publicSourceDir
    val split = info.splitSourceDirs.single()
    val publicSplit = info.splitPublicSourceDirs.single()
    info.packageName = "untrusted.changed"
    info.sourceDir = "/untrusted/base.apk"
    info.publicSourceDir = "/untrusted/public.apk"
    info.splitNames[0] = "untrusted.split"
    info.splitSourceDirs[0] = "/untrusted/split.apk"
    info.splitPublicSourceDirs[0] = "/untrusted/public-split.apk"
    info.sharedLibraryFiles[0] = "/untrusted/library.jar"
    val host = Fixture.Host()
    ModuleResourceContext.create(host)
    val received = host.pm.receivedInfo.single()
    check(received !== info && received.packageName == "t.mma")
    check(received.sourceDir == source && received.publicSourceDir == publicSource)
    check(received.splitSourceDirs.single() == split && received.splitPublicSourceDirs.single() == publicSplit)
    check(received.splitNames.single() == "config.zh" && received.sharedLibraryFiles.single() == "/system/framework/shared.jar")
    check(received.splitSourceDirs !== info.splitSourceDirs && received.splitPublicSourceDirs !== info.splitPublicSourceDirs)
    check(received.splitNames !== info.splitNames && received.sharedLibraryFiles !== info.sharedLibraryFiles)
    check(host.pm.resourceNames.isEmpty() && host.pm.applicationQueries.isEmpty())

    for (pkg in listOf<String?>(null, "", "com.tencent.mm", "t.mma.extra")) {
        check(failure { ModuleResourceContext.initialize(Fixture.trustedInfo().apply { packageName = pkg }) } is IllegalArgumentException)
    }
    for (path in listOf<String?>(null, "", " ", "\t\n")) {
        check(failure { ModuleResourceContext.initialize(Fixture.trustedInfo().apply { sourceDir = path }) } is IllegalArgumentException)
    }
    val afterInvalid = Fixture.Host()
    ModuleResourceContext.create(afterInvalid)
    check(afterInvalid.pm.receivedInfo.single().sourceDir == source) { "invalid initialize overwrote trusted metadata" }

    for (emptyPublic in listOf<String?>(null, "", "  ")) {
        val fallback = Fixture.trustedInfo().apply { publicSourceDir = emptyPublic; splitPublicSourceDirs = null }
        ModuleResourceContext.initialize(fallback)
        fallback.splitSourceDirs[0] = "/input/mutated.apk"
        val next = Fixture.Host()
        ModuleResourceContext.create(next)
        val loaded = next.pm.receivedInfo.single()
        check(loaded.publicSourceDir == fallback.sourceDir)
        check(loaded.splitPublicSourceDirs.contentEquals(arrayOf("/data/app/trusted/split.apk")))
        check(loaded.splitSourceDirs !== loaded.splitPublicSourceDirs)
    }
    ModuleResourceContext.initialize(Fixture.trustedInfo().apply {
        splitSourceDirs = null
        splitPublicSourceDirs = null
    })
    val noSplits = Fixture.Host()
    ModuleResourceContext.create(noSplits)
    check(noSplits.pm.receivedInfo.single().splitSourceDirs == null)
    check(noSplits.pm.receivedInfo.single().splitPublicSourceDirs == null)

    initialize()
    val poison = Fixture.Host()
    poison.pm.poisonReceivedArrays = true
    ModuleResourceContext.create(poison)
    poison.pm.poisonReceivedArrays = false
    ModuleResourceContext.create(poison)
    val second = poison.pm.receivedInfo.last()
    check(second !== poison.pm.receivedInfo.first())
    check(second.sourceDir == "/data/app/trusted/base.apk")
    check(second.splitSourceDirs.single() == "/data/app/trusted/split.apk") { "PM mutated global trusted splitSourceDirs" }
    check(second.splitPublicSourceDirs.single() == "/data/app/trusted/public-split.apk") { "PM mutated global trusted splitPublicSourceDirs" }
    check(second.splitNames.single() == "config.zh") { "PM mutated global trusted splitNames" }
    check(second.sharedLibraryFiles.single() == "/system/framework/shared.jar") { "PM mutated global trusted sharedLibraryFiles" }
    check(poison.pm.resourceNames.isEmpty() && poison.pm.applicationQueries.isEmpty())
    val contextFields = ModuleResourceContext::class.java.declaredFields.filter {
        Modifier.isStatic(it.modifiers) && Context::class.java.isAssignableFrom(it.type)
    }
    check(contextFields.isEmpty()) { "module singleton retains host Context: $contextFields" }
    println("PASS metadata package/path validation, failed initialize atomicity, ingress/egress defensive copies and no global Context field")
}

private fun loadingAndFailures() {
    initialize()
    val host = Fixture.Host()
    val wrapped = ModuleResourceContext.create(host)
    check(wrapped.packageName == "t.mma" && wrapped.resources !== host.resources)
    check(host.pm.moduleResources.assets.lookedUpIds.single() == R.string.feature_home_side_panel_name) { "production resource table owner was not validated through the existing side-panel string ID" }
    check(wrapped.resources.getResourcePackageName(R.string.app_name) == "t.mma")
    check(host.pm.receivedInfo.size == 1 && host.pm.resourceNames.isEmpty() && host.pm.applicationQueries.isEmpty())
    check(host.applicationCalls == 1 && host.applicationFlags == Context.CONTEXT_IGNORE_SECURITY)
    val configured = host.createdApplicationContext.configuredContext
    check(wrapped === configured) { "helper substituted a hand-built wrapper for the platform configuration Context" }
    check(wrapped.getSystemService("layout_inflater") === configured.configuredService)
    check(host.getSystemService("layout_inflater") === host.service)
    check(host.resources === host.hostResources && host.theme === host.hostTheme)

    val wrongOwner = Fixture.Host().apply { pm.moduleResources.assets.owner = "com.tencent.mm" }
    check(failure { ModuleResourceContext.create(wrongOwner) } is IllegalStateException)
    val absentResource = Resources.NotFoundException("module-app-name-missing-original")
    val missingId = Fixture.Host().apply { pm.moduleResources.assets.lookupFailure = absentResource }
    check(failure { ModuleResourceContext.create(missingId) } === absentResource)
    val loadError = IllegalArgumentException("trusted-platform-load-original")
    val failing = Fixture.Host().apply { pm.infoFailure = loadError }
    check(failure { ModuleResourceContext.create(failing) } === loadError) { "reflection replaced original platform Throwable" }
    check(failing.pm.resourceNames.isEmpty())
    println("PASS trusted AppInfo overload/flags2, no metadata-name queries, actual side-panel resource ID owner rejection and original platform/resource Throwable identity")
}

private fun configurationGenerations() {
    initialize()
    val host = Fixture.Host()
    val originalHostResources = host.resources
    val originalHostConfig = host.resources.configuration
    val originalHostMetrics = host.resources.displayMetrics
    val sourceModuleConfig = Configuration(host.pm.moduleResources.configuration)
    val sourceModuleMetricsWidth = host.pm.moduleResources.displayMetrics.widthPixels
    host.resources.configuration.setLocale(Locale.SIMPLIFIED_CHINESE)
    val first = ModuleResourceContext.create(host)
    val firstResources = first.resources
    check(first.getString(R.string.app_name) == "模块中文")
    check(firstResources.configuration !== originalHostConfig)
    check(firstResources.configuration.bounds !== originalHostConfig.bounds)
    check(firstResources.displayMetrics !== originalHostMetrics)
    val firstWidth = firstResources.displayMetrics.widthPixels
    val firstBound = firstResources.configuration.bounds[2]
    originalHostConfig.bounds[2] = 1777
    originalHostMetrics.widthPixels = 1777
    originalHostConfig.setLocale(Locale.ENGLISH)
    originalHostConfig.uiMode = Configuration.UI_MODE_NIGHT_YES
    val second = ModuleResourceContext.create(host)
    check(second !== first && second.resources !== firstResources)
    check(second.getString(R.string.app_name) == "Module English")
    repeat(5) {
        check(first.getString(R.string.app_name) == "模块中文") { "first locale resource selection was contaminated by second generation" }
        check(second.getString(R.string.app_name) == "Module English")
    }
    check(firstResources.configuration.bounds[2] == firstBound)
    check(firstResources.displayMetrics.widthPixels == firstWidth)
    check(firstResources.configuration.locale.language == "zh")
    check(second.resources.configuration.bounds[2] == 1777)
    check(host.resources === originalHostResources && host.resources.configuration === originalHostConfig)
    check(host.resources.displayMetrics === originalHostMetrics && host.resources.configuration.locale == Locale.ENGLISH)
    check(host.pm.moduleResources.configuration.locale == sourceModuleConfig.locale)
    check(host.pm.moduleResources.displayMetrics.widthPixels == sourceModuleMetricsWidth)

    val override = Configuration().apply {
        setLocale(Locale.SIMPLIFIED_CHINESE)
        fontScale = 1.5f
        uiMode = Configuration.UI_MODE_NIGHT_NO
    }
    val third = second.createConfigurationContext(override)
    override.setLocale(Locale.ENGLISH)
    override.bounds[2] = 9999
    check(third !== second && third.resources !== second.resources)
    check(third.getString(R.string.app_name) == "模块中文")
    check(second.getString(R.string.app_name) == "Module English")
    check(first.getString(R.string.app_name) == "模块中文")
    check(third.resources.configuration.fontScale == 1.5f)
    check(third.resources.configuration.bounds[2] != 9999)
    for (module in listOf(first, second, third)) {
        val theme = module.theme
        check(theme.resources === module.resources) { "theme belongs to a different Resources generation" }
        check(module.assets === module.resources.assets && module.theme === theme)
        check(theme.styles.isNotEmpty()) { "framework theme was not retained" }
    }
    val other = ModuleResourceContext.create(Fixture.Host())
    check(other.resources !== first.resources && other.resources !== second.resources)
    println("PASS deep configuration/metrics snapshots, host/module source unmodified, same-source zh/en/zh generations remain independently readable and themes share each owner")
}

private fun visibleFactoryAndGates() {
    initialize()
    val versions = listOf(
        Triple("com.tencent.mm", "8.0.80", 3220),
        Triple("com.tencent.mm", "8.0.78", 3180),
        Triple("com.tencent.mm", "8.0.80", 3221),
        Triple("com.tencent.mm", "8.0.81", 3220),
        Triple("com.tencent.mm.alt", "8.0.80", 3220),
        Triple("other", "8.0.80", 3220),
    )
    for ((pkg, name, code) in versions) {
        val visible = Fixture.Host().apply {
            this.name = pkg
            pm.info.versionName = name
            pm.info.versionCode = code
        }
        val module = visible.visibleModule as Fixture.Snapshot
        val result = homeSidePanelModuleContext(visible)
        check(result.packageName == "t.mma" && visible.packageCalls == 1)
        check(visible.requestedPackage == "t.mma" && visible.requestedFlags == Context.CONTEXT_IGNORE_SECURITY)
        check(module.configurationCalls == 1 && module.receivedConfiguration !== visible.resources.configuration)
        check(visible.applicationCalls == 0 && visible.pm.receivedInfo.isEmpty() && visible.pm.resourceNames.isEmpty())
        if (pkg == "com.tencent.mm" && name == "8.0.80" && code == 3220) continue
        val hidden = Fixture.Host().apply {
            this.name = pkg
            pm.info.versionName = name
            pm.info.versionCode = code
            pm.hidden = true
            packageFailure = PackageManager.NameNotFoundException("unsupported-hidden:$pkg/$name/$code")
        }
        check(failure { homeSidePanelModuleContext(hidden) } === hidden.packageFailure)
        check(hidden.packageFailure!!.suppressed.isEmpty())
        check(hidden.applicationCalls == 0 && hidden.pm.receivedInfo.isEmpty() && hidden.pm.resourceNames.isEmpty())
    }
    val direct = Fixture.Host().apply { name = "t.mma"; hostResources.assets.owner = "t.mma" }
    check(homeSidePanelModuleContext(direct).packageName == "t.mma")
    check(direct.packageCalls == 0 && direct.configurationCalls == 1 && direct.applicationCalls == 0)
    val security = SecurityException("visible-context-original-security")
    val restricted = Fixture.Host().apply { packageFailure = security }
    check(failure { homeSidePanelModuleContext(restricted) } === security)
    check(restricted.applicationCalls == 0 && restricted.pm.receivedInfo.isEmpty())
    val invalid = Fixture.Host().apply {
        visibleModule = Fixture.Snapshot(this, "wrong.package", pm.moduleResources, pm.moduleResources.configuration)
    }
    check(failure { homeSidePanelModuleContext(invalid) } is IllegalStateException)
    check(invalid.applicationCalls == 0)
    val failedVersion = hiddenHost().apply { pm.versionFailure = IllegalArgumentException("unreadable-host-version") }
    check(failure { homeSidePanelModuleContext(failedVersion) } === failedVersion.packageFailure)
    check(failedVersion.applicationCalls == 0)
    println("PASS complete factory preserves visible legacy/module paths, ignores non-NameNotFound failures and isolates fallback to exact package/name/code")
}

private fun specificHidden() {
    initialize()
    val host = hiddenHost()
    val result = runCatching { homeSidePanelModuleContext(host) }
    val actual = result.getOrNull()
    val thrown = result.exceptionOrNull()
    // Only the proven package-name lookup regression gets the dedicated status.
    // A missing runtime dependency, reflection/setup error or unrelated assertion
    // must keep its ordinary exception/exit code and cannot impersonate a mutant.
    if (thrown != null) {
        if (thrown !== host.packageFailure || host.pm.resourceNames != listOf("t.mma") ||
            thrown.suppressed.singleOrNull() !is PackageManager.NameNotFoundException ||
            thrown.suppressed.single().message != "module-hidden-to-name-resource-query") throw thrown
        System.err.println("EXPECTED_SPECIFIC_HIDDEN_APPINFO_ASSERTION_42: exact3220 hidden package must load trusted AppInfo without byName lookup; error=${result.exceptionOrNull()}")
        kotlin.system.exitProcess(42)
    }
    check(actual?.packageName == "t.mma" && host.pm.receivedInfo.size == 1)
    check(host.pm.resourceNames.isEmpty() && host.pm.applicationQueries.isEmpty())
    check(actual.resources.getResourcePackageName(R.string.app_name) == "t.mma")
    check(host.packageCalls == 1 && host.applicationCalls == 1)
    check(host.packageFailure!!.suppressed.isEmpty())
    check(host.pm.packageQueries.all { it == "com.tencent.mm" })
    println("PASS exact3220 hidden package recovers through trusted AppInfo and module resource owner")
}

private fun fallbackFailures() {
    initialize()
    val fallbackError = IllegalArgumentException("fallback-load-original")
    val missingCause = IllegalStateException("package-missing-original-cause")
    val existing = IllegalArgumentException("preexisting-suppressed")
    val host = hiddenHost().apply { pm.infoFailure = fallbackError }
    val primary = host.packageFailure!!
    primary.initCause(missingCause)
    primary.addSuppressed(existing)
    val actual = failure { homeSidePanelModuleContext(host) }
    check(actual === primary && actual.cause === missingCause)
    check(actual.suppressed.contentEquals(arrayOf(existing, fallbackError))) { "fallback failure lost original identity/cause/suppressed order" }
    val wrong = hiddenHost().apply { pm.moduleResources.assets.owner = "wrong.owner" }
    check(failure { homeSidePanelModuleContext(wrong) } === wrong.packageFailure)
    check(wrong.packageFailure!!.suppressed.single() is IllegalStateException)
    println("PASS hidden fallback failures preserve original missing as primary, original cause and existing suppressed, and attach original fallback Throwable")
}

private fun api102Wiring() {
    initialize().also { it.sourceDir = "/unused/input-mutation.apk" }
    EntryTrace.reset()
    val entry = Api102ModuleEntry()
    entry.suppliedModuleInfo = Fixture.trustedInfo().apply { sourceDir = "/framework/fresh-module.apk" }
    val legacyInfo = ApplicationInfo().apply { packageName = "com.tencent.mm"; sourceDir = "/host/base.apk" }
    val loader = Fixture.Host().classLoader
    val param = object : XposedModuleInterface.PackageReadyParam {
        override fun getPackageName(): String = "com.tencent.mm"
        override fun getClassLoader(): ClassLoader = loader
        override fun getApplicationInfo(): ApplicationInfo = legacyInfo
    }
    var legacyCalls = 0
    EntryTrace.onLegacy = java.util.function.Consumer { forwarded ->
        legacyCalls++
        check(forwarded.packageName == "com.tencent.mm" && forwarded.appInfo === legacyInfo && forwarded.classLoader === loader)
        val host = hiddenHost()
        ModuleResourceContext.create(host)
        check(host.pm.receivedInfo.single().sourceDir == "/framework/fresh-module.apk") { "API102 did not initialize trusted module metadata before legacy bootstrap" }
    }
    entry.onPackageReady(param)
    check(legacyCalls == 1 && EntryTrace.failures.isEmpty()) { "API102 bootstrap error ${EntryTrace.failures}" }
    check(EntryTrace.events == listOf("attach", "module-info", "legacy-entry")) { "API102 attach/metadata/bootstrap order ${EntryTrace.events}" }
    entry.suppliedModuleInfo.sourceDir = "/framework/mutated-after-callback.apk"
    val after = Fixture.Host()
    ModuleResourceContext.create(after)
    check(after.pm.receivedInfo.single().sourceDir == "/framework/fresh-module.apk")
    EntryTrace.reset()
    entry.suppliedModuleInfo = Fixture.trustedInfo().apply { packageName = "invalid.framework.module" }
    EntryTrace.onLegacy = java.util.function.Consumer {
        legacyCalls++
        val retained = Fixture.Host()
        ModuleResourceContext.create(retained)
        check(retained.pm.receivedInfo.single().sourceDir == "/framework/fresh-module.apk")
    }
    entry.onPackageReady(param)
    check(legacyCalls == 2 && EntryTrace.failures.single() is IllegalArgumentException)
    check(EntryTrace.events == listOf("attach", "module-info", "log", "legacy-entry"))
    EntryTrace.reset()
    entry.onPackageReady(null)
    entry.onPackageReady(object : XposedModuleInterface.PackageReadyParam {
        override fun getPackageName(): String = "other.app"
        override fun getClassLoader(): ClassLoader = loader
        override fun getApplicationInfo(): ApplicationInfo = legacyInfo
    })
    check(EntryTrace.events.isEmpty())
    println("PASS complete production API102 Java callback invokes static initialize after attach/before legacy bootstrap; host metadata remains legacy-only and resource initialization failure still bootstraps")
}

fun main(args: Array<String>) {
    if (args.contentEquals(arrayOf("specific-hidden"))) {
        specificHidden()
        return
    }
    check(args.isEmpty())
    uninitialized()
    metadata()
    loadingAndFailures()
    configurationGenerations()
    visibleFactoryAndGates()
    specificHidden()
    fallbackFailures()
    api102Wiring()
    println("PASS all trusted module resource behavior scenarios (explicit Android/PM doubles; complete production bytecode)")
}
