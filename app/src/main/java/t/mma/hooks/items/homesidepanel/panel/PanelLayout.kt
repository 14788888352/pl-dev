package t.mma.hooks.items.homesidepanel.panel

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import t.mma.hooks.items.homesidepanel.panel.data.PANEL_HITOKOTO_CATEGORIES
import t.mma.hooks.items.homesidepanel.panel.data.PanelHitokotoSettings
import t.mma.hooks.items.homesidepanel.panel.data.PanelWeatherCity
import java.util.UUID

internal enum class PanelCardType(val title: String) {
    DATE_TIME("日期与时间"), WEATHER("天气"), WALLET("钱包"), HITOKOTO("一言"), IMAGE("图片"),
    HORIZONTAL_ACTIONS("横向磁贴"), VERTICAL_ACTIONS("纵向列表"),
}

internal enum class PanelActionKind(val title: String) {
    ADD_FRIEND("添加朋友"), SCAN("扫一扫"), MOMENTS("朋友圈"), WALLET("钱包"), CHANNELS("视频号"),
    WECHAT_SETTINGS("设置"), FAVORITES("收藏夹"), WEKIT_SETTINGS("Hchat设置"),
    RESTART_WECHAT("重启微信"), FORCE_STOP_WECHAT("强行停止"), MARK_ALL_READ("清空未读"),
}

internal data class PanelAction(val kind: PanelActionKind, val id: String = UUID.randomUUID().toString())

internal enum class PanelScale(val title: String) {
    CROP("裁剪填充"), FIT("完整显示"), FILL_BOUNDS("拉伸填充"), AUTO_RATIO("适应比例"),
}

internal data class PanelCard(
    val type: PanelCardType,
    val id: String = UUID.randomUUID().toString(),
    val showLunarCalendar: Boolean = false,
    val city: PanelWeatherCity = PanelWeatherCity("北京", 39.9042, 116.4074),
    val hideBalanceByDefault: Boolean = false,
    val settings: PanelHitokotoSettings = PanelHitokotoSettings(),
    val imageAssetId: String? = null,
    val imageWidthPx: Int? = null,
    val imageHeightPx: Int? = null,
    val heightDp: Int = 240,
    val scaleMode: PanelScale = PanelScale.CROP,
    val actions: List<PanelAction> = emptyList(),
)

internal fun validPanelAssetId(id: String): Boolean = id.length == 36 &&
    runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)

internal fun checkPanelImageSize(width: Int, height: Int) {
    require(width > 0 && height > 0) { "图片尺寸无效" }
    require(width.toLong() * height <= 50_000_000L) { "图片超过 5000 万像素" }
    require(maxOf(width, height) <= minOf(width, height) * 100L) { "图片长宽比超过 100:1" }
}

internal object PanelLayout {
    const val KEY = "home_side_panel_layout"
    private const val VERSION = 1
    private const val MAX_CHARS = 512 * 1024

    private fun defaultId(key: String) = UUID.nameUUIDFromBytes("$KEY:$key".toByteArray()).toString()

    fun defaults(): List<PanelCard> = listOf(
        PanelCard(PanelCardType.DATE_TIME, defaultId("date_time")),
        PanelCard(PanelCardType.WEATHER, defaultId("weather")),
        PanelCard(PanelCardType.WALLET, defaultId("wallet")),
        PanelCard(PanelCardType.VERTICAL_ACTIONS, defaultId("vertical_actions"), actions = listOf(
            PanelActionKind.ADD_FRIEND, PanelActionKind.MOMENTS, PanelActionKind.CHANNELS,
            PanelActionKind.MARK_ALL_READ, PanelActionKind.WEKIT_SETTINGS,
        ).map { PanelAction(it, defaultId(it.name)) }),
        PanelCard(PanelCardType.HITOKOTO, defaultId("hitokoto")),
    )

    private fun validate(cards: List<PanelCard>) {
        val ids = hashSetOf<String>()
        fun unique(id: String) = require(id.isNotBlank() && ids.add(id)) { "卡片或动作 ID 为空或重复" }
        for (card in cards) {
            unique(card.id)
            when (card.type) {
                PanelCardType.WEATHER -> require(card.city.isValid()) { "城市信息无效" }
                PanelCardType.HITOKOTO -> card.settings.validationMessage()?.let { throw IllegalArgumentException(it) }
                PanelCardType.IMAGE -> {
                    card.imageAssetId?.let { require(validPanelAssetId(it)) { "图片 ID 无效" } }
                    require(card.heightDp in 80..800 && card.heightDp % 8 == 0) { "图片高度无效" }
                    val w = card.imageWidthPx
                    val h = card.imageHeightPx
                    if (w != null || h != null) {
                        require(card.imageAssetId != null && w != null && h != null) { "图片尺寸不完整" }
                        checkPanelImageSize(w, h)
                    }
                }
                PanelCardType.HORIZONTAL_ACTIONS, PanelCardType.VERTICAL_ACTIONS -> card.actions.forEach { unique(it.id) }
                PanelCardType.DATE_TIME, PanelCardType.WALLET -> Unit
            }
        }
    }

    // Avoid org.json's string/number coercions, particularly for IDs and version checks.
    private fun JSONObject.intOrNull(key: String) = if (isNull(key)) null else get(key) as Int
    private fun JSONObject.flag(key: String, default: Boolean) = if (has(key)) get(key) as Boolean else default

