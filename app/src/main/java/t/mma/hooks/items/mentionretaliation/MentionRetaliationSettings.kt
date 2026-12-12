package t.mma.hooks.items.mentionretaliation

import android.content.Context
import t.mma.preferences.HchatStorage

internal object MentionRetaliationSettings {
    const val PREFS = "Hchat_mention_retaliation_config"
    const val ENABLE = "enable"
    const val REPLY_TEXT = "reply_text"
    const val DEFAULT_REPLY_TEXT = "收到，请直接说事。"
    const val AI_ENABLE = "ai_enable"
    const val AI_BASE_URL = "ai_base_url"
    const val AI_API_KEY = "ai_api_key"
    const val AI_MODEL = "ai_model"
    const val AI_PROMPT = "ai_prompt"
    const val DEFAULT_AI_PROMPT = "根据对方的消息生成一句简短、直接的中文回复，只输出回复正文。"
    const val HIDDEN_AT = "hidden_at"
    const val EXCLUDED_GROUPS = "excluded_groups"
    const val EXCLUDED_FRIENDS = "excluded_friends"

    fun load(context: Context): MentionRetaliationConfig {
        val prefs = HchatStorage.preferences(context, PREFS)
        // One map read avoids mixing fields from separate concurrent editor commits.
        val all = prefs.all
        fun text(key: String, default: String = "") = all[key] as? String ?: default
        fun ids(key: String) = (all[key] as? Set<*>)?.filterIsInstance<String>()?.toSet().orEmpty()
        return MentionRetaliationConfig(
            enabled = all[ENABLE] == true,
            replyText = text(REPLY_TEXT, DEFAULT_REPLY_TEXT),
            aiEnabled = all[AI_ENABLE] == true,
            aiBaseUrl = text(AI_BASE_URL).trim(),
            aiApiKey = text(AI_API_KEY).trim(),
            aiModel = text(AI_MODEL).trim(),
            aiPrompt = text(AI_PROMPT, DEFAULT_AI_PROMPT),
            hiddenAt = all[HIDDEN_AT] == true,
            excludedGroups = ids(EXCLUDED_GROUPS),
            excludedFriends = ids(EXCLUDED_FRIENDS)
        )
    }
}
