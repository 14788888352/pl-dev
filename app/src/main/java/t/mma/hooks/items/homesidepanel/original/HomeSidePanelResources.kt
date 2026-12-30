// SPDX-License-Identifier: GPL-3.0-or-later
// WeKit 1970 resource/serialization boundary. No layout or typography is reimplemented here.
package t.mma.hooks.items.homesidepanel.original

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import coil3.ImageLoader
import kotlinx.serialization.json.Json
import t.mma.BuildConfig
import t.mma.resources.ModuleResourceContext
import t.mma.utils.HLog

val DefaultJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    encodeDefaults = true
}

sealed interface BeautifyText {
    data class Resource(val id: Int, val args: List<Any> = emptyList()) : BeautifyText
    data class Raw(val value: String) : BeautifyText
}

fun beautifyText(id: Int, vararg args: Any): BeautifyText = BeautifyText.Resource(id, args.toList())

/** Never resolve module resource IDs in WeChat's resource table. */
fun homeSidePanelModuleContext(host: Context): Context {
    val module = if (host.packageName == BuildConfig.APPLICATION_ID) host else try {
        host.createPackageContext(BuildConfig.APPLICATION_ID, Context.CONTEXT_IGNORE_SECURITY)
    } catch (missing: PackageManager.NameNotFoundException) {
        if (!OriginalHomeSidePanelSettings.supports(host)) throw missing
        try {
            return ModuleResourceContext.create(host)
        } catch (recovery: Throwable) {
            missing.addSuppressed(recovery)
            throw missing
        }
    }
    check(module.packageName == BuildConfig.APPLICATION_ID)
    return module.createConfigurationContext(Configuration(host.resources.configuration))
}

fun Context.localizedBeautifyString(id: Int, vararg args: Any): String =
    homeSidePanelModuleContext(this).getString(id, *args)

fun Context.resolveBeautifyText(text: BeautifyText): String = when (text) {
    is BeautifyText.Resource -> localizedBeautifyString(text.id, *text.args.toTypedArray())
    is BeautifyText.Raw -> text.value
}

val LocalWeKitLocalizedContext = staticCompositionLocalOf<Context> {
    error("The original side-panel resource owner has not been installed")
}

internal val LocalOriginalPanelImageLoader = staticCompositionLocalOf<ImageLoader> {
    error("The original side-panel image owner has not been installed")
}

val GlobalImageLoader: ImageLoader
    @Composable get() = LocalOriginalPanelImageLoader.current

object WeLogger {
    fun w(tag: String, message: String, error: Throwable? = null) {
        if (error == null) HLog.w("[Hchat:$tag] $message") else HLog.e("[Hchat:$tag] $message", error)
    }
    fun e(tag: String, message: String, error: Throwable? = null) = HLog.e("[Hchat:$tag] $message", error)
}
