package t.mma.resources

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import t.mma.BuildConfig
import t.mma.R
import t.mma.utils.KavaReflector
import java.lang.reflect.InvocationTargetException

/** Module metadata supplied by the loading framework; never retain a host Context here. */
object ModuleResourceContext {
    @Volatile private var moduleInfo: ApplicationInfo? = null

    @JvmStatic
    fun initialize(info: ApplicationInfo) {
        require(info.packageName == BuildConfig.APPLICATION_ID) { "Unexpected module resource package" }
        require(!info.sourceDir.isNullOrBlank()) { "Module resource APK path is empty" }
        moduleInfo = copyInfo(info).apply {
            publicSourceDir = info.publicSourceDir?.takeIf(String::isNotBlank) ?: info.sourceDir
            splitPublicSourceDirs = info.splitPublicSourceDirs?.clone() ?: splitSourceDirs?.clone()
        }
    }

    private fun copyInfo(info: ApplicationInfo): ApplicationInfo = ApplicationInfo(info).apply {
        splitNames = info.splitNames?.clone()
        splitSourceDirs = info.splitSourceDirs?.clone()
        splitPublicSourceDirs = info.splitPublicSourceDirs?.clone()
        sharedLibraryFiles = info.sharedLibraryFiles?.clone()
    }

    /** Android's metadata overload avoids a package-name lookup and owns configuration resources. */
    fun create(host: Context): Context {
        val info = copyInfo(checkNotNull(moduleInfo) { "Module resource metadata is not initialized" })
        // Hidden SDK method, verified on Context/ContextImpl: (ApplicationInfo, int) -> Context.
        // Unlike createPackageContext(String, int), this passes trusted APK metadata to ActivityThread.
        val factory = KavaReflector.findMethodRecursive(
            Context::class.java, "createApplicationContext", ApplicationInfo::class.java, Int::class.javaPrimitiveType!!,
        )
        val module = try {
            checkNotNull(
                KavaReflector.invokeOrThrow(factory, host, info, Context.CONTEXT_IGNORE_SECURITY) as? Context,
            ) { "Module application context is unavailable" }
        } catch (wrapped: InvocationTargetException) {
            throw (wrapped.targetException ?: wrapped)
        }
        check(module.packageName == BuildConfig.APPLICATION_ID) { "Unexpected module context package" }
        val configured = module.createConfigurationContext(Configuration(host.resources.configuration))
        check(configured.packageName == BuildConfig.APPLICATION_ID)
        check(configured.resources.getResourcePackageName(R.string.feature_home_side_panel_name) == BuildConfig.APPLICATION_ID) {
            "Unexpected module resource table"
        }
        return configured
    }
}
