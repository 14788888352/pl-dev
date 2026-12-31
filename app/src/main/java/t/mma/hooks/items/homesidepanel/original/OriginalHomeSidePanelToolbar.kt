// SPDX-License-Identifier: GPL-3.0-or-later
package t.mma.hooks.items.homesidepanel.original

import android.app.Activity
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import coil3.ImageLoader
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.CachePolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import t.mma.R
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.items.homesidepanel.HomeSidePanelPageLauncher
import t.mma.ui.miuix.EmbeddedComposeOwner
import t.mma.ui.miuix.settingsComposeViewContext
import t.mma.utils.HLog
import kotlin.math.roundToInt

/** A main-thread-owned host for the unchanged original home toolbar composable. */
internal class OriginalHomeSidePanelToolbar(
    private val activity: Activity,
    private val onAvatarClick: () -> Unit,
) : AutoCloseable {
    val view = FrameLayout(activity).apply {
        tag = "hchat_home_avatar_header"
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        clipChildren = false
        clipToPadding = false
        setPadding(0, 0, 0, 0)
    }

    private val composeView = ComposeView(settingsComposeViewContext(activity))
    private val owner = EmbeddedComposeOwner()
    private val imageClient = OkHttpClient.Builder().build()
    private val imageLoader = ImageLoader.Builder(activity.applicationContext)
        .components {
            add(OkHttpNetworkFetcherFactory(imageClient))
            if (Build.VERSION.SDK_INT >= 28) add(AnimatedImageDecoder.Factory()) else add(GifDecoder.Factory())
        }
        .memoryCache { MemoryCache.Builder().maxSizeBytes(32L * 1024 * 1024).build() }
        .memoryCachePolicy(CachePolicy.ENABLED)
        .diskCache(null)
        .diskCachePolicy(CachePolicy.DISABLED)
        .build()
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private val profileLoader = HomeSidePanelProfileLoader(HomeSidePanelCityIndex())
    private var profile by mutableStateOf(
        HomeSidePanelProfile("", "", "", HomeSidePanelStatusUiState.Loading),
    )
    private var imageRequestEpoch by mutableStateOf(0L)
    private var disposed = false
    private var active = false
    private var attached = false
    private var running = false
    private var profileJob: Job? = null
    private var generation = 0L
    private var lastProfileStartedAt: Long? = null
    private var lastErrorLoggedAt: Long? = null
    private var statusRefreshPending = false
    private var statusSubscription: AutoCloseable? = null
    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            attached = true
            syncActive()
            requestProfileIfActive()
        }

        override fun onViewDetachedFromWindow(view: View) {
            attached = false
            syncActive()
        }
    }

    init {
        try {
            owner.install(composeView)
            owner.attach()
            owner.installComposition(composeView)
            owner.setActive(false)
            composeView.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            composeView.setContent {
                val configuration = LocalConfiguration.current
                val localizedContext = remember(activity, configuration) { homeSidePanelModuleContext(activity) }
                CompositionLocalProvider(
                    LocalContext provides activity,
                    LocalNavigationEventDispatcherOwner provides owner,
                    LocalResources provides localizedContext.resources,
                    LocalWeKitLocalizedContext provides localizedContext,
                    LocalOriginalPanelImageLoader provides imageLoader,
                ) {
                    OriginalHomeSidePanelTheme(activity) {
                        key(imageRequestEpoch) {
                            HomeSidePanelToolbarContent(
                                profile = profile,
                                onAvatarClick = { if (running && !disposed) onAvatarClick() },
                                onStatusClick = ::openStatus,
                            )
                        }
                    }
                }
            }
            view.addView(
                composeView,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
            installAvatarEffectAnchor()
            view.addOnAttachStateChangeListener(attachListener)
            statusSubscription = HomeSidePanelNative8080.addStatusListener(::onStatusChanged)
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    /** Global-layout callers share one pending job and a bounded identity-read frequency. */
    fun refresh(active: Boolean) {
        setActive(active)
        requestProfileIfActive()
    }

    fun setActive(active: Boolean) {
        if (disposed) return
        this.active = active
        val wasRunning = running
        syncActive()
        if (!wasRunning && running) requestProfileIfActive()
    }

    private fun syncActive() {
        if (disposed) return
        val next = active && attached && !activity.isFinishing && !activity.isDestroyed
        if (running == next) return
        running = next
        // The original avatar remembers an image failure by URL; cancelled background requests
        // must get a fresh request on resume instead of leaving that remembered failure behind.
        if (next) {
            refreshAccountIdentity()
            imageRequestEpoch++
        }
        owner.setActive(next)
        if (!next) {
            generation++
            statusRefreshPending = false
            // A cancelling IO job retains the pending gate until its finally block completes.
            profileJob?.cancel()
            imageClient.dispatcher.cancelAll()
        }
    }

    /** Native completion can arrive after the bounded initial wait has finished. */
    private fun onStatusChanged() {
        if (disposed || !running) return
        statusRefreshPending = true
        requestProfileIfActive()
    }

    private fun requestProfileIfActive() {
        if (disposed || !running || profileJob?.isCompleted == false) return
        statusRefreshPending = false
        val requestGeneration = ++generation
        // Retire the old account before an asynchronous request or its throttle delay starts.
        var requestWxId = refreshAccountIdentity()
        val task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                var pendingAttempts = 0
                while (pendingAttempts++ < PENDING_PROFILE_ATTEMPTS) {
                    lastProfileStartedAt?.let { last ->
                        val wait = PROFILE_REFRESH_INTERVAL_MS - (SystemClock.elapsedRealtime() - last)
                        if (wait > 0L) delay(wait)
                    }
                    ensureActive()
                    if (disposed || !running || requestGeneration != generation) return@launch
                    lastProfileStartedAt = SystemClock.elapsedRealtime()
                    requestWxId = refreshAccountIdentity()
                    if (requestWxId.isBlank()) continue
                    val loaded = profileLoader.loadIdentity()
                    ensureActive()
                    if (!disposed && running && requestGeneration == generation) {
                        val currentWxId = refreshAccountIdentity()
                        when {
                            currentWxId != requestWxId -> { generation++; return@launch }
                            loaded.wxId != currentWxId -> profile = profile.copy(status = HomeSidePanelStatusUiState.Error)
                            else -> profile = loaded
                        }
                    }
                    if (loaded.status != HomeSidePanelStatusUiState.Loading) return@launch
                }
            } catch (cancelled: CancellationException) {
                if (coroutineContext.isActive && !disposed && running && requestGeneration == generation) {
                    if (refreshAccountIdentity() != requestWxId) generation++
                    else profile = profile.copy(status = HomeSidePanelStatusUiState.Error)
                }
                throw cancelled
            } catch (error: Throwable) {
                if (!disposed && running && requestGeneration == generation) {
                    if (refreshAccountIdentity() != requestWxId) generation++
                    else profile = profile.copy(status = HomeSidePanelStatusUiState.Error)
                    val now = SystemClock.elapsedRealtime()
                    val last = lastErrorLoggedAt
                    if (last == null || now - last >= ERROR_LOG_INTERVAL_MS) {
                        lastErrorLoggedAt = now
                        HLog.e("[Hchat:HomeSidePanel] 原版首页头像栏资料读取失败", error)
                    }
                }
            } finally {
                if (profileJob === coroutineContext[Job]) {
                    profileJob = null
                    // A resume may have arrived while the cancelled contact read was unwinding.
                    if (!disposed && running && (statusRefreshPending || requestGeneration != generation)) requestProfileIfActive()
                }
            }
        }
        profileJob = task
        task.start()
    }

    /** UI retirement is owned here; the loader independently validates its IO snapshot. */
    private fun refreshAccountIdentity(): String {
        val currentWxId = runCatching { WeChatApis.account()?.refreshSelfWxId().orEmpty().trim() }.getOrDefault("")
        if (profile.wxId != currentWxId || currentWxId.isBlank()) {
            profile = HomeSidePanelProfile(
                currentWxId,
                "",
                "",
                if (currentWxId.isBlank()) HomeSidePanelStatusUiState.Error else HomeSidePanelStatusUiState.Loading,
            )
            imageRequestEpoch++
            imageClient.dispatcher.cancelAll()
            imageLoader.memoryCache?.clear()
        }
        return currentWxId
    }

    private fun openStatus() {
        if (disposed || !running || activity.isFinishing || activity.isDestroyed) return
        val currentWxId = refreshAccountIdentity()
        if (!WeTextStatusApi.openCurrentStatusActions(activity, currentWxId) &&
            !HomeSidePanelPageLauncher.openStatus(activity)
        ) {
            Toast.makeText(
                activity,
                activity.localizedBeautifyString(R.string.home_side_panel_open_status_failed),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    /** Invisible geometry only; the existing effect draws around the original 32dp avatar. */
    private fun installAvatarEffectAnchor() {
        fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).roundToInt()
        val anchor = FrameLayout(activity).apply {
            tag = "hchat_home_avatar_effect"
            clipChildren = false
            clipToPadding = false
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        val marker = ImageView(activity).apply {
            tag = "hchat_home_avatar"
            alpha = 0f
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        anchor.addView(marker, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER))
        view.addView(
            anchor,
            FrameLayout.LayoutParams(dp(32), dp(32), Gravity.START or Gravity.CENTER_VERTICAL).apply {
                marginStart = dp(16)
            },
        )
    }

    override fun close() {
        if (disposed) return
        disposed = true
        active = false
        running = false
        attached = false
        statusRefreshPending = false
        generation++
        fun cleanup(stage: String, action: () -> Unit) {
            runCatching(action).onFailure { HLog.e("[Hchat:HomeSidePanel] 原版首页头像栏释放失败 $stage", it) }
        }
        cleanup("status-listener") { statusSubscription?.close(); statusSubscription = null }
        cleanup("requests") { profileJob?.cancel(); profileJob = null; scope.cancel() }
        cleanup("listener") { view.removeOnAttachStateChangeListener(attachListener) }
        cleanup("composition") { composeView.disposeComposition() }
        cleanup("view") { (view.parent as? ViewGroup)?.removeView(view); view.removeAllViews() }
        cleanup("owner-clear") { owner.clear(composeView) }
        cleanup("owner-destroy") { owner.destroy() }
        cleanup("images") { imageLoader.shutdown() }
        cleanup("network") { imageClient.dispatcher.cancelAll(); imageClient.connectionPool.evictAll() }
        cleanup("executor") { imageClient.dispatcher.executorService.shutdownNow() }
    }

    private companion object {
        const val PROFILE_REFRESH_INTERVAL_MS = 1_500L
        const val PENDING_PROFILE_ATTEMPTS = 24
        const val ERROR_LOG_INTERVAL_MS = 30_000L
    }
}
