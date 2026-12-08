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
    val timeoutSeconds: Int = 120
)

data class QuoteAiInput(
    val question: String,
    val quotedText: String,
    val imageFile: File? = null,
    val editImage: Boolean = false
)

data class QuoteAiResult(
    val text: String = "",
    val images: List<File> = emptyList()
)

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

    @JvmStatic
    fun keyword(context: Context): String = prefs(context).getString(KEY_KEYWORD, DEFAULT_KEYWORD)
        .orEmpty().trim().ifBlank { DEFAULT_KEYWORD }
    private const val KEY_BASE_URL = "base_url"
    private const val KEY_API_KEY = "api_key"
    private const val KEY_PROTOCOL = "protocol"
    private const val KEY_MODEL = "model"
    private const val KEY_IMAGE_PROTOCOL = "image_protocol"
    private const val KEY_IMAGE_MODEL = "image_model"
    private const val KEY_SYSTEM_PROMPT = "system_prompt"
    private const val KEY_TIMEOUT_SECONDS = "timeout_seconds"

    private fun prefs(context: Context) = HchatStorage.preferences(context.applicationContext ?: context, PREFS_NAME)

    @JvmStatic
    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLE, false)

    @JvmStatic
    fun load(context: Context): QuoteAiConfig {
        val p = prefs(context)
        return QuoteAiConfig(
            baseUrl = p.getString(KEY_BASE_URL, "").orEmpty(),
            apiKey = p.getString(KEY_API_KEY, "").orEmpty(),
            protocol = p.getString(KEY_PROTOCOL, "openai_chat").orEmpty().ifBlank { "openai_chat" },
            model = p.getString(KEY_MODEL, "").orEmpty(),
            imageProtocol = p.getString(KEY_IMAGE_PROTOCOL, "openai_images").orEmpty().ifBlank { "openai_images" },
            imageModel = p.getString(KEY_IMAGE_MODEL, "").orEmpty(),
            systemPrompt = p.getString(KEY_SYSTEM_PROMPT, "你是简洁、有帮助的聊天助手。").orEmpty(),
            timeoutSeconds = p.getInt(KEY_TIMEOUT_SECONDS, 120).coerceIn(1, 900)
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
            .putString(KEY_SYSTEM_PROMPT, config.systemPrompt)
            .putInt(KEY_TIMEOUT_SECONDS, config.timeoutSeconds.coerceIn(1, 900))
            .commit()
        check(saved) { "AI配置保存失败" }
    }
}

/** Only the short, redacted message is exposed to the chat/UI caller. */
class QuoteAiException internal constructor(message: String) : java.io.IOException(message)
