"""Static wiring across the 1970 features. The sibling JVM suites exercise individual owners."""
from pathlib import Path
import re

from prepare_monet_regression_deps import ARTIFACTS


APP = Path(__file__).resolve().parents[1] / 'app'
ROOT = APP / 'src/main/java/t/mma'


def source(path):
    return (ROOT / (path + '.kt')).read_text(encoding='utf-8')


def item(path):
    return source('hooks/items/' + path)


def ordered(text, *nodes):
    """Ignore formatting while checking that the calls occur in the required order."""
    rest = ' '.join(text.split())
    for i, node in enumerate(nodes):
        _, found, rest = rest.partition(node)
        assert found, f'missing or misplaced {node!r} after {nodes[:i]}'


def core_dependencies():
    # The SDK fixture supplies its own jars, which can mask missing release dependencies.
    gradle = (APP / 'build.gradle.kts').read_text(encoding='utf-8')
    versions = re.findall(r'^\s*implementation\(\s*"androidx\.core:core-ktx:([^"]+)"\s*\)', gradle, re.M)
    assert len(versions) == 1, 'Navigation and grouping require a direct core-ktx implementation dependency'
    version = versions[0]
    for name in ('core', 'core-ktx'):
        expected = f'androidx/core/{name}/{version}/{name}-{version}.aar'
        assert [path for _, path in ARTIFACTS if path.startswith(f'androidx/core/{name}/')] == [expected], expected
    print(f'PASS UI1970 app and SDK fixture agree on AndroidX Core KTX {version}')


def settings():
    registry = source('hooks/core/FeatureRegistry')
    search = source('ui/miuix/MiuixSettingsPagePart02')
    routes = source('ui/miuix/MiuixSettingsPagePart03')
    entries = (
        ('GlobalPriorityPinFeature', 'GlobalPriorityPinSettings.ID', 'GlobalPriorityPin', '超级对话置顶'),
        ('GroupBarFeature', 'GroupBarStore.ID', 'GroupBar', '对话分组'),
        ('HomeSidePanelFeature', 'HomeSidePanelFeature.ID', 'HomeSidePanel', '首页负一屏'),
        ('GlobalBackgroundFeature', 'GlobalBackgroundFeature.ID', 'GlobalBackground', '应用全局背景'),
        ('DisableChatBackgroundDimmingFeature', 'DisableChatBackgroundDimmingFeature.ID',
         'DisableChatBackgroundDimming', '禁用聊天背景压暗'),
        ('FloatingFooterFeature', 'FloatingFooterFeature.ID', 'FloatingFooter', '悬浮输入框'),
        ('ConversationListBeautyFeature', 'ConversationListBeautySettings.ID', 'ConversationListBeauty', '美化对话列表'),
        ('CustomBottomBarFeature', 'CustomBottomBarFeature.ID', 'CustomBottomBar', '美化底部导航栏'),
        ('MessageMenuAggregateFeature', 'MessageMenuAggregateSettings.ID', 'MessageMenuAggregate', '消息长按菜单项合并展示'),
        ('SwipeQuoteFeature', 'SwipeQuoteFeature.ID', 'SwipeQuote', '左滑引用'),
        ('HiddenAtFeature', 'MentionExtensionSettingsProvider.ID', 'MentionExtension', '艾特扩展'),
    )
    for feature, key, page, term in entries:
        registration = rf'\.register\(\s*(?:\w+\.)*{feature}\b'
        assert len(re.findall(registration, registry)) == 1, feature
        keys = key + (', FloatingBottomBarSettings.FEATURE_ID' if page == 'CustomBottomBar' else '')
        if page == 'HomeSidePanel':
            route = (re.escape(keys) + r'\s*->\s*\{\s*if\s*\('
                     r't\.mma\.hooks\.items\.homesidepanel\.original\.OriginalHomeSidePanelSettings\.supports\(context\)\)\s*\{'
                     r'\s*// Defensive stale-route exit; no switch write may run from composition\.'
                     r'\s*LaunchedEffect\(provider\.featureId\(\)\)\s*\{\s*onBack\(\)\s*\}'
                     r'\s*\}\s*else HomeSidePanelMiuixPage\(context, provider, onBack\)\s*\}')
            support = item('homesidepanel/original/OriginalHomeSidePanelSettings')
            assert 'info.versionName == "8.0.80" && info.versionCode.toLong() == 3220L' in support
        else:
            route = re.escape(keys) + rf'\s*->\s*{page}MiuixPage\(context, provider, onBack\)'
        assert len(re.findall(route, routes)) == 1, keys
        alias = {'GroupBar': '"conversation_group_bar"', 'HomeSidePanel': '"home_side_panel"'}.get(page, key)
        terms = re.search(re.escape(alias) + r'\s*->\s*listOf\(([^)]*)\)', search)
        assert terms and f'"{term}"' in terms[1], term
    owner = item('mentionhighlight/MentionHighlightFeature')
    assert re.search(r'registerSettingsProvider\(\s*(?:\w+\.)*MentionExtensionSettingsProvider\(\)', owner)


