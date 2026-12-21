package t.mma.hooks.items.homesidepanel.panel.data

import org.json.JSONObject
import t.mma.hooks.items.homeextension.HomeWeather
import java.net.URLEncoder
import kotlin.math.roundToInt

/** Same real Open-Meteo endpoints, coordinate ordering, units and condition mapping as HomeWeather. */
internal object PanelDataParsers {
    fun weatherUrl(city: PanelWeatherCity): String {
        require(city.isValid())
        return "https://api.open-meteo.com/v1/forecast?latitude=${city.latitude}&longitude=${city.longitude}" +
            "&current=temperature_2m,relative_humidity_2m,apparent_temperature,is_day,weather_code,wind_speed_10m" +
            "&daily=temperature_2m_max,temperature_2m_min,weather_code&timezone=auto&forecast_days=1"
    }

    fun citiesUrl(query: String): String =
        "https://geocoding-api.open-meteo.com/v1/search?name=${URLEncoder.encode(query, "UTF-8")}&count=10&language=zh&format=json"

    fun hitokotoUrl(settings: PanelHitokotoSettings): String {
        require(settings.validationMessage() == null)
        return "https://v1.hitokoto.cn/?encode=json&charset=utf-8" +
            settings.categories.sorted().joinToString("") { "&c=$it" } +
            (settings.minLength?.let { "&min_length=$it" } ?: "") +
            (settings.maxLength?.let { "&max_length=$it" } ?: "")
    }

    fun weather(city: PanelWeatherCity, payload: String, now: Long = System.currentTimeMillis()): PanelWeatherSnapshot {
        require(city.isValid())
        val raw = JSONObject(payload)
        val units = raw.getJSONObject("current_units")
        check(units.getString("temperature_2m") == "°C" && units.getString("apparent_temperature") == "°C")
        check(units.getString("relative_humidity_2m") == "%" && units.getString("wind_speed_10m") == "km/h")
        val dailyUnits = raw.getJSONObject("daily_units")
        check(dailyUnits.getString("temperature_2m_max") == "°C" && dailyUnits.getString("temperature_2m_min") == "°C")
        val normalized = HomeWeather.normalizeBackup(raw)
        val current = normalized.getJSONObject("current")
        val daily = normalized.getJSONObject("daily")
        fun currentNumber(key: String, range: ClosedFloatingPointRange<Double>): Double =
            current.getDouble(key).also { check(it.isFinite() && it in range) }
        val temperature = currentNumber("temperature_2m", -150.0..100.0)
        val feels = currentNumber("apparent_temperature", -180.0..150.0)
        val humidity = currentNumber("relative_humidity_2m", 0.0..100.0)
        val wind = currentNumber("wind_speed_10m", 0.0..500.0)
        val high = daily.getJSONArray("temperature_2m_max").getDouble(0)
        val low = daily.getJSONArray("temperature_2m_min").getDouble(0)
        check(high.isFinite() && low.isFinite() && high in -150.0..100.0 && low in -150.0..100.0 && high >= low)
        return PanelWeatherSnapshot(city, temperature.roundToInt(), feels.roundToInt(), high.roundToInt(),
            low.roundToInt(), humidity.roundToInt(), wind, current.getString("condition"),
            current.getInt("weather_code"), now, "open-meteo")
    }

    fun cities(payload: String): List<PanelWeatherCity> {
        val results = JSONObject(payload).optJSONArray("results") ?: return emptyList()
        return (0 until minOf(results.length(), 10)).mapNotNull { index ->
            runCatching {
                val item = results.getJSONObject(index)
                val name = listOf(item.getString("name"), item.optString("admin1"), item.optString("country"))
                    .filter { it.isNotBlank() }.distinct().joinToString(" · ")
                PanelWeatherCity(name, item.getDouble("latitude"), item.getDouble("longitude")).takeIf { it.isValid() }
            }.getOrNull()
        }.distinctBy { Pair(it.latitude, it.longitude) }
    }

    fun hitokoto(payload: String, settings: PanelHitokotoSettings, now: Long = System.currentTimeMillis()): PanelHitokotoSnapshot {
        val item = JSONObject(payload)
        val uuid = item.getString("uuid").trim().also { check(it.isNotEmpty() && it.length <= 128) }
        val text = item.getString("hitokoto").trim().also { check(it.isNotEmpty() && it.length <= 4096) }
        val length = text.codePointCount(0, text.length)
        check(settings.minLength == null || length >= settings.minLength)
        check(settings.maxLength == null || length <= settings.maxLength)
        val type = item.optString("type")
        check(type.isEmpty() || type in settings.categories)
        fun optional(key: String): String? = if (item.isNull(key)) null else
            item.optString(key).trim().takeIf { it.isNotEmpty() && it.length <= 512 }
        return PanelHitokotoSnapshot(uuid, text, optional("from"), optional("from_who"), now)
    }
}
