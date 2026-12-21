package t.mma.hooks.items.homesidepanel.panel.data

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.items.homesidepanel.HomeSidePanelPageLauncher
import t.mma.hooks.items.homesidepanel.HomeSidePanelSettings
import t.mma.utils.HLog
import java.io.Closeable
import java.util.concurrent.atomic.AtomicLong

/** Owned by the visible panel; create is inert, close/detach cancels every pending callback. */
internal class HomeSidePanelDataAdapter(context: Context) : Closeable {
    // Do not retain the Activity, and do not put transient network data into configuration backup.
    private val application = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val requests = PanelDataRequests({ main.post(it); Unit }, {
        val now = SystemClock.elapsedRealtime()
        val previous = lastErrorAt.get()
        if (now - previous >= 30_000L && lastErrorAt.compareAndSet(previous, now)) {
            HLog.e("[Hchat:HomeSidePanel] 卡片数据读取失败", it)
        }
    })
    private val http = PanelDataHttp()
    private val weatherRequests = PanelDataRequestPool<PanelWeatherSnapshot>(requests)
    private val quoteRequests = PanelDataRequestPool<PanelHitokotoSnapshot>(requests)
    private val cityRequests = PanelDataRequestPool<List<PanelWeatherCity>>(requests)
    private val weatherCache = Cache<PanelWeatherSnapshot>(12)
    private val quoteCache = Cache<PanelHitokotoSnapshot>(8)
    private val starts = linkedMapOf<String, Long>()
    private val lastErrorAt = AtomicLong(-60_000L)

    fun loadWeather(
        city: PanelWeatherCity,
        force: Boolean = false,
        callback: (PanelDataState<PanelWeatherSnapshot>) -> Unit,
    ): PanelDataRequest {
        val key = "${city.latitude},${city.longitude}"
        return weatherRequests.request(key, callback) { scope ->
            if (!city.isValid()) throw PanelDataUnavailable("请先选择有效的天气城市")
            weatherCache.get(key, if (force) MIN_REFRESH_MS else WEATHER_TTL_MS)?.let { return@request it.copy(city = city) }
            throttle("weather:$key", scope)
            val snapshot = PanelDataParsers.weather(city, http.get(PanelDataParsers.weatherUrl(city), scope))
            scope.ensureActive()
            weatherCache.put(key, snapshot)
            snapshot
        }
    }

    fun searchCities(
        query: String,
        callback: (PanelDataState<List<PanelWeatherCity>>) -> Unit,
    ): PanelDataRequest {
        val normalized = query.trim()
        return cityRequests.request(normalized, callback) { scope ->
            if (normalized.isEmpty()) return@request emptyList()
            if (normalized.length > 80) throw PanelDataUnavailable("城市搜索内容过长")
            PanelDataParsers.cities(http.get(PanelDataParsers.citiesUrl(normalized), scope))
        }
    }

    fun loadHitokoto(
        settings: PanelHitokotoSettings = PanelHitokotoSettings(),
        force: Boolean = false,
        callback: (PanelDataState<PanelHitokotoSnapshot>) -> Unit,
    ): PanelDataRequest {
        // Snapshot a caller-supplied mutable Set before computing the key or starting work.
        val snapshot = settings.copy(categories = settings.categories.toSet())
        val key = snapshot.requestKey()
        return quoteRequests.request(key, callback) { scope ->
            snapshot.validationMessage()?.let { throw PanelDataUnavailable(it) }
            quoteCache.get(key, if (force) MIN_REFRESH_MS else QUOTE_TTL_MS)?.let { return@request it }
            throttle("quote:$key", scope)
            val value = PanelDataParsers.hitokoto(http.get(PanelDataParsers.hitokotoUrl(snapshot), scope,
                PanelDataHttp.MAX_HITOKOTO_BYTES), snapshot)
            scope.ensureActive()
            quoteCache.put(key, value)
            value
        }
    }

