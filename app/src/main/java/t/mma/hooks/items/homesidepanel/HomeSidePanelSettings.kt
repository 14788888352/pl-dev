package t.mma.hooks.items.homesidepanel

import android.content.Context
import android.content.SharedPreferences
import t.mma.preferences.HchatStorage

/** Compatibility preferences retained while the 1970 layout lives in its own schema. */
object HomeSidePanelSettings {
    const val PREFS_NAME = "Hchat_home_side_panel"
    const val KEY_ENABLE = "enable"
    const val KEY_SHOW_PROFILE = "show_profile"
    const val KEY_HIDE_TITLE = "home_side_panel_hide_wechat_title"
    const val KEY_SIGNATURE = "signature"
    const val KEY_SHORTCUTS = "shortcuts"
    const val KEY_SIGNATURE_TIP_SHOWN = "signature_tip_shown"
    const val MAX_SHORTCUTS = 8

    const val DEFAULT_ENABLE = false
    const val DEFAULT_SIGNATURE = "Hchat 快捷面板"

    enum class Shortcut(
        val id: String,
        val title: String,
        val subtitle: String,
        val emoji: String
    ) {
        QR_CODE("qrcode", "二维码", "展示个人二维码", "▦"),
        PAY("pay", "收付款", "付款码 / 收款", "¥"),
        SERVICE("service", "服务", "支付与服务", "◈"),
        FAVORITE("favorite", "收藏", "我的收藏", "★"),
        SCAN("scan", "扫一扫", "扫描二维码", ""),
        CLEAR_UNREAD("clear_unread", "清空未读", "标记全部会话已读", ""),
        SETTINGS("settings", "设置", "微信设置", ""),
        WALLET("wallet", "钱包", "我的钱包", "");

        companion object {
            val defaultOrder = listOf(QR_CODE, PAY, FAVORITE)
            fun fromId(value: String): Shortcut? = entries.firstOrNull { it.id == value.trim() }
        }
    }

    fun preferences(context: Context): SharedPreferences =
        HchatStorage.preferences(context, PREFS_NAME)

    fun enabled(context: Context): Boolean =
        preferences(context).getBoolean(KEY_ENABLE, DEFAULT_ENABLE)

    fun signature(context: Context): String =
        preferences(context).getString(KEY_SIGNATURE, DEFAULT_SIGNATURE)
            ?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_SIGNATURE

    fun shortcuts(context: Context): List<Shortcut> {
        val raw = preferences(context).getString(KEY_SHORTCUTS, null) ?: return Shortcut.defaultOrder
        val parsed = raw.split(',').mapNotNull(Shortcut::fromId).distinct().take(MAX_SHORTCUTS)
        return parsed
    }

    fun saveSignature(context: Context, value: String) {
        preferences(context).edit()
            .putString(KEY_SIGNATURE, value.trim().ifEmpty { DEFAULT_SIGNATURE })
            .putBoolean(KEY_SIGNATURE_TIP_SHOWN, true)
            .apply()
    }

    fun signatureTipShown(context: Context): Boolean =
        preferences(context).getBoolean(KEY_SIGNATURE_TIP_SHOWN, false)

    fun markSignatureTipShown(context: Context) {
        preferences(context).edit().putBoolean(KEY_SIGNATURE_TIP_SHOWN, true).apply()
    }

    fun saveShortcuts(context: Context, values: List<Shortcut>) {
        preferences(context).edit()
            .putString(KEY_SHORTCUTS, values.distinct().take(MAX_SHORTCUTS).joinToString(",") { it.id })
            .apply()
    }
}