    private fun readSettings(json: JSONObject): PanelHitokotoSettings {
        val categories = if (json.has("categories")) {
            val array = json.getJSONArray("categories")
            (0 until array.length()).mapTo(linkedSetOf()) { array.get(it) as String }
        } else PANEL_HITOKOTO_CATEGORIES
        return PanelHitokotoSettings(
            categories, json.intOrNull("minLength"), json.intOrNull("maxLength"),
            json.flag("showSource", true), json.flag("showAuthor", true),
        )
    }

    private fun readCard(json: JSONObject): PanelCard {
        val type = PanelCardType.valueOf(json.getString("cardType").uppercase())
        val id = json.get("id") as String
        return when (type) {
            PanelCardType.DATE_TIME -> PanelCard(type, id, showLunarCalendar = json.flag("showLunarCalendar", false))
            PanelCardType.WALLET -> PanelCard(type, id, hideBalanceByDefault = json.flag("hideBalanceByDefault", false))
            PanelCardType.WEATHER -> {
                val city = json.getJSONObject("city")
                PanelCard(type, id, city = PanelWeatherCity(
                    city.get("name") as String,
                    (city.get("latitude") as Number).toDouble(),
                    (city.get("longitude") as Number).toDouble(),
                ))
            }
            PanelCardType.HITOKOTO -> PanelCard(type, id, settings =
                if (json.has("settings")) readSettings(json.getJSONObject("settings")) else PanelHitokotoSettings())
            PanelCardType.IMAGE -> PanelCard(
                type, id,
                imageAssetId = if (json.isNull("imageAssetId")) null else json.get("imageAssetId") as String,
                imageWidthPx = json.intOrNull("imageWidthPx"), imageHeightPx = json.intOrNull("imageHeightPx"),
                heightDp = if (json.has("heightDp")) json.get("heightDp") as Int else 240,
                scaleMode = if (json.has("scaleMode")) PanelScale.valueOf(json.getString("scaleMode")) else PanelScale.CROP,
            )
            PanelCardType.HORIZONTAL_ACTIONS, PanelCardType.VERTICAL_ACTIONS -> {
                val array = json.getJSONArray("actions")
                PanelCard(type, id, actions = List(array.length()) { index ->
                    val action = array.getJSONObject(index)
                    PanelAction(PanelActionKind.valueOf(action.getString("kind")), action.get("id") as String)
                })
            }
        }
    }

    fun decode(raw: String): List<PanelCard> {
        require(raw.length <= MAX_CHARS)
        val tokener = JSONTokener(raw)
        val root = tokener.nextValue() as JSONObject
        require(tokener.nextClean() == '\u0000')
        // In v1 the serializer could omit the default version.
        require(!root.has("version") || root.get("version") == VERSION) { "不支持的布局版本" }
        val cards = root.getJSONArray("cards")
        return List(cards.length()) { readCard(cards.getJSONObject(it)) }.also(::validate)
    }

    private fun writeCard(card: PanelCard): JSONObject {
        val json = JSONObject().put("id", card.id).put("cardType", card.type.name.lowercase())
        return when (card.type) {
            PanelCardType.DATE_TIME -> json.put("showLunarCalendar", card.showLunarCalendar)
            PanelCardType.WALLET -> json.put("hideBalanceByDefault", card.hideBalanceByDefault)
            PanelCardType.WEATHER -> json.put("city", JSONObject().put("name", card.city.name)
                .put("latitude", card.city.latitude).put("longitude", card.city.longitude))
            PanelCardType.HITOKOTO -> with(card.settings) {
                json.put("settings", JSONObject().put("categories", JSONArray(categories.sorted()))
                    .put("minLength", minLength).put("maxLength", maxLength)
                    .put("showSource", showSource).put("showAuthor", showAuthor))
            }
            PanelCardType.IMAGE -> json.put("imageAssetId", card.imageAssetId)
                .put("imageWidthPx", card.imageWidthPx).put("imageHeightPx", card.imageHeightPx)
                .put("heightDp", card.heightDp).put("scaleMode", card.scaleMode.name)
            PanelCardType.HORIZONTAL_ACTIONS, PanelCardType.VERTICAL_ACTIONS -> json.put("actions", JSONArray().apply {
                card.actions.forEach { put(JSONObject().put("id", it.id).put("kind", it.kind.name)) }
            })
        }
    }

    fun encode(cards: List<PanelCard>): String {
        validate(cards)
        val array = JSONArray()
        cards.forEach { array.put(writeCard(it)) }
        return JSONObject().put("version", VERSION).put("cards", array).toString().also { require(it.length <= MAX_CHARS) }
    }

    private fun firstLayout(prefs: SharedPreferences): List<PanelCard> {
        val city = PanelWeatherCity(
            prefs.getString("weather_city", null) ?: return defaults(),
            prefs.getString("weather_lat", null)?.toDoubleOrNull() ?: return defaults(),
            prefs.getString("weather_lon", null)?.toDoubleOrNull() ?: return defaults(),
        )
        if (!city.isValid()) return defaults()
        return defaults().map { if (it.type == PanelCardType.WEATHER) it.copy(city = city) else it }
    }

    fun load(prefs: SharedPreferences): List<PanelCard> = try {
        prefs.getString(KEY, null)?.let(::decode) ?: firstLayout(prefs)
    } catch (_: Exception) {
        // Keep even an unknown future version intact until an explicit user save.
        defaults()
    } catch (_: StackOverflowError) {
        // Android JSONTokener recursively parses arbitrary nested objects.
        defaults()
    }

    fun save(prefs: SharedPreferences, cards: List<PanelCard>): Boolean = try {
        val raw = encode(cards)
        prefs.edit().putString(KEY, raw).commit()
    } catch (_: Exception) {
        false
    }
}
