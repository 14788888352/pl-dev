package t.mma.hooks.items.homesidepanel.panel.data

import t.mma.hooks.items.homeextension.HomeWeather

/** All missing values stay explicit; in particular an unavailable wallet is never zero. */
internal sealed interface PanelDataState<out T> {
    data object Idle : PanelDataState<Nothing>
    data object Loading : PanelDataState<Nothing>
    data class Ready<T>(val value: T) : PanelDataState<T>
    data class Unavailable(val message: String) : PanelDataState<Nothing>
}

internal fun interface PanelDataRequest {
    fun cancel()
}

internal data class PanelWeatherCity(val name: String, val latitude: Double, val longitude: Double) {
    fun isValid(): Boolean = name.isNotBlank() && name.length <= 256 &&
        latitude.isFinite() && latitude in -90.0..90.0 &&
        longitude.isFinite() && longitude in -180.0..180.0

    fun toHomeWeatherCity(): HomeWeather.City = HomeWeather.City(name, latitude, longitude)

    companion object {
        fun from(city: HomeWeather.City): PanelWeatherCity = PanelWeatherCity(city.name, city.latitude, city.longitude)
    }
}

internal data class PanelWeatherSnapshot(
    val city: PanelWeatherCity,
    val temperature: Int,
    val feelsLike: Int,
    val high: Int,
    val low: Int,
    val humidity: Int,
    /** Same unit as HomeWeather: km/h. */
    val windSpeed: Double,
    val condition: String,
    val weatherCode: Int,
    val fetchedAt: Long,
    val provider: String,
)

internal val PANEL_HITOKOTO_CATEGORIES: Set<String> = ('a'..'l').map(Char::toString).toSet()

internal data class PanelHitokotoSettings(
    val categories: Set<String> = PANEL_HITOKOTO_CATEGORIES,
    val minLength: Int? = null,
    val maxLength: Int? = null,
    val showSource: Boolean = true,
    val showAuthor: Boolean = true,
) {
    fun validationMessage(): String? = when {
        categories.isEmpty() -> "请至少选择一个一言分类"
        categories.any { it !in PANEL_HITOKOTO_CATEGORIES } -> "一言分类无效"
        minLength != null && minLength !in 0..MAX_LENGTH -> "一言最小长度应为 0–$MAX_LENGTH"
        maxLength != null && maxLength !in 0..MAX_LENGTH -> "一言最大长度应为 0–$MAX_LENGTH"
        minLength != null && maxLength != null && minLength > maxLength -> "一言最小长度应小于或等于最大长度"
        else -> null
    }

    /** Display-only options do not create duplicate network/cache entries. */
    fun requestKey(): String = categories.sorted().joinToString("") + ":$minLength:$maxLength"

    companion object { const val MAX_LENGTH = 1000 }
}

internal data class PanelHitokotoSnapshot(
    val uuid: String,
    val text: String,
    val source: String?,
    val author: String?,
    val fetchedAt: Long,
)

internal data class PanelProfileSnapshot(
    val wxId: String,
    val nickname: String,
    val avatarUrl: String,
    val signature: String,
    val province: String,
    val city: String,
)

/** A navigation affordance, deliberately without a numeric balance field. */
internal data class PanelWalletSnapshot(val officialEntryLabel: String = "打开微信钱包")
