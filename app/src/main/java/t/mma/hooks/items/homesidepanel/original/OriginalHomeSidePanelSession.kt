// SPDX-License-Identifier: GPL-3.0-or-later
package t.mma.hooks.items.homesidepanel.original

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.runtime.remember
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import coil3.ImageLoader
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.CachePolicy
import okhttp3.OkHttpClient
import t.mma.hooks.items.homesidepanel.HomeSidePanelContentSession
import t.mma.hooks.items.homesidepanel.HomeAvatarPreferences
import t.mma.hooks.items.homesidepanel.HomeSidePanelSettings
import t.mma.ui.miuix.EmbeddedComposeOwner
import t.mma.ui.miuix.settingsComposeViewContext
import t.mma.utils.HLog

/** Mount the original composables; this class contains no replacement UI. */
internal class OriginalHomeSidePanelSession private constructor(
    private val activity: Activity,
    private val closePanel: (afterClosed: (() -> Unit)?) -> Unit,
) : HomeSidePanelContentSession {
    override val retainContentForClosingAnimation = true
    private val owner = EmbeddedComposeOwner()
    private val view = ComposeView(settingsComposeViewContext(activity))
    private val imageClient = OkHttpClient.Builder().build()
    private val imageLoader = ImageLoader.Builder(activity.applicationContext)
        .components {
            add(OkHttpNetworkFetcherFactory(imageClient))
            if (Build.VERSION.SDK_INT >= 28) add(AnimatedImageDecoder.Factory()) else add(GifDecoder.Factory())
        }
        .memoryCache { MemoryCache.Builder().maxSizeBytes(32L * 1024 * 1024).build() }
        .memoryCachePolicy(CachePolicy.ENABLED)
        .diskCachePolicy(CachePolicy.DISABLED)
        .build()
    private var disposed = false
    private var contentActive by mutableStateOf(true)
    private val avatarEffects = HomeAvatarEffectController()
    private val avatarPreferences = HomeSidePanelSettings.preferences(activity)
    private val legacyAvatarPreferences = HomeAvatarPreferences.legacyPreferences(activity)
    private var avatarAppearance by mutableStateOf(HomeAvatarPreferences.read(avatarPreferences, legacyAvatarPreferences))
    private val avatarPreferenceListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (HomeAvatarPreferences.isPreferenceKey(key)) view.post {
            if (!disposed) avatarAppearance = HomeAvatarPreferences.read(avatarPreferences, legacyAvatarPreferences)
        }
    }
    private val bridge = HomeSidePanelHostBridge(activity, closePanel = { afterClose ->
        closePanel(afterClose?.let { action ->
            { if (!activity.isFinishing && !activity.isDestroyed) action() }
        })
    })

    private fun attach(parent: ViewGroup) {
        avatarPreferences.registerOnSharedPreferenceChangeListener(avatarPreferenceListener)
        legacyAvatarPreferences.registerOnSharedPreferenceChangeListener(avatarPreferenceListener)
        owner.install(view)
        owner.attach()
        owner.installComposition(view)
        view.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        view.setContent {
            val configuration = LocalConfiguration.current
            val localizedContext = remember(activity, configuration) { homeSidePanelModuleContext(activity) }
            CompositionLocalProvider(
                LocalContext provides activity,
                LocalNavigationEventDispatcherOwner provides owner,
                LocalResources provides localizedContext.resources,
                LocalWeKitLocalizedContext provides localizedContext,
                LocalOriginalPanelImageLoader provides imageLoader,
                LocalHomeAvatarAppearance provides avatarAppearance,
                LocalHomeAvatarEffectsActive provides contentActive,
                LocalHomeAvatarEffectController provides avatarEffects,
            ) {
                OriginalHomeSidePanelTheme(activity) {
                    val state by bridge.state.uiState.collectAsState()
                    LaunchedEffect(bridge) {
                        bridge.state.messages.collect { message ->
                            if (contentActive && !disposed) Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
                        }
                    }
                    HomeSidePanelContent(state, bridge.state)
                }
            }
        }
        parent.addView(view, ViewGroup.LayoutParams(-1, -1))
        bridge.start()
        bridge.onPanelOpened()
    }

    override fun refresh() { if (!disposed && contentActive) bridge.onLauncherResumed() }
    override fun setActive(active: Boolean) {
        if (disposed || contentActive == active) return
        contentActive = active
        avatarEffects.setActive(active)
        bridge.setActive(active)
        owner.setActive(active)
    }
    override fun canSwipeClose(): Boolean = !disposed && bridge.canSwipeClose()
    override fun handleBack(): Boolean = !disposed && bridge.handleBack()
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean =
        !disposed && bridge.onActivityResult(requestCode, resultCode, data)

    override fun dispose() {
        if (disposed) return
        disposed = true
        contentActive = false
        fun cleanup(stage: String, action: () -> Unit) {
            runCatching(action).onFailure { HLog.e("[Hchat:HomeSidePanel] 原版侧栏释放失败 $stage", it) }
        }
        cleanup("avatar-effects") { avatarEffects.close() }
        cleanup("avatar-preferences") { avatarPreferences.unregisterOnSharedPreferenceChangeListener(avatarPreferenceListener) }
        cleanup("avatar-legacy-preferences") { legacyAvatarPreferences.unregisterOnSharedPreferenceChangeListener(avatarPreferenceListener) }
        cleanup("closed") { bridge.onPanelClosed() }
        cleanup("state") { bridge.close() }
        cleanup("composition") { view.disposeComposition() }
        cleanup("view") { (view.parent as? ViewGroup)?.removeView(view) }
        cleanup("owner-clear") { owner.clear(view) }
        cleanup("owner-destroy") { owner.destroy() }
        cleanup("images") { imageLoader.shutdown() }
        cleanup("network") { imageClient.dispatcher.cancelAll(); imageClient.connectionPool.evictAll() }
        cleanup("executor") { imageClient.dispatcher.executorService.shutdownNow() }
    }

    companion object {
        @Suppress("DEPRECATION")
        fun supports(activity: Activity): Boolean {
            val info = activity.packageManager.getPackageInfo(activity.packageName, 0)
            return info.versionName == "8.0.80" && info.versionCode.toLong() == 3220L
        }

        fun mount(activity: Activity, parent: ViewGroup, closePanel: (afterClosed: (() -> Unit)?) -> Unit): OriginalHomeSidePanelSession {
            val session = OriginalHomeSidePanelSession(activity, closePanel)
            return try { session.attach(parent); session } catch (error: Throwable) {
                session.dispose()
                throw error
            }
        }
    }
}
