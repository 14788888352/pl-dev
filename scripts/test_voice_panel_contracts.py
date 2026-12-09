"""Wiring contracts for explicit voice takeover; behavioral fixtures compile production Kotlin."""
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / 'app/src/main/java/t/mma'
def source(path): return (BASE / path).read_text(encoding='utf-8')

def verify(settings, provider, groups, page, runtime, clicks, inspector, ui, files, backup, registry):
    assert 'const val PREFS_NAME = "Hchat_voice_preview_config"' in settings
    assert 'const val KEY_ENABLE = "voice_preview_enable"' in settings
    assert 'const val KEY_TAKEOVER_ENABLE = "voice_panel_takeover_enable"' in settings
    assert 'const val DEFAULT_TAKEOVER_ENABLE = false' in settings
    assert '"语音面板接管"' in provider and 'CATEGORY_ENHANCE' in provider
    voice_group = groups.split('title = "语音"', 1)[1].split('FeatureGroupEntry(', 1)[0]
    assert 'VoicePreviewFeature.ID' not in voice_group
    assert '"接管语音"' in groups and '"语音消息预览"' in groups
    panel_page = page.split('internal fun VoicePreviewMiuixPage(', 1)[1].split('internal fun VoiceToTextMiuixPage(', 1)[0]
    assert panel_page.count('SwitchRow(') == 1 and 'panelEnabled' not in panel_page
    assert 'VoicePreviewSettings.KEY_TAKEOVER_ENABLE' in panel_page
    for text in (panel_page, ui):
        assert 'registerOnSharedPreferenceChangeListener(listener)' in text
        assert 'unregisterOnSharedPreferenceChangeListener(listener)' in text
    assert '"voice_preview" to Toggle("Hchat_voice_preview_config", "voice_panel_takeover_enable")' in registry
    assert 'PreferenceRuntimeOwner' not in runtime
    assert 'private fun enabled() = !closed' in runtime
    assert 'MENU_TITLE = "语音接管"' in runtime
    assert 'setTakeover(true)' in runtime and 'removeItem' in runtime
    assert 'if (!enabled() || !takeoverEnabled()) return false' in runtime
    assert 'resolvePath(native, fileName)' in runtime
    assert 'VoicePreviewPanelDialog.show(' in runtime and 'onTakeoverChanged' in runtime
    assert 'if (!closed) setTakeover(it)' in runtime
    assert 'getContact(it)?.nickname' in runtime and 'getGroupMemberRoomDisplayName' in runtime
    assert 'VoicePanelSenderNames.senderId' in runtime and 'substringBefore(\':\')' in runtime
    assert 'else "未知昵称"' in runtime and 'VoicePanelMenus(context, ::addPreviewMenu, ::handlePreviewClick, logger)' in runtime
    assert 'SingleMessageMenuLocator' not in runtime and 'VoicePanelNativeMessages.resolve' not in runtime
    assert 'WeakReference(activity)' in runtime and 'binding.activity.get()?.takeIf(::alive)' in runtime
    assert 'menuHooks.install()' in runtime and 'menuHooks.close()' in runtime
    assert 'info.versionName != "8.0.78" || versionCode != 3180L' in clicks
    assert 'if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()' in clicks
    for owner in ('bq', 'iq'):
        assert f'entry(cls("com.tencent.mm.ui.chatting.viewitems.{owner}"), "g0", java.lang.Boolean.TYPE, 1, 2,' in clicks
    assert 'entry(voice, "b", Void.TYPE, 2, 3, View::class.java,' in clicks
    for name in ('e', 'q'):
        assert f'entry(voice, "{name}", Void.TYPE, 1, 2, Integer.TYPE, chat, message)' in clicks
    assert 'param.result = if (entry.method.returnType == java.lang.Boolean.TYPE) true else null' in clicks
    assert 'KavaReflector.invokeOrThrow(b.activity, chat) as? Activity' in clicks
    assert 'param.args.getOrNull(entry.messageIndex)' in clicks
    assert 'private fun interceptNativeVoice(activity: Activity, message: Any)' in runtime
    installation = runtime.split('fun scheduleInstall()', 1)[1].split('@Synchronized', 1)[0]
    assert installation.index('clickHooks.install()') < installation.index('installation.schedule')
    for retired in ('"performClick"', '"callOnClick"', 'VoicePanelClickTarget', 'mOnClickListener', 'BUBBLE_IDS', 'locateBindMethod', 'DexMethodCache', 'WeakHashMap'):
        assert retired not in clicks
    assert not re.search(r'\.setOnClickListener\s*\(', clicks)
    assert 'declaredDurationMillis' not in inspector and 'VoiceMessageDurationResolver' not in inspector
    assert 'silkToPcm' in inspector and 'pcmDurationMillis(decoded.length(), PCM_RATE)' in inspector
    for field in ('真实时长', '声明时长', '格式', '文件大小', '发送者', '发送时间', '接管微信语音播放'):
        assert field in ui
    assert 'abs(duration.toLong() - declared.toLong()) > 600L' in ui
    assert 'listOf(.5f, .75f, 1f, 1.5f, 2f)' in ui
    assert 'detectDragGestures' in ui and 'detectTapGestures' in ui
    assert 'media?.release()' in ui and 'unregisterActivityLifecycleCallbacks' in ui
    assert 'Switch(checked = takeover, onCheckedChange' in ui
    assert 'if (value != takeover)' in ui and 'onTakeoverChanged(value)' in ui
    assert 'enabled = takeover' not in ui
    sync = ui.split('fun syncTakeoverFromPreferences() {', 1)[1].split('DisposableEffect(prefs)', 1)[0]
    assert 'takeover = prefs.getBoolean' in sync
    assert 'pause()' not in sync and 'close()' not in sync and 'foreground.set' not in sync
    assert 'syncTakeoverFromPreferences()' in ui
    assert 'onForward: ((VoicePanelAudio) -> Unit)? = null' in ui
    assert 'Modifier.size(46.dp).clip(CircleShape).background(' in ui
    assert 'Canvas(Modifier.size(24.dp)) { drawPlaybackGlyph(playing, blue) }' in ui
    assert 'Canvas(Modifier.weight(1f).height(40.dp).padding(horizontal = 12.dp)' in ui
    assert 'PlaybackTimeline(position, duration, ready, blue, secondary, Modifier.weight(1f)) { seek(it) }' in ui
    timeline = ui.split('@Composable private fun PlaybackTimeline(', 1)[1].split('@Composable private fun Divider(', 1)[0]
    assert timeline.index('Text(positionText,') < timeline.index('Canvas(Modifier.weight(1f)') < timeline.index('Text(durationText,')
    assert timeline.count('modifier = Modifier.width(slotWidth)') == 2
    assert timeline.count('maxLines = 1, softWrap = false') >= 2
    assert 'remember(durationText, timeStyle, textMeasurer)' in timeline and 'remember(position' not in timeline
    assert 'inlineTimelineWidthPx(constraints.maxWidth, slotWidthPx,' in timeline
    assert 'PlaybackTimes(' not in ui and 'timeSlotHeightPx(' not in ui
    assert ui.count('Action("转发", blue, canForward,') == 2
    assert 'Action("关闭",' not in ui
    assert 'onBackCompleted = close' in ui and '.clickable(onClick = close)' in ui
    forward = ui.split('fun forward() {', 1)[1].split('fun export(', 1)[0]
    assert forward.index('pause(); busy = true') < forward.index('close()') < forward.index('postOnAnimation') < forward.index('callback(source)')
    assert 'forwarder.forward(activity, audio.sourcePath, audio.realDurationMillis)' in runtime
    assert 'forwarder.close()' in runtime
    assert 'source.retain()' in ui and 'lease.close()' in ui
    assert 'postOnAnimation' in ui and 'VoicePanelFiles.export' in ui
    assert 'RoundedCornerShape(percent = 50)' in ui and 'heightIn(min = 44.dp)' in ui
    assert '%d:%02d.%d' in ui
    assert 'Intent.ACTION_CREATE_DOCUMENT' in files and 'consume(owner)' in files
    for text in (panel_page, ui, files):
        for retired in ('保存到面板', '已保存语音', 'saveToPanel', 'showSaved'):
            assert retired not in text
    assert 'setOf("resources",' in backup and 'backupPreferenceNames(context)' in backup

