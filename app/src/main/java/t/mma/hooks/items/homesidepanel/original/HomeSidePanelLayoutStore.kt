package t.mma.hooks.items.homesidepanel.original

import t.mma.hooks.items.homesidepanel.panel.PanelCard
import t.mma.hooks.items.homesidepanel.panel.PanelCardType
import t.mma.hooks.items.homesidepanel.panel.PanelLayout
import t.mma.hooks.items.homesidepanel.panel.data.PanelWeatherCity
import org.json.JSONObject
import org.json.JSONTokener

object HomeSidePanelLayoutStore {
    private const val MAX_LAYOUT_CHARS = 512 * 1024
    private val weatherCaches = mutableMapOf<String, WeatherCardCacheRecord>()
    private val hitokotoCaches = mutableMapOf<String, HitokotoCardCacheRecord>()

    /** Reads never write: old/unknown/corrupt raw configuration remains untouched. */
    fun load(): HomeSidePanelLayoutLoad = load(HomeSidePanelPreferences.layoutRaw)

    fun load(raw: String?): HomeSidePanelLayoutLoad {
        if (raw == null) {
            val defaults = defaultHomeSidePanelLayout()
            val preferences = HomeSidePanelPreferences.preferences
            val legacyCity = runCatching {
                val name = preferences.getString("weather_city", null) ?: return@runCatching null
                val latitude = preferences.getString("weather_lat", null)?.toDoubleOrNull() ?: return@runCatching null
                val longitude = preferences.getString("weather_lon", null)?.toDoubleOrNull() ?: return@runCatching null
                PanelWeatherCity(name, latitude, longitude).takeIf(PanelWeatherCity::isValid)?.let(::convertLegacyCity)
            }.getOrNull()
            return HomeSidePanelLayoutLoad.Stored(if (legacyCity == null) defaults else defaults.copy(
                cards = defaults.cards.map { if (it is WeatherCardConfig) it.copy(city = legacyCity) else it },
            ))
        }
        val decoded = runCatching {
            require(raw.length <= MAX_LAYOUT_CHARS) { "Side-panel layout is too large" }
            val tokener = JSONTokener(raw)
            val root = tokener.nextValue() as JSONObject
            require(tokener.nextClean() == '\u0000') { "Trailing side-panel layout data" }
            require(!root.has("version") || root.get("version") == HOME_SIDE_PANEL_LAYOUT_VERSION) {
                "Unsupported side-panel layout version"
            }
            // Old weather cities carry name/coordinates; original cities carry cityNum.
            runCatching { HomeSidePanelLayoutCodec.decode(raw) }.getOrElse {
                fromLegacy(PanelLayout.decode(raw))
            }
        }
        return decoded.fold(
            onSuccess = { HomeSidePanelLayoutLoad.Stored(it) },
            onFailure = {
                HomeSidePanelLayoutLoad.Fallback(
                    defaultHomeSidePanelLayout(), raw, it.message.orEmpty(),
                )
            },
        )
    }

    /** Only the user's explicit editor save migrates the persisted JSON schema. */
    fun save(layout: HomeSidePanelLayout): Result<Unit> = runCatching {
        val raw = HomeSidePanelLayoutCodec.encode(layout)
        require(raw.length <= MAX_LAYOUT_CHARS) { "Side-panel layout is too large" }
        HomeSidePanelPreferences.layoutRaw = raw
    }

    @Synchronized
    fun saveIfUnchanged(layout: HomeSidePanelLayout, expectedRaw: String?): Result<Unit> = runCatching {
        check(HomeSidePanelPreferences.layoutRaw == expectedRaw) { "Side-panel layout changed in another host" }
        save(layout).getOrThrow()
    }

    internal fun fromLegacy(cards: List<PanelCard>): HomeSidePanelLayout = HomeSidePanelLayout(
        cards = cards.map { card ->
            when (card.type) {
                PanelCardType.DATE_TIME -> DateTimeCardConfig(card.id, card.showLunarCalendar)
                PanelCardType.WALLET -> WalletCardConfig(card.id, card.hideBalanceByDefault)
                PanelCardType.WEATHER -> WeatherCardConfig(card.id, convertLegacyCity(card.city))
                PanelCardType.HITOKOTO -> HitokotoCardConfig(card.id, with(card.settings) {
                    HitokotoSettings(categories, minLength, maxLength, showSource, showAuthor)
                })
                PanelCardType.IMAGE -> ImageCardConfig(
                    card.id, card.imageAssetId, card.imageWidthPx, card.imageHeightPx,
                    card.heightDp, HomeSidePanelImageScaleMode.valueOf(card.scaleMode.name),
                )
                PanelCardType.HORIZONTAL_ACTIONS -> HorizontalActionsCardConfig(card.id,
                    card.actions.map { HomeSidePanelActionConfig(it.id, HomeSidePanelActionKind.valueOf(it.kind.name)) })
                PanelCardType.VERTICAL_ACTIONS -> VerticalActionsCardConfig(card.id,
                    card.actions.map { HomeSidePanelActionConfig(it.id, HomeSidePanelActionKind.valueOf(it.kind.name)) })
            }
        },
    ).also(::validateHomeSidePanelLayout)

    private fun convertLegacyCity(legacy: PanelWeatherCity): WeatherCity = (matchLegacyCity(legacy.name) ?: WeatherCity(
        countryCode = "", province = "", city = legacy.name, district = null, cityNum = "",
    )).copy(latitude = legacy.latitude, longitude = legacy.longitude, displayName = legacy.name)

    /** Ambiguous names need a matching province; never choose the first city-table entry. */
    private fun matchLegacyCity(name: String): WeatherCity? {
        val parts = name.split('·').map(String::trim).filter(String::isNotEmpty)
        val cityName = parts.firstOrNull()?.let(::normalizeRegion) ?: return null
        val candidates = WEATHER_CITIES.filter { city ->
            (city.district == null && normalizeRegion(city.city) == cityName) ||
                city.district?.let { normalizeRegion(it) == cityName } == true ||
                normalizeRegion(city.city + city.district.orEmpty()) == cityName
        }.distinctBy(WeatherCity::cityNum)
        if (candidates.isEmpty()) return null
        val provinceNames = parts.drop(1).map(::normalizeRegion)
        val provinceMatches = candidates.filter { normalizeRegion(it.province) in provinceNames }
        if (provinceNames.isNotEmpty()) return provinceMatches.singleOrNull()
        return candidates.singleOrNull()
    }

    private fun normalizeRegion(value: String): String {
        var normalized = value.trim().lowercase().replace(Regex("\\s+"), "")
        listOf("特别行政区", "维吾尔自治区", "壮族自治区", "回族自治区", "自治区", "省", "市", "区", "县")
            .forEach { normalized = normalized.removeSuffix(it) }
        return normalized
    }

    // Runtime data is deliberately memory-only and never enters configuration backup.
    @Synchronized fun loadWeatherCache(cardId: String) = weatherCaches[cardId]
    @Synchronized fun saveWeatherCache(cardId: String, record: WeatherCardCacheRecord): Result<Unit> =
        runCatching { weatherCaches[cardId] = record }
    @Synchronized fun loadHitokotoCache(cardId: String) = hitokotoCaches[cardId]
    @Synchronized fun saveHitokotoCache(cardId: String, record: HitokotoCardCacheRecord): Result<Unit> =
        runCatching { hitokotoCaches[cardId] = record }
    @Synchronized fun removeCardCaches(cardId: String) {
        weatherCaches.remove(cardId)
        hitokotoCaches.remove(cardId)
    }
}
