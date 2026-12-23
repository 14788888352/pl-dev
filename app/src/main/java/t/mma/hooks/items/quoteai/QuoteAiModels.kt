package t.mma.hooks.items.quoteai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import t.mma.preferences.HchatStorage
import java.io.File
import java.util.UUID

/** User-editable configuration for the quote assistant. */
data class QuoteAiConfig(
    val baseUrl: String = "",
    val apiKey: String = "",
    val protocol: String = "openai_chat",
    val model: String = "",
    val imageProtocol: String = "openai_images",
    val imageModel: String = "",
    val systemPrompt: String = "你是简洁、有帮助的聊天助手。",
    val timeoutSeconds: Int = 120,
    val imageBaseUrl: String = "",
    val imageApiKey: String = "",
    val imageRemoveWatermark: Boolean = false
)

/** A preset contains connection/request settings only; switches and trigger words stay global. */
data class QuoteAiPreset(val id: String, val name: String, val config: QuoteAiConfig)

data class QuoteAiPresetState(val presets: List<QuoteAiPreset>, val activeId: String?)

data class QuoteAiInput(
    val question: String,
    val quotedText: String,
    val imageFile: File? = null,
    val editImage: Boolean = false,
    val generateImage: Boolean = false,
    val emojiSource: Boolean = false
)

data class QuoteAiResult(
    val text: String = "",
    val images: List<File> = emptyList()
)

/** Resolve legacy Images selections only for the official Ark data-plane hosts. */
object QuoteAiProtocols {
    const val ARK_IMAGES = "ark_images"

    @JvmStatic
    fun isOfficialArkHost(host: String): Boolean = host.lowercase() in setOf(
        "ark.cn-beijing.volces.com", "ark.ap-southeast.bytepluses.com"
    )

    @JvmStatic
    fun imageProtocol(protocol: String, baseUrl: String): String {
        if (protocol != "openai_images") return protocol
        val host = runCatching { java.net.URI(baseUrl.trim()).host }.getOrNull().orEmpty()
        return if (isOfficialArkHost(host)) ARK_IMAGES else protocol
    }
}

/**
 * Persistent quote-AI settings.
 *
 * This deliberately uses HchatStorage rather than Context.getSharedPreferences so the
 * existing Hchat backup/export mechanism discovers the settings automatically.
 */
object QuoteAiSettings {
    const val PREFS_NAME = "Hchat_quote_ai_config"
    const val KEY_ENABLE = "enabled"
    const val KEY_LONG_PRESS = "quote_ai_long_press"
    const val KEY_XIAOWEI_TAKEOVER = "xiaowei_takeover"
    const val KEY_XIAOWEI_KEYWORD = "xiaowei_keyword"
    const val DEFAULT_XIAOWEI_KEYWORD = "#小微"
    const val KEY_KEYWORD = "keyword"
    const val DEFAULT_KEYWORD = "#豆包"
    const val KEY_IMAGE_KEYWORD = "image_keyword"
    const val DEFAULT_IMAGE_KEYWORD = "#豆饱"

    @JvmStatic
    @Synchronized
    fun imageKeyword(context: Context): String {
        val p = prefs(context)
        if (!p.contains(KEY_IMAGE_KEYWORD)) {
            // Preserve the old custom chat token, even if it already used the new image default.
            val chat = keyword(context)
            var candidate = DEFAULT_IMAGE_KEYWORD
            var suffix = 0
            while (overlaps(chat, candidate) || overlaps(candidate, chat)) {
                suffix++
                candidate = DEFAULT_IMAGE_KEYWORD + "图片" + if (suffix == 1) "" else suffix.toString()
            }
            check(p.edit().putString(KEY_IMAGE_KEYWORD, candidate).commit()) { "图片关键词初始化失败" }
        }
        return p.getString(KEY_IMAGE_KEYWORD, DEFAULT_IMAGE_KEYWORD).orEmpty().trim().ifBlank { DEFAULT_IMAGE_KEYWORD }
    }