def conversation_and_background():
    bridge = source('hooks/api/conversation/ConversationListViewBridge')
    ordered(bridge, 'if (filter) listOf(slot) + old else old + slot', 'if (dispatcher.slots.isEmpty())',
            'HookRegistry.get().unhook(dispatcher.handle)', 'param.setObjectExtra(SNAPSHOT, current)',
            'current.indices', 'current[i].call(param, true)', 'param.getObjectExtra(SNAPSHOT)',
            'current.lastIndex downTo 0', 'current[i].call(param, false)')
    for path, mode in (('groupbar/GroupBarFilter', 'true'), ('conversationlistbeauty/ConversationListBindings', 'false')):
        ordered(item(path), 'ConversationListViewBridge.subscribe(', f'filter = {mode}')
    for path in ('backgroundbeauty/BackgroundBeautyFeature', 'globalbackground/DisableChatBackgroundDimmingFeature'):
        assert 'ChatBackgroundInit.observe(context' in item(path), path
    storage = item('globalbackground/GlobalBackgroundSettings')
    assert 'HchatStorage.resourceDirectory(context, settings.DIRECTORY)' in storage
    assert '"global_background"' in storage and '"global_background.png"' in storage
    assert 'StandardCopyOption.ATOMIC_MOVE' in storage
    backup = source('ui/miuix/HchatConfigBackup')
    ordered(backup, 'resourceRoots', '"resources"', 'HchatStorage.backupPreferenceNames(context)',
            'if (retiredStore(name)) continue', 'for (relative in resourceRoots)')
    retired = backup.split('private fun retiredStore(', 1)[1].split('private fun retiredKey(', 1)[0]
    assert '"Hchat_floating_chat_footer"' in retired
    assert '"Hchat_floating_footer_config"' in item('floatingfooter/FloatingFooterFeature')
    for prefix in re.findall(r'name.startsWith\("([^"]+)"\)', retired):
        assert not 'Hchat_floating_footer_config'.startswith(prefix), prefix
    assert '"Hchat_floating_footer_config"' not in retired


def navigation():
    owner = item('custombottombar/CustomBottomBarFeature')
    ordered(owner, 'registerSettingsProvider(CustomBottomBarSettingsProvider())',
            'registerSettingsProvider(FloatingBottomBarSettingsProvider())', 'trackResource { owner.destroy() }',
            'trackSubscription(chatPage?.subscribe { owner.onChatPageChanged(it.isEnter) })',
            'owner.onChatPageChanged(chatPage?.isInChatPage == true)')
    page = source('ui/miuix/CustomBottomBarMiuixPage')
    for pref in ('custom', 'floating'):
        ordered(page, 'DisposableEffect(custom, floating)', f'{pref}.registerOnSharedPreferenceChangeListener(listener)',
                'onDispose', f'{pref}.unregisterOnSharedPreferenceChangeListener(listener)')
    ordered(page, '"启用底栏美化"', 'NavBarPrefs.save(custom, config)',
            'custom.edit().putBoolean(CustomBottomBarSettings.KEY_ENABLE, value)',
            'floating.edit().putBoolean(FloatingBottomBarSettings.KEY_ENABLE, false)',
            'CustomBottomBarFeature.openEditor(activity)', 'NavBarStyle.entries.forEach')
    ordered(item('custombottombar/NavBarSession'), 'runtime.config.style.isFloating && runtime.chatVisible',
            'View.INVISIBLE else View.VISIBLE', 'touchState.clear()')
    assert 'runtime.chatVisible || session.editor != null' in item('custombottombar/FloatingBottomBarTouchState')
    ordered(item('quickread/QuickMarkReadFeature'), 'CustomBottomBarFeature.touchStateFor(bottomNav)',
            'managed.hit(rawX, rawY) ?: return null', 'hit.nativeView', 'hit.screen')


