#!/usr/bin/env python3
"""Execute the production avatar-settings callbacks and its production focus-pause chain.

The complete settings composable and full preferences/storage sources are compiled, not
reimplemented. UI/remember/window-focus/frame transport and native FastKV are explicit
observable JVM ports. This is an executable focus-handoff model, not native input/ART.
An independent real SDK37 + K2/Compose compilation checks the actual PopupProperties API.
Historical input is read only with --baseline-ui; default always uses current checkout.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import xml.etree.ElementTree as ET

from test_home_side_panel_sdk import MAIN, PANEL, ROOT, TOOLS, toolchain
import test_wekit_panel_settings as sdk

FIXTURE = ROOT / 'scripts/fixtures/home_avatar_settings_interaction'
UI = PANEL / 'original/HomeSidePanelAvatarUi.kt'
RUNTIME = PANEL / 'HomeSidePanelRuntime.kt'
DRAWER = PANEL / 'HomeSidePanelDrawer.kt'
HOST = PANEL / 'HomeSidePanelHost.kt'
SESSION = PANEL / 'original/OriginalHomeSidePanelSession.kt'
OWNER = MAIN / 'ui/miuix/MiuixSettingsPagePart22.kt'
STATE = PANEL / 'original/HomeSidePanelState.kt'
CONFIG = [PANEL / f'{name}.kt' for name in ('HomeAvatarPreferences', 'AvatarEffectOptions', 'HomeSidePanelSettings')]
CONFIG += [MAIN / name for name in ('preferences/HchatStorage.kt', 'preferences/ConversationGroupingExclusion.kt',
    'hooks/items/backgroundbeauty/BackgroundBeautySettings.kt', 'hooks/items/antirecall/DynamicRecallGradient.kt')]
INPUTS = [UI, RUNTIME, DRAWER, HOST, SESSION, OWNER, STATE, *CONFIG]
PRELUDE = '''package t.mma.hooks.items.homesidepanel.original
import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt
import t.mma.R
import t.mma.hooks.items.homesidepanel.HomeAvatarPreferences
import t.mma.hooks.items.homesidepanel.HomeSidePanelSettings
import t.mma.hooks.items.homesidepanel.AvatarEffectOptions
'''


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def hashes(paths):
    return {str(path.relative_to(ROOT)): digest(path) for path in paths}


def declaration(text, marker):
    return sdk.declaration(text, marker)


def settings(text):
    return PRELUDE + '@Composable\n' + declaration(text, 'internal fun HomeSidePanelAvatarSettings()') + '\n'


def focus_bridge():
    runtime = RUNTIME.read_text(encoding='utf-8')
    session = SESSION.read_text(encoding='utf-8')
    owner = OWNER.read_text(encoding='utf-8')
    callback = declaration(runtime, 'hook(launcher, "onWindowFocusChanged",')
    callback = callback[callback.index('{') + 1:-1]
    methods = {
        'windowFocusCallback': callback,
        'pauseEffect': declaration(runtime, 'fun pauseEffect()'),
        'resumeEffect': declaration(runtime, 'fun resumeEffect()'),
        'drawerSetActive': declaration(DRAWER.read_text(encoding='utf-8'), 'fun setActive(active: Boolean)'),
        'hostSetActive': declaration(HOST.read_text(encoding='utf-8'), 'fun setActive(value: Boolean)'),
        'sessionSetActive': declaration(session, 'override fun setActive(active: Boolean)').removeprefix('override '),
        'ownerSetActive': declaration(owner, 'fun setActive(active: Boolean)'),
        'consumeSettingsBack': declaration(STATE.read_text(encoding='utf-8'), 'fun consumeSettingsBack(): Boolean'),
    }
    source = '''package interaction
class Activity
class HookParam(val thisObject: Any, val args: Array<Any>)
class Lifecycle { enum class State { CREATED, RESUMED, DESTROYED } }
class Registry(var currentState: Lifecycle.State = Lifecycle.State.RESUMED)
class Owner { val lifecycleRegistry = Registry()
''' + methods['ownerSetActive'] + '''
}
class ActivePort { private var active = true; fun setActive(value: Boolean) { active = value } }
class Content(val owner: Owner) {
 var disposed = false; var contentActive = true
 val avatarEffects = ActivePort(); val bridge = ActivePort()
''' + methods['sessionSetActive'] + '''
}
class Host(val session: Content?) { private var active = true
''' + methods['hostSetActive'] + '''
}
class Drawer(val content: Host) { private var active = true; var closing = false
''' + methods['drawerSetActive'] + '''
}
class StopPort { fun stop() {} }
class Session(val drawer: Drawer) {
 var originalToolbar: ActivePort? = null; var effectPaused = false; var avatarEffect: StopPort? = null
 fun refresh() {}; fun refreshEffect() {}
''' + methods['pauseEffect'] + '\n' + methods['resumeEffect'] + '''
}
class FocusRuntime(val sessions: MutableMap<Activity, Session>) {
 fun attach(activity: Activity) {}
 fun windowFocus(param: HookParam) { val callback: (HookParam) -> Unit = {
''' + callback + '''
 }; callback(param) }
}
sealed interface HomeSidePanelRoute {
 data object Home : HomeSidePanelRoute; data object PanelSettings : HomeSidePanelRoute
 data object EditHome : HomeSidePanelRoute; data object AddCard : HomeSidePanelRoute
 class DateTimeSettings : HomeSidePanelRoute; class WeatherSettings : HomeSidePanelRoute
 class WalletSettings : HomeSidePanelRoute; class HitokotoSettings : HomeSidePanelRoute
 class AddAction : HomeSidePanelRoute
}
class RouteState(var route: HomeSidePanelRoute = HomeSidePanelRoute.PanelSettings)
class RouteSignal(val value: RouteState = RouteState())
class BackRoute {
 var inputBlocked = false; val _uiState = RouteSignal()
 fun setRoute(route: HomeSidePanelRoute) { _uiState.value.route = route }
 fun discardEditing() {}; fun requireEditing() {}
''' + methods['consumeSettingsBack'] + '\n}\n'
    return source, methods


def run(work, mutants, baseline):
    work = work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    before = hashes(INPUTS)
    libs, java = toolchain()
    std = next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
    snapshot = work / 'snapshot'
    snapshot.mkdir(exist_ok=True)
    config = []
    for path in CONFIG:
        target = snapshot / path.name
        target.write_bytes(path.read_bytes())
        config.append(target)
    fixtures = []
    for path in sorted(FIXTURE.glob('*.kt')):
        target = snapshot / path.name
        target.write_bytes(path.read_bytes())
        fixtures.append(target)
    rnames = [node.attrib['name'] for node in ET.parse(ROOT / 'app/src/main/res/values/home_avatar.xml').getroot()]
    resource = snapshot / 'R.kt'
    resource.write_text('package t.mma\nobject R { object string {\n' + '\n'.join(
        f'const val {name} = {index + 1}' for index, name in enumerate(rnames)) + '\n} }\n', encoding='utf-8')
    resource_port = snapshot / 'Resources.kt'
    resource_port.write_text('package androidx.compose.ui.res\nfun stringResource(id: Int, vararg args: Any) = "resource:$id"\n', encoding='utf-8')
    focus = snapshot / 'FocusBridge.kt'
    bridge, methods = focus_bridge()
    focus.write_text(bridge, encoding='utf-8')
    production = settings(UI.read_text(encoding='utf-8'))

    def compile_variant(name, body):
        directory = work / name
        directory.mkdir(exist_ok=True)
        ui = directory / 'SettingsContent.kt'
        ui.write_text(body, encoding='utf-8')
        classes = directory / 'classes'
        arguments = ['-nowarn', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', str(std),
                     '-d', str(classes), *map(str, [ui, resource, resource_port, focus, *config, *fixtures])]
        argfile = directory / 'compile.args'
        argfile.write_text('\n'.join(sdk.panel.quoted_argument(arg) for arg in arguments), encoding='utf-8')
        result = subprocess.run([java, '-Xmx512m', '-cp', str(libs / '*'),
            'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '@' + str(argfile)], capture_output=True, text=True,
            encoding='utf-8', errors='replace', timeout=150)
        (directory / 'compile.log').write_text(result.stdout + result.stderr, encoding='utf-8')
        assert result.returncode == 0, (name, result.stdout, result.stderr)
        return classes

    def execute(name, body, marker=None):
        classes = compile_variant(name, body)
        directory = work / name
        result = subprocess.run([java, '-cp', os.pathsep.join(map(str, [classes, std])),
            'interaction.ChecksKt', str(directory / 'data')], capture_output=True, text=True,
            encoding='utf-8', errors='replace', timeout=40)
        output = result.stdout + result.stderr
        (directory / 'runtime.log').write_text(output, encoding='utf-8')
        print(output, end='', flush=True)
        if marker:
            assert result.returncode == 42 and 'INTERACTION_ASSERT42: ' + marker in output, (name, result.returncode, output)
        else:
            assert result.returncode == 0 and 'PASS AVATAR_SETTINGS_INTERACTION ' in output, (name, result.returncode, output)
        return {'exit': result.returncode, 'output': output}

    outputs = {}
    if baseline:
        outputs['explicit-before'] = execute('explicit-before', settings(baseline.read_text(encoding='utf-8')), 'MENU_OPEN_FOCUS_PROGRESS')
    outputs['production'] = execute('production', production)
    rejected = []
    if mutants:
        mutations = [
            ('focusable-popup', 'PopupProperties(focusable = false)', 'PopupProperties(focusable = true)', 'MENU_OPEN_FOCUS_PROGRESS'),
            ('dismiss-noop', 'onDismissRequest = { expanded = false }', 'onDismissRequest = { }', 'OUTSIDE_DISMISS_PROGRESS'),
            ('persist-before-close', 'expanded = false; HomeAvatarPreferences.setMode(context, mode)',
                'HomeAvatarPreferences.setMode(context, mode); expanded = false', 'CLOSE_BEFORE_SYNCHRONOUS_PREFS'),
            ('wrong-mode-id', 'HomeAvatarPreferences.setMode(context, mode)',
                'HomeAvatarPreferences.setMode(context, "off")', 'SELECTED_MODE_IS_PERSISTED'),
            ('eager-slider-write', 'onValueChange = { size = it }',
                'onValueChange = { size = it; HomeAvatarPreferences.setSizeScale(context, size) }', 'SLIDER_DRAG_DEFERS_PERSISTENCE'),
            ('missing-listener-cleanup', 'home.unregisterOnSharedPreferenceChangeListener(listener)',
                'Unit', 'DISPOSE_UNREGISTERS_BOTH_LISTENERS'),
        ]
        for name, old, new, marker in mutations:
            assert production.count(old) == 1, (name, production.count(old))
            outputs[name] = execute(name, production.replace(old, new), marker)
            rejected.append(name)
            print('PASS rejected compiled avatar-settings interaction mutant: ' + name, flush=True)

    # Independent API compilation: original function body, actual Android and Compose libraries.
    sdk_work = work / 'sdk37'
    sdk_work.mkdir(exist_ok=True)
    deps = Path(os.environ.get('WEKIT_PANEL_TEST_DEPS', TOOLS / 'wekit-panel-regression'))
    runtime, cp, plugins = sdk.dependencies(deps)
    android = sdk.sdk_path()
    ui = sdk_work / 'SettingsContent.kt'
    ui.write_text(production, encoding='utf-8')
    store = sdk_work / 'Storage.kt'
    store.write_text('package t.mma.preferences\nobject HchatStorage { fun preferences(context:android.content.Context,name:String):android.content.SharedPreferences = error("SDK-only IO port") }\n', encoding='utf-8')
    sdk_sources = [ui, resource, store, *[path for path in config if path.name not in ('HchatStorage.kt', 'ConversationGroupingExclusion.kt')]]
    sdk.compile_kotlin(sdk_work, 'actual-compose-api', sdk_sources, [android, *cp], runtime, plugins)
    assert before == hashes(INPUTS), 'Production inputs changed during execution; rerun on stable checkout'
    report = {'passed': True, 'production_sha256': before, 'fixture_sha256': hashes(sorted(FIXTURE.glob('*.kt'))),
        'verbatim_focus_methods': methods, 'outputs': outputs, 'mutants': rejected,
        'explicit_baseline': str(baseline.resolve()) if baseline else None,
        'baseline_sha256': digest(baseline) if baseline else None,
        'android_sdk': str(android), 'android_sdk_sha256': digest(android),
        'sdk37_compose_api_compiled': True, 'nativeFocusInput': False,
        'boundaries': ['Executable explicit focus handoff/frame transport, not native Android focus input or a device ANR stack.',
            'Complete production settings composable/full preferences/HchatStorage; UI/remember/native FastKV ports are explicit.',
            'Production focus hook/pause/host/drawer/session/owner/back declarations are extracted verbatim; override is removed only for wrapper.',
            'Synchronous listener delivery is preserved. No Gradle, network, Git or release operations.']}
    (work / 'summary.json').write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print('PASS avatar settings SDK37 real Compose API; native-focus-input remains unexercised', flush=True)
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--work-dir', type=Path)
    parser.add_argument('--mutants', action='store_true')
    parser.add_argument('--baseline-ui', type=Path, help='Explicit historical single UI source; expect focus-handoff business failure42')
    args = parser.parse_args()
    if args.work_dir:
        run(args.work_dir, args.mutants, args.baseline_ui)
    else:
        with tempfile.TemporaryDirectory(prefix='avatar-interaction-', dir=os.environ.get('HCHAT_TEST_TMP')) as directory:
            run(Path(directory), args.mutants, args.baseline_ui)


if __name__ == '__main__':
    main()
