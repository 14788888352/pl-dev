package t.mma.hooks.items.chatinputmenu

import android.content.SharedPreferences

internal fun checkAppearanceSettings(prefs: SharedPreferences) {
    val defaults = ChatInputMenuSettings.appearance(prefs)
    check(defaults.transparency == 10 && defaults.background.isEmpty() && defaults.capsule.isEmpty())
    check(defaults.colors(false).background ushr 24 == 230)
    check(defaults.colors(true).background and 0xffffff == 0x27302a)
    check(defaults.colors(false).background and 0xffffff == 0xeef6ef)
    for (value in listOf(-1, 0, 10, 50, 100, 101, Int.MAX_VALUE, Int.MIN_VALUE)) {
        prefs[ChatInputMenuSettings.KEY_BUBBLE_TRANSPARENCY] = value
        val appearance = ChatInputMenuSettings.appearance(prefs)
        check(appearance.transparency == value.coerceIn(0, 100))
        val expected = (255 * (100 - value.coerceIn(0, 100)) + 50) / 100
        for (dark in listOf(false, true)) {
            val colors = appearance.colors(dark)
            check(colors.background ushr 24 == expected && colors.capsule ushr 24 == expected)
            check(colors.foreground ushr 24 == 255)
        }
    }
    for (value in listOf("wrong type", true, 1.2f)) {
        prefs[ChatInputMenuSettings.KEY_BUBBLE_TRANSPARENCY] = value
        check(ChatInputMenuSettings.appearance(prefs).transparency == 10)
    }
    for ((input, expected) in listOf("#aabbcc" to "#AABBCC", " #12aabbcc " to "#AABBCC",
        "#00123456" to "#123456", "#fff" to "", "112233" to "", "#xyzxyz" to "",
        "#ff0000,#00ff00" to "", "#1234567" to "", "" to "")) {
        check(ChatInputMenuSettings.normalizeColor(input) == expected)
        prefs[ChatInputMenuSettings.KEY_BUBBLE_BACKGROUND] = input
        check(ChatInputMenuSettings.appearance(prefs).background == expected)
    }
    prefs[ChatInputMenuSettings.KEY_BUBBLE_TRANSPARENCY] = 32
    prefs[ChatInputMenuSettings.KEY_BUBBLE_BACKGROUND] = "#FF123456"
    prefs[ChatInputMenuSettings.KEY_BUBBLE_CAPSULE] = "#00abCDef"
    prefs[ChatInputMenuSettings.KEY_BUBBLE_FOREGROUND] = "#00112233"
    val configured = ChatInputMenuSettings.appearance(prefs)
    val colors = configured.colors(false)
    check(colors.background and 0xffffff == 0x123456 && colors.background ushr 24 == 173)
    check(colors.capsule and 0xffffff == 0xabcdef && colors.capsule ushr 24 == 173)
    check(colors.foreground == 0xff112233.toInt() && configured.colors(true) == colors)
    val restored = SharedPreferences().apply { putAll(HashMap(prefs)) }
    check(ChatInputMenuSettings.appearance(restored) == configured)
    for (key in listOf(ChatInputMenuSettings.KEY_BUBBLE_BACKGROUND, ChatInputMenuSettings.KEY_BUBBLE_CAPSULE,
        ChatInputMenuSettings.KEY_BUBBLE_FOREGROUND)) {
        prefs[key] = false
    }
    check(ChatInputMenuSettings.appearance(prefs).copy(transparency = 10) == defaults)
    prefs.clear()
    println("PASS bubble appearance: 10% transparency default; opacity boundaries; typed preference recovery; RGB/ARGB normalization; day/night; snapshot restore; opaque text")
}
