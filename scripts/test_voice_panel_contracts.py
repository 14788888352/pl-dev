"""Wiring contracts for explicit voice takeover; behavioral fixtures compile production Kotlin."""
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / 'app/src/main/java/t/mma'
def source(path): return (BASE / path).read_text(encoding='utf-8')

def verify(settings, provider, groups, page, runtime, clicks, inspector, ui, files, backup, registry, menus):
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
    assert 'resolvePath(native, name)' in runtime and 'VoicePanelSourceNames.candidates' in runtime
    assert 'VoicePanelPreparation(source.resolveFiles, work, logger)' in runtime
    assert 'this.close()' in ui.split('if (mismatch) {',1)[1].split('if (loading',1)[0]
    assert 'VoicePreviewPanelDialog.show(' in runtime and 'onTakeoverChanged' in runtime
    assert 'if (!closed) setTakeover(it)' in runtime
    assert 'getContact(it)?.nickname' in runtime and 'getGroupMemberRoomDisplayName' in runtime
    assert 'VoicePanelSenderNames.senderId' in runtime and 'substringBefore(\':\')' in runtime
    assert 'else "未知昵称"' in runtime and 'VoicePanelMenus(context, ::addPreviewMenu, ::handlePreviewClick, logger)' in runtime
    assert 'SingleMessageMenuLocator' not in runtime and 'VoicePanelNativeMessages.resolve' not in runtime
    assert 'WeakReference(activity)' in runtime and 'binding.activity.get()?.takeIf(::alive)' in runtime
    assert 'menuHooks.install()' in runtime and 'menuHooks.close()' in runtime
    assert 'WX_8078("8.0.78", 3180L)' in clicks and 'WX_8080("8.0.80", 3220L)' in clicks
    assert 'VoicePanelHostProfile.from(info.versionName.orEmpty(), versionCode)' in clicks
    assert 'if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()' in clicks
    for owner in ('bq', 'iq'):
        assert f'entry(cls(viewItems + "{owner}"), "g0", java.lang.Boolean.TYPE, 1, 2,' in clicks
    assert 'entry(voice, "b", Void.TYPE, 2, 3, View::class.java,' in clicks
    for name in ('e', 'q'):
        assert f'entry(voice, "{name}", Void.TYPE, 1, 2, Integer.TYPE, chat, message)' in clicks
    for owner in ('nq', 'gq'):
        assert f'entry({owner}, "g0", java.lang.Boolean.TYPE, 1, 2, *bubbleTypes)' in clicks
    for name in ('e', 's'):
        assert f'entry(sq, "{name}", Void.TYPE, 1, 2, Integer.TYPE, chat, message)' in clicks
    assert '"com.tencent.mm.storage.f9"' in clicks and 'else "ws"' in clicks and 'else "wk5.d"' in clicks
    assert '"getMsgId", "field_msgId", "msgId"' in clicks and '"getType", "field_type", "type"' in clicks
    assert 'param.result = if (entry.method.returnType == java.lang.Boolean.TYPE) true else null' in clicks
    assert 'KavaReflector.invokeOrThrow(b.activity, chat) as? Activity' in clicks
    assert 'param.args.getOrNull(entry.messageIndex)' in clicks
    assert 'cls(if (profile == VoicePanelHostProfile.WX_8078) "kj5.i4" else "ak5.h4")' in menus
    assert 'ContextMenu::class.java.isAssignableFrom(menu)' in menus
    assert '"ak5.o4"' in menus and '"ak5.u4"' in menus
    for name in ('"findItem"', '"removeItem"', '"size"', '"getItem"'):
        assert name in menus
    assert '"com.tencent.mm.storage.f9"' in menus and 'else "ws"' in menus and 'else "wk5.d"' in menus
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
    assert 'Switch(checked = takeover, colors = HchatSwitchColors(), onCheckedChange' in ui
    assert 'if (value != takeover)' in ui and 'onTakeoverChanged(value)' in ui
    assert 'enabled = takeover' not in ui
    sync = ui.split('fun syncTakeoverFromPreferences() {', 1)[1].split('DisposableEffect(prefs)', 1)[0]
    assert 'takeover = prefs.getBoolean' in sync
    assert 'pause()' not in sync and 'close()' not in sync and 'foreground.set' not in sync
    assert 'syncTakeoverFromPreferences()' in ui
    assert 'onForward: ((VoicePanelAudio) -> Unit)? = null' in ui
    assert 'Modifier.size(46.dp).clip(CircleShape).background(' in ui
    assert 'Canvas(Modifier.size(24.dp)) { drawPlaybackGlyph(trackPlaying, ink) }' in ui
    assert 'PlaybackTimeline(trackPosition, trackDuration, !busy && track != null && (!selected || ready),' in ui
    assert 'panelVisible && selected, blue, secondary, Modifier.weight(1f), reuseWavePath)' in ui
    assert 'if (!busy) { selectTrack(index); seek(it) }' in ui
    assert 'var selectedIndex by remember { mutableStateOf(0) }' in ui
    assert 'val audio = tracks.getOrNull(selectedIndex)' in ui
    assert 'val selected = index == selectedIndex' in ui
    assert 'if (tracks.size > 1 && selected)' in ui
    assert 'stateDescription = if (selected) "已选中" else "未选中"' in ui
    for action in ('fun forward() {', 'fun export(kind: String) {'):
        block = ui.split(action, 1)[1]
        assert block.index('val source = tracks.getOrNull(selectedIndex) ?: return') < block.index('if (busy) return')
    timeline = ui.split('@Composable private fun PlaybackTimeline(', 1)[1].split('@Composable private fun Divider(', 1)[0]
    assert timeline.index('Canvas(Modifier.fillMaxWidth().height(40.dp)') < timeline.index('Text(positionText,') < timeline.index('Text(durationText,')
    assert timeline.count('modifier = Modifier.weight(1f)') == 2
    assert timeline.count('maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis') == 2
    assert 'Column(modifier)' in timeline and 'Row(Modifier.fillMaxWidth()' in timeline
    assert 'val timeLabelsHeight = with(LocalDensity.current) { timeStyle.lineHeight.toDp() }' in timeline
    assert 'Spacer(Modifier.height(timeLabelsHeight))' in timeline
    assert 'Row(Modifier.fillMaxWidth().height(timeLabelsHeight),' in timeline
    assert timeline.index('Spacer(Modifier.height(timeLabelsHeight))') < timeline.index('Canvas(Modifier.fillMaxWidth().height(40.dp)')
    assert 'rememberTextMeasurer' not in timeline and 'horizontalScroll' not in timeline
    assert 'val animateWave = waveAnimationEnabled(visible, ready, position, duration)' in timeline
    assert 'LaunchedEffect(animateWave)' in timeline and 'if (!animateWave) return@LaunchedEffect' in timeline
    assert 'withFrameNanos' in timeline and 'while (isActive)' in timeline and 'playing' not in timeline
    assert 'phase = wavePhaseAfterFrame(phase, now - previousFrame)' in timeline
    # The extra argument only selects allocation strategy; keep the existing
    # ready/selected/visible, full-width layout, phase and legacy route contracts.
    assert 'val reuseWavePath = remember(activity) { supportsWavePathReuse8080(activity) }' in ui
    assert 'modifier: Modifier, reuseWavePath: Boolean, onSeek: (Float) -> Unit' in timeline
    assert 'val wave = remember(reuseWavePath) { if (reuseWavePath) Path() else null }' in timeline
    assert ('if (wave != null) drawTimeline8080(clampedPosition(position, duration), duration, phase, blue, wave)\n'
            '                else drawTimeline(clampedPosition(position, duration), duration, phase, blue)') in timeline
    reuse_gate = ui.split('private fun supportsWavePathReuse8080(', 1)[1].split('private fun timelineWavePath8080(', 1)[0]
    assert 'activity.packageManager.getPackageInfo(activity.packageName, 0)' in reuse_gate
    assert 'if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()' in reuse_gate
    assert 'info.versionName == "8.0.80" && code == 3220L' in reuse_gate
    assert 'runCatching {' in reuse_gate and 'getOrDefault(false)' in reuse_gate
    reusable_wave = ui.split('private fun timelineWavePath8080(', 1)[1].split('private fun DrawScope.drawTimeline8080(', 1)[0]
    assert reusable_wave.index('wave.reset()') < reusable_wave.index('return false')
    assert not any(token in reusable_wave for token in ('Path()', 'Offset(', '.map', '.drop'))
    assert 'wave.moveTo(startX + distance, y)' in reusable_wave and 'wave.lineTo(startX + distance, y)' in reusable_wave
    assert 'private fun timelineWavePoints(' in ui and 'private fun DrawScope.drawTimeline(' in ui
    assert 'waveAnimationEnabled(visible: Boolean, ready: Boolean, position: Int, duration: Int)' in ui
    assert 'return visible && ready && duration > 0 && clampedPosition(position, duration) < duration' in ui
    assert 'drawTimeline(clampedPosition(position, duration), duration, phase, blue)' in timeline
    assert 'val panelVisible by rememberPanelVisible(activity)' in ui
    assert 'view.isAttachedToWindow && view.isShown' in ui and 'view.windowVisibility == android.view.View.VISIBLE' in ui
    assert 'unregisterActivityLifecycleCallbacks(visibilityCallbacks)' in ui
    assert 'removeOnGlobalLayoutListener(layoutListener)' in ui and 'removeOnWindowFocusChangeListener(focusListener)' in ui
    assert 'view.removeOnAttachStateChangeListener(attachListener)' in ui
    assert 'progressBarRangeInfo = ProgressBarRangeInfo' in timeline and 'setProgress { value ->' in timeline
    assert 'PlaybackTimes(' not in ui and 'inlineTimelineWidthPx(' not in ui
    names = runtime.split('internal object VoicePanelSenderNames {', 1)[1].split('/** Closing', 1)[0]
    assert names.index('display(roomName(id))') < names.index('display(selfName())') < names.index('display(contactName(id))')
    assert 'remarkName' not in names
    assert '语音消息播放器' in ui and '气泡 ${seconds(declared)} 秒 · 真实 ${seconds(duration)} 秒' in ui
    assert ui.count('Action("转发", blue, canForward,') == 1
    assert 'Action("关闭",' not in ui
    assert 'onBackCompleted = close' in ui and '.clickable(role = Role.Button, onClick = close)' in ui
    forward = ui.split('fun forward() {', 1)[1].split('fun export(', 1)[0]
    assert forward.index('pause(); busy = true') < forward.index('close()') < forward.index('postOnAnimation') < forward.index('callback(source)')
    assert 'forwarder.forward(activity, audio)' in runtime
    assert 'forwarder.close()' in runtime
    assert 'source.retain()' in ui and 'lease.close()' in ui and 'lease?.close()' in ui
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
    'ui/miuix/HchatConfigBackup.kt', 'ui/FeatureToggleRegistry.kt',
    'hooks/items/voicepreview/VoicePanelMenus.kt')]