    private fun overlaps(first: String, second: String): Boolean {
        if (first.isEmpty() || !second.startsWith(first)) return false
        val suffix = second.substring(first.length)
        return suffix.isEmpty() || suffix.first() in "：:，,"
    }

    @JvmStatic
    fun keywordsValidationError(chatKeyword: String, imageKeyword: String): String? {
        val chat = chatKeyword.trim()
        val image = imageKeyword.trim()
        if (chat.isBlank() || chat.any(Char::isWhitespace)) return "聊天关键词请填写为连续文字"
        if (image.isBlank() || image.any(Char::isWhitespace)) return "图片关键词请填写为连续文字"
        return if (overlaps(chat, image) || overlaps(image, chat)) "聊天和图片关键词需要不同，且不能产生歧义" else null
    }

    @JvmStatic
    fun saveKeywords(context: Context, chatKeyword: String, imageKeyword: String) {
        require(keywordsValidationError(chatKeyword, imageKeyword) == null) { keywordsValidationError(chatKeyword, imageKeyword).orEmpty() }
        check(prefs(context).edit().putString(KEY_KEYWORD, chatKeyword.trim())
            .putString(KEY_IMAGE_KEYWORD, imageKeyword.trim()).commit()) { "触发关键词保存失败" }
    }

    @JvmStatic
    fun keyword(context: Context): String = prefs(context).getString(KEY_KEYWORD, DEFAULT_KEYWORD)
        .orEmpty().trim().ifBlank { DEFAULT_KEYWORD }
    private const val KEY_BASE_URL = "base_url"
    private const val KEY_API_KEY = "api_key"
    private const val KEY_PROTOCOL = "protocol"
    private const val KEY_MODEL = "model"
    private const val KEY_IMAGE_PROTOCOL = "image_protocol"
    private const val KEY_IMAGE_MODEL = "image_model"
    private const val KEY_IMAGE_BASE_URL = "image_base_url"
    private const val KEY_IMAGE_API_KEY = "image_api_key"
    private const val KEY_SYSTEM_PROMPT = "system_prompt"
    private const val KEY_TIMEOUT_SECONDS = "timeout_seconds"
    const val KEY_IMAGE_REMOVE_WATERMARK = "image_remove_watermark"
    const val KEY_PRESETS = "presets_json"
    const val MAX_PRESETS = 5
    private const val PRESET_SCHEMA_VERSION = 1

    private fun prefs(context: Context) = HchatStorage.preferences(context.applicationContext ?: context, PREFS_NAME)