args = [source(p) for p in (
    'hooks/items/voicepreview/VoicePreviewSettings.kt',
    'hooks/items/voicepreview/VoicePreviewSettingsProvider.kt',
    'ui/miuix/MiuixSettingsPagePart02.kt', 'ui/miuix/MiuixSettingsPagePart09.kt',
    'hooks/items/voicepreview/VoicePreviewFeature.kt',
    'hooks/items/voicepreview/VoicePanelMessageClicks.kt',
    'hooks/items/voicepreview/VoicePanelAudioInspector.kt',
    'ui/miuix/VoicePreviewPanelDialog.kt', 'ui/miuix/VoicePanelFiles.kt',
    'ui/miuix/HchatConfigBackup.kt', 'ui/FeatureToggleRegistry.kt')]
verify(*args)
mutations = [(0, 'DEFAULT_TAKEOVER_ENABLE = false', 'DEFAULT_TAKEOVER_ENABLE = true'),
             (1, 'CATEGORY_ENHANCE', 'CATEGORY_PRACTICAL'),
             (4, 'if (!enabled() || !takeoverEnabled()) return false', 'if (!enabled()) return false'),
             (5, 'entry(voice, "q", Void.TYPE, 1, 2, Integer.TYPE, chat, message)', 'entry(voice, "q", Void.TYPE, 0, 1, Integer.TYPE, chat, message)'),
             (5, 'true else null', 'false else null'),
             (7, 'takeover = prefs.getBoolean', 'close(); takeover = prefs.getBoolean'),
             (7, 'if (value != takeover)', 'if (!value && takeover)'),
             (7, 'Canvas(Modifier.weight(1f).height(40.dp)', 'Canvas(Modifier.width(100.dp).height(40.dp)'),
             (7, 'modifier = Modifier.width(slotWidth)', 'modifier = Modifier'),
             (7, 'remember(durationText, timeStyle, textMeasurer)', 'remember(position, timeStyle, textMeasurer)'),
             (7, 'RoundedCornerShape(percent = 50)', 'RoundedCornerShape(0.dp)'),
             (10, '"voice_panel_takeover_enable"', '"voice_preview_enable"')]
for index, before, after in mutations:
    assert before in args[index]
    changed = args.copy(); changed[index] = changed[index].replace(before, after)
    try: verify(*changed)
    except AssertionError: pass
    else: raise AssertionError(f'Contract failed to reject mutation {index}: {before}')
print('PASS voice takeover wiring: single default-off switch, first menu opt-in, verified five native entries, typed native suppression, panel/settings preference synchronization, nickname-only sender, centered Canvas glyph, inline fixed-slot track, bidirectional panel toggle, native menu accessors, capsules, save removal; 12 negative mutations rejected')