verify(*args)
mutations = [(0, 'DEFAULT_TAKEOVER_ENABLE = false', 'DEFAULT_TAKEOVER_ENABLE = true'),
             (1, 'CATEGORY_ENHANCE', 'CATEGORY_PRACTICAL'),
             (4, 'if (!enabled() || !takeoverEnabled()) return false', 'if (!enabled()) return false'),
             (5, 'entry(voice, "q", Void.TYPE, 1, 2, Integer.TYPE, chat, message)', 'entry(voice, "q", Void.TYPE, 0, 1, Integer.TYPE, chat, message)'),
             (5, 'true else null', 'false else null'),
             (7, 'takeover = prefs.getBoolean', 'close(); takeover = prefs.getBoolean'),
             (7, 'if (value != takeover)', 'if (!value && takeover)'),
             (7, 'Canvas(Modifier.fillMaxWidth().height(40.dp)', 'Canvas(Modifier.width(100.dp).height(40.dp)'),
             (7, 'modifier = Modifier.weight(1f)', 'modifier = Modifier'),
             (7, 'LaunchedEffect(animateWave)', 'LaunchedEffect(playing)'),
             (7, 'return visible && ready && duration > 0', 'return ready && duration > 0'),
             (7, 'clampedPosition(position, duration) < duration', 'clampedPosition(position, duration) <= duration'),
             (4, 'display(roomName(id))', 'display(contactName(id))'),
             (7, 'RoundedCornerShape(percent = 50)', 'RoundedCornerShape(0.dp)'),
             (10, '"voice_panel_takeover_enable"', '"voice_preview_enable"'),
             (7, 'mutableStateOf(0) }', 'mutableStateOf(1) }'),
             (7, 'val audio = tracks.getOrNull(selectedIndex)', 'val audio = tracks.firstOrNull()'),
             (7, 'val selected = index == selectedIndex', 'val selected = true'),
             (7, 'if (tracks.size > 1 && selected)', 'if (tracks.size > 1)'),
             (7, 'Modifier.weight(1f), reuseWavePath)', 'Modifier.weight(1f), false)'),
             (7, 'if (reuseWavePath) Path() else null', 'Path()'),
             (7, 'if (wave != null) drawTimeline8080(', 'if (false) drawTimeline8080('),
             (7, 'else drawTimeline(clampedPosition(position, duration), duration, phase, blue)', 'else Unit'),
             (7, 'info.versionName == "8.0.80" && code == 3220L', 'code == 3220L'),
             (7, 'code == 3220L', 'code == 3221L'),
             (7, 'info.longVersionCode else info.versionCode.toLong()', 'info.versionCode.toLong() else info.versionCode.toLong()'),
             (7, 'remember(activity) { supportsWavePathReuse8080(activity) }', 'true'),
             (7, 'wave.reset()', 'wave.close()')]
for index, before, after in mutations:
    assert before in args[index]
    changed = args.copy(); changed[index] = changed[index].replace(before, after)
    try: verify(*changed)
    except (AssertionError, ValueError): pass
    else: raise AssertionError(f'Contract failed to reject mutation {index}: {before}')
print(f'PASS voice takeover wiring: dual tracks, cover default/unique highlight, selected metadata/actions, reference-card layout, endpoint times/waves, visibility/completion, exact 8080 reusable Path gate with retained legacy drawing, nickname, single preference, native entries and leases; {len(mutations)} negative mutations rejected')
