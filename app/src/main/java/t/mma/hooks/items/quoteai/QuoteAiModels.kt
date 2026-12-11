package t.mma.hooks.items.quoteai

import android.content.Context
import t.mma.preferences.HchatStorage
import java.io.File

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
    val imageApiKey: String = ""
)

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

    private fun prefs(context: Context) = HchatStorage.preferences(context.applicationContext ?: context, PREFS_NAME)

    @JvmStatic
    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLE, false)

    @JvmStatic
    fun load(context: Context): QuoteAiConfig {
        val p = prefs(context)
        imageKeyword(context)
        // New key presence is the migration marker. Saved blanks are intentional.
        val migrateBaseUrl = !p.contains(KEY_IMAGE_BASE_URL)
        val migrateApiKey = !p.contains(KEY_IMAGE_API_KEY)
        if (migrateBaseUrl || migrateApiKey) {
            val editor = p.edit()
            if (migrateBaseUrl) editor.putString(KEY_IMAGE_BASE_URL, p.getString(KEY_BASE_URL, "").orEmpty())
            if (migrateApiKey) editor.putString(KEY_IMAGE_API_KEY, p.getString(KEY_API_KEY, "").orEmpty())
            if (migrateBaseUrl && migrateApiKey && p.getString(KEY_IMAGE_MODEL, "").isNullOrBlank()) {
                editor.putString(KEY_IMAGE_MODEL, p.getString(KEY_MODEL, "").orEmpty())
            }
            check(editor.commit()) { "AI配置迁移失败" }
        }
        return QuoteAiConfig(
            baseUrl = p.getString(KEY_BASE_URL, "").orEmpty(),
            apiKey = p.getString(KEY_API_KEY, "").orEmpty(),
            protocol = p.getString(KEY_PROTOCOL, "openai_chat").orEmpty().ifBlank { "openai_chat" },
            model = p.getString(KEY_MODEL, "").orEmpty(),
            imageProtocol = p.getString(KEY_IMAGE_PROTOCOL, "openai_images").orEmpty().ifBlank { "openai_images" },
            imageModel = p.getString(KEY_IMAGE_MODEL, "").orEmpty(),
            systemPrompt = p.getString(KEY_SYSTEM_PROMPT, "你是简洁、有帮助的聊天助手。").orEmpty(),
            timeoutSeconds = p.getInt(KEY_TIMEOUT_SECONDS, 120).coerceIn(1, 900),
            imageBaseUrl = p.getString(KEY_IMAGE_BASE_URL, "").orEmpty(),
            imageApiKey = p.getString(KEY_IMAGE_API_KEY, "").orEmpty()
        )
    }

    @JvmStatic
    fun save(context: Context, config: QuoteAiConfig) {
        val saved = prefs(context).edit()
            .putString(KEY_BASE_URL, config.baseUrl.trim())
            .putString(KEY_API_KEY, config.apiKey)
            .putString(KEY_PROTOCOL, config.protocol.trim().ifBlank { "openai_chat" })
            .putString(KEY_MODEL, config.model.trim())
            .putString(KEY_IMAGE_PROTOCOL, config.imageProtocol.trim().ifBlank { "openai_images" })
            .putString(KEY_IMAGE_MODEL, config.imageModel.trim())
            .putString(KEY_IMAGE_BASE_URL, config.imageBaseUrl.trim())
            .putString(KEY_IMAGE_API_KEY, config.imageApiKey)
            .putString(KEY_SYSTEM_PROMPT, config.systemPrompt)
            .putInt(KEY_TIMEOUT_SECONDS, config.timeoutSeconds.coerceIn(1, 900))
            .commit()
        check(saved) { "AI配置保存失败" }
    }
}

/** Only the short, redacted message is exposed to the chat/UI caller. */
class QuoteAiException internal constructor(message: String) : java.io.IOException(message)
