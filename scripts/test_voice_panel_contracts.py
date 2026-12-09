"""Voice panel wiring contracts; executable runtime/layout/SDK tests live beside this suite."""
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / 'app/src/main/java/t/mma'
def source(path): return (BASE / path).read_text(encoding='utf-8')

def verify(settings, provider, groups, page, runtime, clicks, inspector, ui, files, backup):
    assert 'const val PREFS_NAME = "Hchat_voice_preview_config"' in settings
    assert 'const val KEY_ENABLE = "voice_preview_enable"' in settings
    assert 'const val DEFAULT_ENABLE = false' in settings
    assert 'const val KEY_TAKEOVER_ENABLE = "voice_panel_takeover_enable"' in settings
    assert 'const val DEFAULT_TAKEOVER_ENABLE = false' in settings
    assert '"语音面板接管"' in provider and 'CATEGORY_ENHANCE' in provider
    voice_group = groups.split('title = "语音"', 1)[1].split('FeatureGroupEntry(', 1)[0]
    assert 'VoicePreviewFeature.ID' not in voice_group
    assert '"接管语音"' in groups and '"语音消息预览"' in groups
    panel_page = page.split('internal fun VoicePreviewMiuixPage(', 1)[1].split('internal fun VoiceToTextMiuixPage(', 1)[0]
    assert 'VoicePreviewSettings.KEY_ENABLE' in panel_page
    assert 'VoicePreviewSettings.KEY_TAKEOVER_ENABLE' in panel_page
    assert 'registerOnSharedPreferenceChangeListener(listener)' in panel_page
    assert 'unregisterOnSharedPreferenceChangeListener(listener)' in panel_page
    assert 'MENU_TITLE = "接管语音"' in runtime
    assert 'setTakeover(true)' in runtime and 'removeItem' in runtime
    assert 'if (!enabled() || !takeoverEnabled()) return false' in runtime
    assert 'resolvePath(native, fileName)' in runtime
    assert 'VoicePreviewPanelDialog.show(' in runtime and 'onTakeoverChanged' in runtime
    assert 'SingleMessageMenuLocator' in runtime
    assert 'mOnClickListener' in clicks and 'param.thisObject' in clicks
    assert not re.search(r'\.setOnClickListener\s*\(', clicks)
    assert 'VoicePanelNativeMessages.id(current) != binding.msgId' in clicks
    assert 'clearTree(root)' in clicks
    assert 'declaredDurationMillis' not in inspector and 'VoiceMessageDurationResolver' not in inspector
    assert 'silkToPcm' in inspector and 'pcmDurationMillis(decoded.length(), PCM_RATE)' in inspector
    assert 'MediaFormat.KEY_DURATION' in inspector and 'wavInfo(source)' in inspector
    for field in ('真实时长', '声明时长', '格式', '文件大小', '发送者', '发送时间', '接管微信语音播放'):
        assert field in ui
    assert 'knownDurationMillis' not in ui
    assert 'abs(duration.toLong() - declared.toLong()) > 600L' in ui
    assert 'listOf(.5f, .75f, 1f, 1.5f, 2f)' in ui
    assert 'detectDragGestures' in ui and 'detectTapGestures' in ui
    assert 'media?.release()' in ui and 'unregisterActivityLifecycleCallbacks' in ui
    assert 'if (!value) { pause(); close() }' in ui
    assert 'source.retain()' in ui and 'lease.close()' in ui
    assert 'postOnAnimation' in ui and 'VoicePanelFiles.export' in ui
    assert 'Intent.ACTION_CREATE_DOCUMENT' in files and 'consume(owner)' in files
    assert 'resources/voice_panel' in files and 'put("file", target.name)' in files
    assert 'put("format", VoicePanelAudioHeaders.detect(target))' in files
    assert 'put("bytes", target.length())' in files
    assert 'setOf("resources",' in backup
    assert 'backupPreferenceNames(context)' in backup

args = [source(p) for p in (
    'hooks/items/voicepreview/VoicePreviewSettings.kt',
    'hooks/items/voicepreview/VoicePreviewSettingsProvider.kt',
    'ui/miuix/MiuixSettingsPagePart02.kt', 'ui/miuix/MiuixSettingsPagePart09.kt',
    'hooks/items/voicepreview/VoicePreviewFeature.kt',
    'hooks/items/voicepreview/VoicePanelMessageClicks.kt',
    'hooks/items/voicepreview/VoicePanelAudioInspector.kt',
    'ui/miuix/VoicePreviewPanelDialog.kt', 'ui/miuix/VoicePanelFiles.kt',
    'ui/miuix/HchatConfigBackup.kt')]
verify(*args)
mutations = [(0, 'DEFAULT_TAKEOVER_ENABLE = false', 'DEFAULT_TAKEOVER_ENABLE = true'),
             (1, 'CATEGORY_ENHANCE', 'CATEGORY_PRACTICAL'),
             (4, 'if (!enabled() || !takeoverEnabled()) return false', 'if (!enabled()) return false'),
             (5, 'VoicePanelNativeMessages.id(current) != binding.msgId', 'false'),
             (7, 'if (!value) { pause(); close() }', 'if (!value) { close() }'),
             (8, 'resources/voice_panel', 'cache/voice_panel')]
for index, before, after in mutations:
    assert before in args[index]
    changed = args.copy(); changed[index] = changed[index].replace(before, after)
    try: verify(*changed)
    except AssertionError: pass
    else: raise AssertionError(f'Contract failed to reject mutation {index}: {before}')
print('PASS voice panel wiring: defaults/migration, enhance category, preference synchronization, click/menu gating, metadata independence, player lifecycle, export and backup; 6 negative mutations rejected')