    fun loadProfile(callback: (PanelDataState<PanelProfileSnapshot>) -> Unit): PanelDataRequest {
        var accountId: String? = null
        return requests.request({ state ->
            if (state is PanelDataState.Ready && WeChatApis.account()?.selfWxId() != accountId) {
                callback(PanelDataState.Unavailable("微信账号已切换，请刷新资料"))
            } else callback(state)
        }) { scope ->
            val account = WeChatApis.account() ?: throw PanelDataUnavailable("微信账号资料尚未就绪")
            val id = account.selfWxId().orEmpty().trim()
            if (id.isEmpty()) throw PanelDataUnavailable("微信账号资料尚未就绪")
            accountId = id
            val contact = WeChatApis.contacts()?.getContact(id)
            val result = PanelProfileSnapshot(id, account.selfName().orEmpty().trim(),
                contact?.avatarUrl.orEmpty(), account.signature().orEmpty(),
                account.province().orEmpty(), account.city().orEmpty())
            scope.ensureActive()
            if (WeChatApis.account()?.selfWxId() != id) throw PanelDataUnavailable("微信账号已切换，请刷新资料")
            result
        }
    }

    fun loadWallet(callback: (PanelDataState<PanelWalletSnapshot>) -> Unit): PanelDataRequest =
        requests.request(callback) { throw PanelDataUnavailable("余额暂不可用，请打开微信钱包查看") }

    /** Reuse Hchat's existing verified official-page routes, never a replacement wallet screen. */
    fun openWallet(activity: Activity): Boolean =
        HomeSidePanelPageLauncher.openShortcut(activity, HomeSidePanelSettings.Shortcut.WALLET)

    fun openPaymentCode(activity: Activity): Boolean =
        HomeSidePanelPageLauncher.openShortcut(activity, HomeSidePanelSettings.Shortcut.PAY)

    /** Compatible with the existing HomeWeather preferences contract; no guessed default city. */
    fun selectedWeatherCity(settings: SharedPreferences): PanelWeatherCity? = runCatching {
        PanelWeatherCity(settings.getString("weather_city", "").orEmpty(),
            settings.getString("weather_lat", "")?.toDoubleOrNull() ?: return null,
            settings.getString("weather_lon", "")?.toDoubleOrNull() ?: return null).takeIf { it.isValid() }
    }.getOrNull()

    fun cancelAll() {
        weatherRequests.clear()
        quoteRequests.clear()
        cityRequests.clear()
        requests.cancelAll()
    }

    override fun close() {
        weatherRequests.close()
        quoteRequests.close()
        cityRequests.close()
        requests.close()
        http.close()
        weatherCache.clear()
        quoteCache.clear()
        synchronized(starts) { starts.clear() }
    }

    private fun throttle(key: String, scope: PanelDataRequests.Scope) {
        scope.ensureActive()
        val now = SystemClock.elapsedRealtime()
        synchronized(starts) {
            val previous = starts[key]
            if (previous != null && now - previous in 0 until MIN_REFRESH_MS) {
                throw PanelDataUnavailable("刷新过于频繁，请稍后重试")
            }
            starts.remove(key)
            starts[key] = now
            while (starts.size > 32) starts.remove(starts.keys.first())
        }
        // Cancellation is not a failed refresh; allow a promptly reopened panel to try again.
        scope.onCancel { synchronized(starts) { if (starts[key] == now) starts.remove(key) } }
    }

    /** Small owner-local memory caches; never SharedPreferences, files, or backup participants. */
    private class Cache<T>(private val limit: Int) {
        private data class Value<T>(val data: T, val elapsed: Long)
        private val values = linkedMapOf<String, Value<T>>()
        @Synchronized fun get(key: String, ttl: Long): T? = values[key]?.takeIf {
            SystemClock.elapsedRealtime() - it.elapsed in 0..ttl
        }?.data
        @Synchronized fun put(key: String, data: T) {
            values.remove(key)
            values[key] = Value(data, SystemClock.elapsedRealtime())
            while (values.size > limit) values.remove(values.keys.first())
        }
        @Synchronized fun clear() = values.clear()
    }

    private companion object {
        const val MIN_REFRESH_MS = 1_000L
        const val WEATHER_TTL_MS = 3 * 60 * 60_000L
        const val QUOTE_TTL_MS = 10 * 60_000L
    }
}
