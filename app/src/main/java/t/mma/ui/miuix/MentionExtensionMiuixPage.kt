package t.mma.ui.miuix

import android.content.Context
import android.content.SharedPreferences
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import t.mma.hooks.items.mentionhighlight.MentionHighlightSettings
import t.mma.hooks.items.mentionall.MentionAllSettings
import t.mma.hooks.items.mentionall.MentionAllCommand
import t.mma.hooks.items.mentionextension.AvatarMentionSettings
import t.mma.hooks.items.hiddenat.HiddenAtSettings
import t.mma.preferences.HchatStorage
import t.mma.ui.FeatureSettingsProvider
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

@Composable
internal fun MentionExtensionMiuixPage(
    context: Context,
    provider: FeatureSettingsProvider,
    onBack: () -> Unit
) {
    val sp = remember { HchatStorage.preferences(context, MentionHighlightSettings.PREFS_NAME) }
    var colorSpec by remember {
        mutableStateOf(
            sp.getString(MentionHighlightSettings.KEY_COLOR, MentionHighlightSettings.DEFAULT_COLOR)
                ?: MentionHighlightSettings.DEFAULT_COLOR
        )
    }
    var capsuleColorSpec by remember {
        mutableStateOf(
            MentionHighlightSettings.cleanCapsuleColor(
                sp.getString(
                    MentionHighlightSettings.KEY_CAPSULE_COLOR,
                    MentionHighlightSettings.DEFAULT_CAPSULE_COLOR
                )
            ).ifEmpty { MentionHighlightSettings.DEFAULT_CAPSULE_COLOR }
        )
    }
    var capsuleOpacity by remember {
        mutableStateOf(MentionHighlightSettings.capsuleOpacityPercent(capsuleColorSpec))
    }
    val allPrefs = remember { MentionAllSettings.preferences(context) }
    var mentionAll by remember { mutableStateOf(allPrefs.getBoolean(MentionAllSettings.ENABLE, false)) }
    var allCommand by remember { mutableStateOf(allPrefs.getString(
        MentionAllSettings.COMMAND, MentionAllSettings.DEFAULT_COMMAND
    ) ?: MentionAllSettings.DEFAULT_COMMAND) }
    val hiddenPrefs = remember(context) { HiddenAtSettings.preferences(context) }
    val emojiPrefs = remember { t.mma.hooks.items.emojiat.EmojiAtSettings.preferences(context) }
    var hidden by remember(hiddenPrefs) { mutableStateOf(HiddenAtSettings.mode(hiddenPrefs) == 57) }
    var textHidden by remember(hiddenPrefs) { mutableStateOf(HiddenAtSettings.textEnabled(hiddenPrefs)) }
    fun refreshHiddenModes() {
        val mode = HiddenAtSettings.mode(hiddenPrefs)
        hidden = mode == 57
        textHidden = mode == 1
    }
    DisposableEffect(hiddenPrefs) {
        var disposed = false
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (!disposed && (key == null || key == HiddenAtSettings.ENABLE || key == HiddenAtSettings.TEXT_ENABLE)) {
                refreshHiddenModes()
            }
        }
        hiddenPrefs.registerOnSharedPreferenceChangeListener(listener)
        refreshHiddenModes()
        onDispose {
            disposed = true
            hiddenPrefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }
    var emoji by remember { mutableStateOf(emojiPrefs.getBoolean(t.mma.hooks.items.emojiat.EmojiAtSettings.ENABLE, false)) }
    var highlight by remember { mutableStateOf(sp.getBoolean(MentionHighlightSettings.KEY_ENABLE, false)) }
    val noticePrefs = remember { HchatStorage.preferences(context, t.mma.hooks.items.mentionextension.MentionNoticeSettings.PREFS) }
    var notice by remember { mutableStateOf(t.mma.hooks.items.mentionextension.MentionNoticeSettings.enabled(context)) }
    var noticeColor by remember { mutableStateOf(noticePrefs.getString(
        t.mma.hooks.items.mentionextension.MentionNoticeSettings.COLOR,
        t.mma.hooks.items.mentionextension.MentionNoticeSettings.DEFAULT_COLOR
    ).orEmpty()) }
    val avatarPrefs = remember { AvatarMentionSettings.preferences(context) }
    var avatarEnabled by remember { mutableStateOf(avatarPrefs.getBoolean(AvatarMentionSettings.ENABLE, false)) }
    var avatarPosition by remember { mutableStateOf(AvatarMentionSettings.position(
        avatarPrefs.getString(AvatarMentionSettings.POSITION, AvatarMentionSettings.ABOVE))) }
    var avatarColor by remember { mutableStateOf(avatarPrefs.getString(
        AvatarMentionSettings.COLOR, AvatarMentionSettings.DEFAULT_COLOR).orEmpty()) }
    var avatarBackgroundColor by remember { mutableStateOf(avatarPrefs.getString(
        AvatarMentionSettings.BACKGROUND_COLOR, AvatarMentionSettings.DEFAULT_BACKGROUND_COLOR).orEmpty()) }
    val state = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior()
    PageScaffold(
        title = provider.title(),
        largeTitle = provider.title(),
        scrollBehavior = scrollBehavior,
        bottomBar = {
            BottomActionBar(
                primaryText = "保存设置",
                onPrimaryClick = {
                    allCommand = MentionAllCommand.normalize(allCommand)
                    allPrefs.edit().putString(MentionAllSettings.COMMAND, allCommand).apply()
                    val normalized = MentionHighlightSettings.cleanColorSpec(colorSpec)
                        .ifEmpty { MentionHighlightSettings.DEFAULT_COLOR }
                    sp.edit().putString(MentionHighlightSettings.KEY_COLOR, normalized).apply()
                    val normalizedCapsule = MentionHighlightSettings.cleanCapsuleColor(capsuleColorSpec)
                        .ifEmpty { MentionHighlightSettings.DEFAULT_CAPSULE_COLOR }
                    sp.edit().putString(MentionHighlightSettings.KEY_CAPSULE_COLOR, normalizedCapsule).apply()
                    noticePrefs.edit().putString(t.mma.hooks.items.mentionextension.MentionNoticeSettings.COLOR,
                        t.mma.hooks.items.antirecall.DynamicRecallGradient.parts(noticeColor).joinToString(",")).apply()
                    colorSpec = normalized
                    capsuleColorSpec = normalizedCapsule
                    capsuleOpacity = MentionHighlightSettings.capsuleOpacityPercent(normalizedCapsule)
                    Toast.makeText(context, "设置已保存", Toast.LENGTH_SHORT).show()
                },
                secondaryText = "返回",
                onSecondaryClick = onBack
            )
        }
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
            state = state,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 12.dp
            )
        ) {
            item { SettingsCard {
                SwitchRow(mentionAll, "艾特全体", "无需开启“隐藏艾特”，最多艾特499人（不含自己）") {
                    mentionAll = it
                    allPrefs.edit().putBoolean(MentionAllSettings.ENABLE, it).apply()
                }
            } }
            if (mentionAll) {
                item { SettingsCard {
                    InputRow("触发指令", "默认 #aa；可在指令后加空格和正文，修改后保存", allCommand) {
                        allCommand = it.take(MentionAllCommand.MAX_COMMAND_LENGTH)
                    }
                } }
            }
            item { SettingsCard {
                SwitchRow(hidden, "隐藏艾特", "与“文本隐藏艾特”互斥，开启后自动关闭文本隐藏艾特") {
                    HiddenAtSettings.setEnabled(context, textCard = false, enabled = it)
                    refreshHiddenModes()
                }
            } }
            item { SettingsCard {
                SwitchRow(textHidden, "文本隐藏艾特", "与“隐藏艾特”互斥，开启后自动关闭隐藏艾特") {
                    HiddenAtSettings.setEnabled(context, textCard = true, enabled = it)
                    refreshHiddenModes()
                }
            } }
            item { SettingsCard {
                SwitchRow(emoji, "表情艾特", "") {
                    emoji = it
                    emojiPrefs.edit().putBoolean(t.mma.hooks.items.emojiat.EmojiAtSettings.ENABLE, it).apply()
                }
            } }
            item { SettingsCard {
                SwitchRow(highlight, "艾特高亮", "") {
                    highlight = it
                    sp.edit().putBoolean(MentionHighlightSettings.KEY_ENABLE, it).apply()
                }
            } }
            if (highlight) {
                item {
                    SettingsCard {
                        ColorPickerRow(
                            "艾特高亮渐变颜色",
                            "",
                            colorSpec,
                            showSummary = false,
                            onReset = { colorSpec = MentionHighlightSettings.DEFAULT_COLOR }
                        ) { colorSpec = it.take(19) }
                    }
                }
                item {
                    SettingsCard {
                        ColorPickerRow(
                            "昵称胶囊背景色",
                            "每位成员的 @昵称 单独绘制；透明度由下方调节",
                            capsuleColorSpec,
                            allowGradient = false,
                            onReset = {
                                capsuleColorSpec = MentionHighlightSettings.DEFAULT_CAPSULE_COLOR
                                capsuleOpacity = MentionHighlightSettings.capsuleOpacityPercent(
                                    MentionHighlightSettings.DEFAULT_CAPSULE_COLOR
                                )
                            }
                        ) {
                            // Keep partial text while editing; normalize complete picker/input values.
                            val rawHex = it.trim().removePrefix("#")
                            val cleaned = MentionHighlightSettings.cleanCapsuleColor(it)
                            when (rawHex.length) {
                                6 -> capsuleColorSpec = if (cleaned.isNotEmpty()) {
                                    MentionHighlightSettings.withCapsuleOpacity(cleaned, capsuleOpacity)
                                } else it.take(9)
                                8 -> {
                                    capsuleColorSpec = cleaned.ifEmpty { it.take(9) }
                                    if (cleaned.isNotEmpty()) {
                                        capsuleOpacity = MentionHighlightSettings.capsuleOpacityPercent(cleaned)
                                    }
                                }
                                else -> capsuleColorSpec = it.take(9)
                            }
                        }
                        InsetDivider()
                        androidx.compose.foundation.layout.Column(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
                        ) {
                            Text(
                                "背景透明度 ${capsuleOpacity}%",
                                color = MiuixTheme.colorScheme.onSurface,
                                fontSize = 13.sp
                            )
                            Slider(
                                value = capsuleOpacity.toFloat(),
                                onValueChange = { value ->
                                    capsuleOpacity = value.roundToInt().coerceIn(0, 100)
                                    capsuleColorSpec = MentionHighlightSettings.withCapsuleOpacity(
                                        capsuleColorSpec,
                                        capsuleOpacity
                                    )
                                },
                                valueRange = 0f..100f,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
            item { SettingsCard {
                SwitchRow(notice, "艾特提醒", "") {
                    notice = it
                    noticePrefs.edit().putBoolean(t.mma.hooks.items.mentionextension.MentionNoticeSettings.ENABLE, it).apply()
                }
            } }
            if (notice) {
                item { SettingsCard {
                    ColorPickerRow("提醒颜色", "", noticeColor, threeColorGradient = true, showSummary = false,
                        onReset = {
                            noticeColor = t.mma.hooks.items.mentionextension.MentionNoticeSettings.DEFAULT_COLOR
                            noticePrefs.edit().remove(t.mma.hooks.items.mentionextension.MentionNoticeSettings.COLOR).apply()
                        }
                    ) {
                        noticeColor = it
                        noticePrefs.edit().putString(t.mma.hooks.items.mentionextension.MentionNoticeSettings.COLOR, it).apply()
                    }
                } }
            }
            item { SettingsCard {
                SwitchRow(avatarEnabled, "头像提醒", "") {
                    avatarEnabled = it
                    avatarPrefs.edit().putBoolean(AvatarMentionSettings.ENABLE, it).apply()
                }
            } }
            if (avatarEnabled) {
                item { SettingsCard {
                    PopupChoiceRow("头像位置", if (avatarPosition == AvatarMentionSettings.ABOVE) "上方" else "下方",
                        listOf(PopupChoice("上方", AvatarMentionSettings.ABOVE), PopupChoice("下方", AvatarMentionSettings.BELOW)),
                        avatarPosition, onValueChanged = {
                            avatarPosition = AvatarMentionSettings.position(it)
                            avatarPrefs.edit().putString(AvatarMentionSettings.POSITION, avatarPosition).apply()
                        })
                    InsetDivider()
                    ColorPickerRow("文字渐变颜色", "", avatarColor, threeColorGradient = true, showSummary = false,
                        onReset = {
                            avatarColor = AvatarMentionSettings.DEFAULT_COLOR
                            avatarPrefs.edit().remove(AvatarMentionSettings.COLOR).apply()
                        }) {
                        avatarColor = it
                        avatarPrefs.edit().putString(AvatarMentionSettings.COLOR, it).apply()
                    }
                    InsetDivider()
                    ColorPickerRow("胶囊背景颜色", "单色填充", avatarBackgroundColor,
                        allowGradient = false, showSummary = true,
                        onReset = {
                            avatarBackgroundColor = AvatarMentionSettings.DEFAULT_BACKGROUND_COLOR
                            avatarPrefs.edit().remove(AvatarMentionSettings.BACKGROUND_COLOR).apply()
                        }) {
                        avatarBackgroundColor = it
                        avatarPrefs.edit().putString(AvatarMentionSettings.BACKGROUND_COLOR, it).apply()
                    }
                } }
            }
        }
    }
}