def chat_input():
    swipe = item('swipequote/SwipeQuoteFeature').split('private fun showNativeQuote(', 1)[1].split('private fun ', 1)[0]
    ordered(swipe, 'talker != target.talker', 'NativeChatInputFocus.capture(footer)', '!resources.isClosed()',
            'isQuoteEnabled()', 'currentTalker() == talker')
    assert len(re.findall(r'focusChatInput\(\)\s+return true', swipe)) == swipe.count('return true') == 3
    assert swipe.count('focusChatInput()') == 4  # local declaration plus the three success branches
    assert 'if (confirmed.isNotEmpty()) onNativeSelection(confirmed)' in source('ui/miuix/MentionSelectionDialogs')
    ordered(item('hiddenat/HiddenAtComposerRuntime'), 'NativeMentionDraft.install(context)',
            'NativeMentionDraft.capture(pressed, ::currentOwner, ::finish)', 'onDismiss',
            'native != null && recipients.isNotEmpty() && valid()', 'native.resume(title, recipients.size)',
            'onNativeSelection')
    ordered(item('mentionextension/NativeMentionDraft'), 'ScriptSendButtonHook.bindDraft(footer)',
            'target.request { current() }', 'current() && target.text() === editable && body.contentEquals(editable)',
            'editable.clear()', 'subscription?.unsubscribe()')
    ordered(item('script/ScriptSendButtonHook'), 'drafts[button]?.get() === send',
            'if (dispatchDraft(param.args.firstOrNull()))', 'param.result = null', 'return',
            'if (!regularSendRequested) return', 'dispatchHandlers(text)')


def menu():
    assert 'showDialog = MessageMenuAggregateDialog::show' in item('messagemenuaggregate/MessageMenuAggregateFeature')
    assert 'val capsules = MessageMenuAggregateSettings.supportsAppearance(activity)' in item('messagemenuaggregate/MessageMenuAggregateDialog')
    assert 'actions.partition(SingleMessageMenuAggregateApi::isModuleAction)' in item('messagemenuaggregate/MessageMenuAggregateDialog')
    assert 'items.chunked(2)' in item('messagemenuaggregate/MessageMenuAggregateDialog')
    for key in ('PANEL', 'MODULE_CAPSULE', 'PLUGIN_CAPSULE', 'FOREGROUND'):
        assert f'const val KEY_{key}_COLOR =' in item('messagemenuaggregate/MessageMenuAggregateSettings')
    ordered(item('messagemenuaggregate/MessageMenuAggregateDialog'), 'availableWidth * .735f',
            'coerceIn(dp(280), dp(440))', 'MonetSurfaces.current(dark)', 'HCHAT_REPEAT_MENU_ITEM_ID',
            'text = "+1', 'constantState?.newDrawable(resources)?.mutate()',
            '!finished && selected == null && item.isEnabled && item.isVisible', 'selected = item', 'dialog.dismiss()',
            'availableHeight * .55f', 'setGravity(Gravity.CENTER)', 'if (!finished)', 'finished = true',
            'onDismiss(selected)', 'return AutoCloseable', 'finished = true', 'dialog.setOnDismissListener(null)',
            'dialog.dismiss()')


if __name__ == '__main__':
    core_dependencies()
    settings()
    conversation_and_background()
    navigation()
    chat_input()
    menu()
    print('PASS UI1970 static integration: 11 routes, shared list/background, navigation, native input, aggregate menu')
