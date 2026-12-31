package t.mma.hooks.items.homesidepanel.original

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.widget.ImageView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** UI contract retained without importing WeKit's host reflection or publishing fake status. */
data class TextStatus(
    val statusId: String,
    val description: String,
    val iconId: String,
    val userText: String = "",
)

object WeTextStatusApi {
    fun renderIcon(imageView: ImageView, iconId: String): Boolean =
        HomeSidePanelNative8080.renderIcon(imageView, iconId)

    fun openCurrentStatusActions(context: Context, wxId: String): Boolean =
        HomeSidePanelNative8080.openCurrentStatusActions(context, wxId)
}

internal fun showToast(context: Context, message: String) {
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}

/** One instance owns one Launcher host; disposing it never cancels another host's scope. */
class HomeSidePanelHostBridge(
    activity: Activity,
    closePanel: ((() -> Unit)?) -> Unit,
    initiallyActive: Boolean = false,
) : AutoCloseable {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val cityIndex = HomeSidePanelCityIndex()
    private val weather = HomeSidePanelWeather(cityIndex = cityIndex, client = client)
    private val hitokoto = HomeSidePanelHitokoto(client)
    private val runtime = HomeSidePanelRuntimeStore(
        weather, hitokoto, HomeSidePanelWalletBalanceSource, scope,
    ).apply { setActive(initiallyActive) }
    private var disposed = false
    private var active = initiallyActive
    private var statusSubscription: AutoCloseable? = null

    val state: HomeSidePanelState

    init {
        HomeSidePanelWalletBalanceSource.setActive(this, initiallyActive)
        state = try {
            HomeSidePanelPreferences.install(activity.applicationContext ?: activity)
            HomeSidePanelState(
                activity = activity,
                profile = HomeSidePanelProfileLoader(cityIndex),
                weather = weather,
                hitokoto = hitokoto,
                runtimeStore = runtime,
                location = HomeSidePanelLocation(cityIndex),
                scope = scope,
                closePanel = closePanel,
            ).apply { setActive(initiallyActive) }
        } catch (error: Throwable) {
            HomeSidePanelWalletBalanceSource.removeConsumer(this)
            try {
                runtime.close()
            } finally {
                scope.cancel()
                client.dispatcher.cancelAll()
                client.connectionPool.evictAll()
                client.dispatcher.executorService.shutdown()
            }
            throw error
        }
        statusSubscription = HomeSidePanelNative8080.addStatusListener {
            if (!disposed && active) state.onLauncherResumed()
        }
    }

    fun start() { if (!disposed) state.start() }
    fun onPanelOpened() { if (!disposed) { setActive(true); state.onPanelOpened() } }
    fun onPanelClosed() { if (!disposed) state.onPanelClosed() }
    fun onLauncherResumed() {
        if (disposed) return
        if (active) state.onLauncherResumed() else setActive(true)
    }
    fun setActive(value: Boolean) {
        if (disposed || active == value) return
        active = value
        HomeSidePanelWalletBalanceSource.setActive(this, value)
        state.setActive(value)
        if (value) state.onLauncherResumed()
    }
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean =
        !disposed && state.onActivityResult(requestCode, resultCode, data)
    // Original UI only starts drags in edit routes; leaving edit synchronously cancels its drag.
    fun canSwipeClose(): Boolean = !disposed && state.uiState.value.let {
        it.route == HomeSidePanelRoute.Home && !it.editing
    }
    fun handleBack(): Boolean = !disposed && state.consumeSettingsBack()
    override fun close() {
        if (disposed) return
        disposed = true
        statusSubscription?.close(); statusSubscription = null
        HomeSidePanelWalletBalanceSource.removeConsumer(this)
        try {
            state.close()
        } finally {
            client.dispatcher.cancelAll()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }
}