    @JvmStatic
    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLE, false)

    /** Stored independently of the master switch and model presets; runtime checks both switches. */
    @JvmStatic
    fun longPressEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_LONG_PRESS, false)

    @JvmStatic
    @Synchronized
    fun setLongPressEnabled(context: Context, enabled: Boolean) {
        transaction(context, mapOf(KEY_LONG_PRESS to enabled))
    }

    /** Independent global mode: switching it never loads, migrates or validates a model preset. */
    @JvmStatic
    fun isXiaoweiTakeover(context: Context): Boolean = prefs(context).getBoolean(KEY_XIAOWEI_TAKEOVER, false)

    @JvmStatic
    @Synchronized
    fun setXiaoweiTakeover(context: Context, enabled: Boolean) {
        transaction(context, mapOf(KEY_XIAOWEI_TAKEOVER to enabled))
    }

    /** A native-only trigger, independent of model presets and their migration. */
    @JvmStatic
    fun xiaoweiKeyword(context: Context): String = prefs(context)
        .getString(KEY_XIAOWEI_KEYWORD, DEFAULT_XIAOWEI_KEYWORD).orEmpty().trim()
        .ifBlank { DEFAULT_XIAOWEI_KEYWORD }

    @JvmStatic
    fun xiaoweiKeywordValidationError(value: String): String? = when {
        value.trim().isBlank() || value.trim().any(Char::isWhitespace) -> "小微指令请填写为连续文字"
        value.trim().length > 40 -> "小微指令最多40个字符"
        else -> null
    }

    @JvmStatic
    @Synchronized
    fun saveXiaoweiKeyword(context: Context, value: String) {
        require(xiaoweiKeywordValidationError(value) == null) { xiaoweiKeywordValidationError(value).orEmpty() }
        transaction(context, mapOf(KEY_XIAOWEI_KEYWORD to value.trim()))
    }

    @JvmStatic
    @Synchronized
    fun load(context: Context): QuoteAiConfig {
        val p = prefs(context)
        imageKeyword(context)
        val config = readConfig(context)
        // Saved blanks are intentional. A presets marker also rules out legacy fallback.
        if (!p.contains(KEY_PRESETS)) {
            val migration = linkedMapOf<String, Any?>()
            if (!p.contains(KEY_IMAGE_BASE_URL)) migration[KEY_IMAGE_BASE_URL] = config.imageBaseUrl
            if (!p.contains(KEY_IMAGE_API_KEY)) migration[KEY_IMAGE_API_KEY] = config.imageApiKey
            if (!p.contains(KEY_IMAGE_BASE_URL) && !p.contains(KEY_IMAGE_API_KEY) &&
                p.getString(KEY_IMAGE_MODEL, "").isNullOrBlank()) migration[KEY_IMAGE_MODEL] = config.imageModel
            if (migration.isNotEmpty()) transaction(context, migration)
        }
        return config
    }

    /** Legacy flat save updates the selected preset, or an unsaved draft when none is selected. */
    @JvmStatic
    @Synchronized
    fun save(context: Context, config: QuoteAiConfig) {
        val normalized = normalize(config)
        // Old callers keep a flat-only store until the presets UI is first opened.
        if (!prefs(context).contains(KEY_PRESETS)) {
            transaction(context, configValues(normalized))
            return
        }
        val current = readPresetState(context)
        val next = current.copy(presets = current.presets.map {
            if (it.id == current.activeId) it.copy(config = normalized) else it
        })
        commitState(context, next, normalized)
    }

    /** The JSON's presence is the one-time migration marker, including an explicit empty table. */
    @JvmStatic
    @Synchronized
    fun loadPresets(context: Context): QuoteAiPresetState {
        val state = readPresetState(context)
        return if (!prefs(context).contains(KEY_PRESETS)) {
            // Migration and flat normalization become visible together, just like a selection.
            commitState(context, state, state.presets.firstOrNull()?.config)
        } else state
    }

    /** Saving creates/edits and activates one complete preset; a sixth never replaces another. */
    @JvmStatic
    @Synchronized
    fun savePreset(context: Context, id: String?, name: String, config: QuoteAiConfig): QuoteAiPresetState {
        val label = name.trim()
        require(label.isNotEmpty()) { "请填写方案名称" }
        val state = readPresetState(context)
        val normalized = normalize(config)
        val selectedId: String
        val nextPresets: List<QuoteAiPreset>
        if (id == null) {
            require(state.presets.size < MAX_PRESETS) { "最多保存5套方案，请先删除一套" }
            selectedId = UUID.randomUUID().toString()
            nextPresets = state.presets + QuoteAiPreset(selectedId, label, normalized)
        } else {
            require(state.presets.any { it.id == id }) { "方案已不存在，请刷新后重试" }
            selectedId = id
            nextPresets = state.presets.map { if (it.id == id) QuoteAiPreset(id, label, normalized) else it }
        }
        return commitState(context, QuoteAiPresetState(nextPresets, selectedId), normalized)
    }

    @JvmStatic
    @Synchronized
    fun selectPreset(context: Context, id: String): QuoteAiPresetState {
        val state = readPresetState(context)
        val selected = state.presets.firstOrNull { it.id == id }
        require(selected != null) { "方案已不存在，请刷新后重试" }
        return commitState(context, state.copy(activeId = id), selected.config)
    }

    @JvmStatic
    @Synchronized
    fun deletePreset(context: Context, id: String): QuoteAiPresetState {
        val state = readPresetState(context)
        val index = state.presets.indexOfFirst { it.id == id }
        require(index >= 0) { "方案已不存在，请刷新后重试" }
        val remaining = state.presets.filter { it.id != id }
        if (state.activeId != id) {
            return commitState(context, state.copy(presets = remaining), null)
        }
        val selected = remaining.getOrNull(index) ?: remaining.firstOrNull()
        return commitState(context, QuoteAiPresetState(remaining, selected?.id), selected?.config ?: QuoteAiConfig())
    }

    private fun normalize(config: QuoteAiConfig) = config.copy(
        baseUrl = config.baseUrl.trim(), protocol = config.protocol.trim().ifBlank { "openai_chat" },
        model = config.model.trim(), imageProtocol = config.imageProtocol.trim().ifBlank { "openai_images" },
        imageModel = config.imageModel.trim(), imageBaseUrl = config.imageBaseUrl.trim(),
        timeoutSeconds = config.timeoutSeconds.coerceIn(1, 900)
    )

    /** A pure read so validating a preset transaction never performs an earlier partial migration. */
    private fun readConfig(context: Context): QuoteAiConfig {
        val p = prefs(context)
        val legacy = !p.contains(KEY_PRESETS)
        val migrateBase = legacy && !p.contains(KEY_IMAGE_BASE_URL)
        val migrateKey = legacy && !p.contains(KEY_IMAGE_API_KEY)
        val base = p.getString(KEY_BASE_URL, "").orEmpty()
        val key = p.getString(KEY_API_KEY, "").orEmpty()
        val model = p.getString(KEY_MODEL, "").orEmpty()
        val imageModel = p.getString(KEY_IMAGE_MODEL, "").orEmpty()
        return QuoteAiConfig(
            baseUrl = base, apiKey = key,
            protocol = p.getString(KEY_PROTOCOL, "openai_chat").orEmpty().ifBlank { "openai_chat" },
            model = model,
            imageProtocol = p.getString(KEY_IMAGE_PROTOCOL, "openai_images").orEmpty().ifBlank { "openai_images" },
            imageModel = if (migrateBase && migrateKey && imageModel.isBlank()) model else imageModel,
            systemPrompt = p.getString(KEY_SYSTEM_PROMPT, QuoteAiConfig().systemPrompt).orEmpty(),
            timeoutSeconds = p.getInt(KEY_TIMEOUT_SECONDS, 120).coerceIn(1, 900),
            imageBaseUrl = if (migrateBase) base else p.getString(KEY_IMAGE_BASE_URL, "").orEmpty(),
            imageApiKey = if (migrateKey) key else p.getString(KEY_IMAGE_API_KEY, "").orEmpty(),
            imageRemoveWatermark = p.getBoolean(KEY_IMAGE_REMOVE_WATERMARK, false)
        )
    }

    private fun configValues(config: QuoteAiConfig): Map<String, Any?> = linkedMapOf(
        KEY_BASE_URL to config.baseUrl, KEY_API_KEY to config.apiKey, KEY_PROTOCOL to config.protocol,
        KEY_MODEL to config.model, KEY_IMAGE_PROTOCOL to config.imageProtocol, KEY_IMAGE_MODEL to config.imageModel,
        KEY_IMAGE_BASE_URL to config.imageBaseUrl, KEY_IMAGE_API_KEY to config.imageApiKey,
        KEY_SYSTEM_PROMPT to config.systemPrompt, KEY_TIMEOUT_SECONDS to config.timeoutSeconds,
        KEY_IMAGE_REMOVE_WATERMARK to config.imageRemoveWatermark
    )

    private fun readPresetState(context: Context): QuoteAiPresetState {
        val p = prefs(context)
        if (p.contains(KEY_PRESETS)) {
            try {
                return decodeState(requireNotNull(p.getString(KEY_PRESETS, null)))
            } catch (error: Exception) {
                // Never replace malformed/unsupported user data with an empty table.
                throw IllegalStateException("AI方案数据损坏或版本不受支持，原配置已保留", error)
            }
        }
        val old = normalize(readConfig(context))
        val hasConnection = listOf(old.baseUrl, old.apiKey, old.model, old.imageBaseUrl,
            old.imageApiKey, old.imageModel).any { it.isNotBlank() }
        val preset = if (hasConnection) QuoteAiPreset(UUID.randomUUID().toString(), "默认方案", old) else null
        return QuoteAiPresetState(listOfNotNull(preset), preset?.id)
    }

    private fun commitState(context: Context, state: QuoteAiPresetState, activeConfig: QuoteAiConfig?): QuoteAiPresetState {
        val changes = linkedMapOf<String, Any?>(KEY_PRESETS to encodeState(state))
        if (activeConfig != null) changes.putAll(configValues(activeConfig))
        else if (!prefs(context).contains(KEY_PRESETS)) {
            // Materialize legacy image fallback in the SAME transaction as its migration marker.
            val p = prefs(context)
            val old = readConfig(context)
            if (!p.contains(KEY_IMAGE_BASE_URL)) changes[KEY_IMAGE_BASE_URL] = old.imageBaseUrl
            if (!p.contains(KEY_IMAGE_API_KEY)) changes[KEY_IMAGE_API_KEY] = old.imageApiKey
            if (!p.contains(KEY_IMAGE_BASE_URL) && !p.contains(KEY_IMAGE_API_KEY) &&
                p.getString(KEY_IMAGE_MODEL, "").isNullOrBlank()) changes[KEY_IMAGE_MODEL] = old.imageModel
        }
        transaction(context, changes)
        return decodeState(prefs(context).getString(KEY_PRESETS, null)!!)
    }

    /** One editor, synchronous commit + exact readback; failed in-memory commits are rolled back. */
    private fun transaction(context: Context, changes: Map<String, Any?>) {
        val p = prefs(context)
        fun readValue(key: String): Any? = if (!p.contains(key)) null else when (key) {
            KEY_TIMEOUT_SECONDS -> p.getInt(key, 120)
            KEY_IMAGE_REMOVE_WATERMARK, KEY_LONG_PRESS, KEY_XIAOWEI_TAKEOVER -> p.getBoolean(key, false)
            else -> p.getString(key, null)
        }
        fun writeValues(values: Map<String, Any?>): Boolean {
            val editor = p.edit()
            values.forEach { (key, value) ->
                when (value) {
                    is Int -> editor.putInt(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    else -> editor.putString(key, value as String?)
                }
            }
            return editor.commit()
        }
        val before = changes.keys.associateWith(::readValue)
        try {
            check(writeValues(changes)) { "AI配置保存失败" }
            check(changes.all { (key, value) -> readValue(key) == value }) { "AI配置保存回读失败" }
        } catch (error: Exception) {
            if (before.any { (key, value) -> readValue(key) != value }) {
                val restored = runCatching { writeValues(before) && before.all { (key, value) -> readValue(key) == value } }
                if (restored.getOrDefault(false) != true) {
                    throw IllegalStateException("AI配置保存失败且恢复失败，请重新载入配置", error)
                }
            }
            throw IllegalStateException("AI配置保存失败，原配置已保留", error)
        }
    }

    private fun encodeState(state: QuoteAiPresetState): String {
        val entries = JSONArray()
        state.presets.forEach { preset ->
            val config = preset.config
            val fields = JSONObject()
            // JSON config names match Kotlin fields, independently of legacy flat preference names.
            fields.put("baseUrl", config.baseUrl).put("apiKey", config.apiKey).put("protocol", config.protocol)
                .put("model", config.model).put("imageProtocol", config.imageProtocol).put("imageModel", config.imageModel)
                .put("imageBaseUrl", config.imageBaseUrl).put("imageApiKey", config.imageApiKey)
                .put("systemPrompt", config.systemPrompt).put("timeoutSeconds", config.timeoutSeconds)
                .put("imageRemoveWatermark", config.imageRemoveWatermark)
            entries.put(JSONObject().put("id", preset.id).put("name", preset.name).put("config", fields))
        }
        return JSONObject().put("schemaVersion", PRESET_SCHEMA_VERSION).put("presets", entries)
            .put("activeId", state.activeId ?: JSONObject.NULL).toString()
    }

    private fun decodeState(raw: String): QuoteAiPresetState {
        val tokens = JSONTokener(raw)
        val root = tokens.nextValue() as? JSONObject ?: error("Invalid preset root")
        require(tokens.nextClean() == '\u0000') { "Trailing preset data" }
        fun string(objectValue: JSONObject, key: String, fallback: String): String {
            if (!objectValue.has(key)) return fallback
            return objectValue.get(key) as? String ?: error("Invalid preset string: $key")
        }
        val version = if (root.has("schemaVersion")) root.get("schemaVersion") else PRESET_SCHEMA_VERSION
        require(version is Int && version == PRESET_SCHEMA_VERSION) { "Unsupported preset version" }
        val entries = root.getJSONArray("presets")
        require(entries.length() <= MAX_PRESETS) { "Too many presets" }
        val presets = (0 until entries.length()).map { index ->
            val entry = entries.getJSONObject(index)
            val id = string(entry, "id", "")
            val name = string(entry, "name", "")
            require(id.isNotBlank() && name.isNotBlank()) { "Invalid preset identity" }
            val fields = entry.getJSONObject("config")
            val defaults = QuoteAiConfig()
            val base = string(fields, "baseUrl", defaults.baseUrl)
            val key = string(fields, "apiKey", defaults.apiKey)
            val model = string(fields, "model", defaults.model)
            val legacyImage = !fields.has("imageBaseUrl") && !fields.has("imageApiKey")
            val timeout = if (fields.has("timeoutSeconds")) fields.get("timeoutSeconds") else defaults.timeoutSeconds
            require(timeout is Int) { "Invalid preset timeout" }
            val watermark = if (fields.has("imageRemoveWatermark")) fields.get("imageRemoveWatermark") else false
            require(watermark is Boolean) { "Invalid preset watermark" }
            QuoteAiPreset(id, name, normalize(QuoteAiConfig(
                baseUrl = base, apiKey = key, protocol = string(fields, "protocol", defaults.protocol), model = model,
                imageProtocol = string(fields, "imageProtocol", defaults.imageProtocol),
                imageModel = string(fields, "imageModel", if (legacyImage) model else defaults.imageModel),
                systemPrompt = string(fields, "systemPrompt", defaults.systemPrompt), timeoutSeconds = timeout,
                imageBaseUrl = string(fields, "imageBaseUrl", base), imageApiKey = string(fields, "imageApiKey", key),
                imageRemoveWatermark = watermark
            )))
        }
        require(presets.map { it.id }.distinct().size == presets.size) { "Duplicate preset identity" }
        val active = if (!root.has("activeId")) presets.firstOrNull()?.id else if (root.isNull("activeId")) null
            else string(root, "activeId", "")
        require(active == null || presets.any { it.id == active }) { "Missing active preset" }
        return QuoteAiPresetState(presets, active)
    }
}

/** Only the short, redacted message is exposed to the chat/UI caller. */
class QuoteAiException internal constructor(message: String) : java.io.IOException(message)
