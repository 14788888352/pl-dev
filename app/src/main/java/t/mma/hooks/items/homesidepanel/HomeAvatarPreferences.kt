package t.mma.hooks.items.homesidepanel

import android.content.Context
import android.content.SharedPreferences
import t.mma.hooks.items.antirecall.DynamicRecallGradient
import t.mma.hooks.items.backgroundbeauty.BackgroundBeautySettings
import t.mma.preferences.HchatStorage

/** Shared by the exact-3220 home header and its original negative-one-screen avatar. */
internal data class HomeAvatarAppearance(
    val mode: String,
    val sizeScale: Float,
    val periodMs: Int,
    val color: String,
    val strokeWidth: Float,
    val homeOffsetDp: Float,
) {
    val enabled: Boolean get() = mode != HomeAvatarPreferences.MODE_OFF
}

/** New values live in the existing backed-up home library; reading never migrates or writes. */
internal object HomeAvatarPreferences {
    const val KEY_MODE = "avatar_effect_mode"
    const val KEY_SIZE = "avatar_effect_size"
    const val KEY_PERIOD = "avatar_effect_period_ms"
    const val KEY_HOME_OFFSET = "home_avatar_offset_dp"
    const val MODE_OFF = "off"
    const val MIN_HOME_OFFSET_DP = 0f
    const val MAX_HOME_OFFSET_DP = 96f

    fun legacyPreferences(context: Context): SharedPreferences =
        HchatStorage.preferences(context, BackgroundBeautySettings.PREFS_NAME)

    fun read(context: Context): HomeAvatarAppearance =
        read(HomeSidePanelSettings.preferences(context), legacyPreferences(context))

    fun read(home: SharedPreferences, legacy: SharedPreferences): HomeAvatarAppearance {
        val legacyMode = when {
            legacy.getBoolean(BackgroundBeautySettings.KEY_AVATAR_LIGHTNING, false) -> AvatarEffectOptions.MODE_LIGHTNING
            legacy.getBoolean(BackgroundBeautySettings.KEY_AVATAR_EFFECT, false) -> AvatarEffectOptions.MODE_FLOW
            else -> MODE_OFF
        }
        val mode = if (home.contains(KEY_MODE)) normalizeMode(home.getString(KEY_MODE, MODE_OFF)) else legacyMode
        val size = home.getFloat(KEY_SIZE, AvatarEffectOptions.DEFAULT_SIZE)
        val stroke = legacy.getFloat(BackgroundBeautySettings.KEY_AVATAR_WIDTH, 1.4f)
        return HomeAvatarAppearance(
            mode = mode,
            sizeScale = AvatarEffectOptions.normalizeSize(size.takeIf { it.isFinite() } ?: AvatarEffectOptions.DEFAULT_SIZE),
            periodMs = AvatarEffectOptions.normalizePeriod(home.getInt(
                KEY_PERIOD, legacy.getInt(BackgroundBeautySettings.KEY_AVATAR_SPEED, AvatarEffectOptions.DEFAULT_PERIOD),
            )),
            color = legacy.getString(BackgroundBeautySettings.KEY_AVATAR_COLOR, DynamicRecallGradient.DEFAULT)
                ?.takeIf { it.isNotBlank() } ?: DynamicRecallGradient.DEFAULT,
            strokeWidth = (stroke.takeIf { it.isFinite() } ?: 1.4f).coerceIn(0.5f, 4f),
            homeOffsetDp = normalizeHomeOffset(home.getFloat(KEY_HOME_OFFSET, MIN_HOME_OFFSET_DP)),
        )
    }

    fun isPreferenceKey(key: String?): Boolean = key == null || key == KEY_HOME_OFFSET || key.startsWith("avatar_effect_")

    fun setMode(context: Context, mode: String) {
        val value = normalizeMode(mode)
        HomeSidePanelSettings.preferences(context).edit().putString(KEY_MODE, value).apply()
        legacyPreferences(context).edit()
            .putBoolean(BackgroundBeautySettings.KEY_AVATAR_EFFECT, value == AvatarEffectOptions.MODE_FLOW)
            .putBoolean(BackgroundBeautySettings.KEY_AVATAR_LIGHTNING, value == AvatarEffectOptions.MODE_LIGHTNING)
            .apply()
    }

    fun setSizeScale(context: Context, value: Float) {
        HomeSidePanelSettings.preferences(context).edit().putFloat(
            KEY_SIZE, AvatarEffectOptions.normalizeSize(value.takeIf { it.isFinite() } ?: AvatarEffectOptions.DEFAULT_SIZE),
        ).apply()
    }

    fun setPeriodMs(context: Context, value: Int) {
        val period = AvatarEffectOptions.normalizePeriod(value)
        HomeSidePanelSettings.preferences(context).edit().putInt(KEY_PERIOD, period).apply()
        legacyPreferences(context).edit().putInt(BackgroundBeautySettings.KEY_AVATAR_SPEED, period).apply()
    }

    fun setHomeOffsetDp(context: Context, value: Float) {
        HomeSidePanelSettings.preferences(context).edit().putFloat(KEY_HOME_OFFSET, normalizeHomeOffset(value)).apply()
    }

    private fun normalizeMode(mode: String?): String = when (mode) {
        AvatarEffectOptions.MODE_FLOW, AvatarEffectOptions.MODE_LIGHTNING,
        AvatarEffectOptions.MODE_BREATHING, AvatarEffectOptions.MODE_TWIN_ORBIT -> mode
        else -> MODE_OFF
    }

    private fun normalizeHomeOffset(value: Float): Float =
        (value.takeIf { it.isFinite() } ?: MIN_HOME_OFFSET_DP).coerceIn(MIN_HOME_OFFSET_DP, MAX_HOME_OFFSET_DP)
}
