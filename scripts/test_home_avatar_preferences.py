#!/usr/bin/env python3
"""Execute full avatar preferences/options/geometry and real storage/ZIP archive.

Android/FastKV IO are typed observable ports; settings and archive models are never
copied. A separate JVM reloads persisted preferences. Compile the real configuration
closure against installed Android36/37; --mutants additionally rejects six
successfully compiled regressions by dedicated behavior assertion / JVM exit42.
No Gradle, network, device, Compose renderer or native FastKV execution is claimed.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
from zipfile import ZipFile

from test_home_side_panel_sdk import MAIN, PANEL, ROOT, TOOLS, toolchain

FIXTURE = ROOT / 'scripts/fixtures/home_avatar_preferences'
LEGACY_UI = MAIN / 'ui/miuix/MiuixSettingsPagePart10.kt'
SUPPORTS = PANEL / 'original/OriginalHomeSidePanelSettings.kt'
CONFIGURATION = [PANEL / f'{name}.kt' for name in (
    'HomeAvatarPreferences', 'HomeAvatarHeaderGeometry', 'AvatarEffectOptions', 'HomeSidePanelSettings')]
CONFIGURATION += [MAIN / name for name in (
    'hooks/items/backgroundbeauty/BackgroundBeautySettings.kt',
    'hooks/items/antirecall/DynamicRecallGradient.kt')]
SOURCES = [*CONFIGURATION, *[MAIN / name for name in (
    'preferences/HchatStorage.kt', 'preferences/ConversationGroupingExclusion.kt',
    'ui/miuix/HchatConfigBackup.kt')]]
INPUTS = [*SOURCES, LEGACY_UI, SUPPORTS]


def hashes(paths):
    return {path.relative_to(ROOT).as_posix(): hashlib.sha256(path.read_bytes()).hexdigest() for path in paths}


def lambda_body(text, marker, callback_marker):
    start = text.index(marker)
    opening = text.index(callback_marker, start) + len(callback_marker) - 1
    assert text[opening] == '{'
    depth = 1
    position = opening + 1
    while depth:
        if text[position] == '{':
            depth += 1
        elif text[position] == '}':
            depth -= 1
        position += 1
    return text[opening + 1:position - 1]


def legacy_callbacks_source(ui, supports):
    begin = supports.index('    fun supports(context: Context): Boolean = runCatching {')
    end = supports.index('}.getOrDefault(false)', begin) + len('}.getOrDefault(false)')
    support_source = ('package t.mma.hooks.items.homesidepanel.original\nimport android.content.Context\n'
                      'internal object OriginalHomeSidePanelSettings {\n' + supports[begin:end] + '\n}\n')
    blocks = {
        'effect': lambda_body(ui, 'SwitchRow(avatarEffect,', 'onCheckedChange = {'),
        'lightning': lambda_body(ui, 'SwitchRow(avatarLightning,', 'onCheckedChange = {'),
        'speed': lambda_body(ui, 'item { speedControl("动画周期", avatarSpeed)', 'speedControl("动画周期", avatarSpeed) {'),
    }
    source = ('package t.mma.hooks.items.homesidepanel\nimport android.content.Context\n'
              'import t.mma.hooks.items.backgroundbeauty.BackgroundBeautySettings\n'
              'import t.mma.hooks.items.homesidepanel.original.OriginalHomeSidePanelSettings\n'
              'class LegacyAvatarCallbacks(private val context: Context) {\n'
              'private val sp = HomeAvatarPreferences.legacyPreferences(context)\n'
              'var avatarEffect = sp.getBoolean(BackgroundBeautySettings.KEY_AVATAR_EFFECT, false)\n'
              'var avatarLightning = sp.getBoolean(BackgroundBeautySettings.KEY_AVATAR_LIGHTNING, false)\n'
              'var avatarSpeed = sp.getInt(BackgroundBeautySettings.KEY_AVATAR_SPEED, 2400)\n')
    for name, block in blocks.items():
        kind = 'Int' if name == 'speed' else 'Boolean'
        source += f'fun {name}(value: {kind}) {{ val callback: ({kind}) -> Unit = {{\n' + block + '\n}; callback(value) }\n'
    return source + '\n}\n', support_source, blocks


def json_jar():
    if os.environ.get('JSON_JAR'):
        path = Path(os.environ['JSON_JAR'])
        assert path.is_file(), f'Explicit JSON_JAR missing: {path}'
        return path
    candidates = [TOOLS / 'wekit-panel-regression/json-20240303.jar', Path('/tmp/backup-json.jar')]
    if os.environ.get('MONET_TEST_DEPS'):
        candidates.append(Path(os.environ['MONET_TEST_DEPS']) / 'json-20240303.jar')
    for path in candidates:
        if path.is_file():
            return path
    raise FileNotFoundError('Supply existing org.json:json:20240303 via JSON_JAR; no download performed')


def sdk_jars():
    explicit = os.environ.get('WEKIT_PANEL_ANDROID_JAR') or os.environ.get('ANDROID_JAR')
    if explicit:
        path = Path(explicit)
        assert path.is_file(), f'Explicit Android SDK missing: {path}'
        return {path.parent.name: path}
    candidates = []
    for value in (os.environ.get('ANDROID_HOME'), os.environ.get('ANDROID_SDK_ROOT'), str(TOOLS / 'android-sdk')):
        if value:
            candidates += list((Path(value) / 'platforms').glob('*/android.jar'))
    found = {}
    for path in candidates:
        if path.parent.name.startswith(('android-36', 'android-37')):
            found[path.parent.name] = path
    if not found:
        raise FileNotFoundError('Supply installed Android36/37 with ANDROID_HOME or ANDROID_JAR')
    return dict(sorted(found.items()))


def run(work: Path, *, mutants: bool):
    work = work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    libs, java = toolchain()
    standard = next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
    json_library = json_jar()
    before = hashes(INPUTS)
    snapshot = work / 'snapshot'
    snapshot.mkdir(exist_ok=True)
    production = {}
    adaptations = {}
    for source in SOURCES:
        raw = source.read_bytes()
        assert hashlib.sha256(raw).hexdigest() == before[source.relative_to(ROOT).as_posix()], 'Production changed while snapshotting inputs'
        if source.name == 'HchatConfigBackup.kt' and os.name == 'nt':
            # Same three host separator adapters as scripts/tests/config_backup/archive.py.
            # Android production is POSIX; archive logic/settings stay unchanged.
            replacements = {
                'rootDir.canonicalPath + "/" + path': 'rootDir.canonicalPath + File.separator + path.replace(\'/\', File.separatorChar)',
                'root.canonicalPath + "/" + relative': 'root.canonicalPath + File.separator + relative.replace(\'/\', File.separatorChar)',
                'value.startsWith("$oldRoot/")': 'value.startsWith(oldRoot + File.separator)',
            }
            text = raw.decode('utf-8')
            for old, new in replacements.items():
                assert text.count(old) == 1, old
                text = text.replace(old, new)
            raw = text.encode('utf-8')
            adaptations[source.name] = replacements
        target = snapshot / source.name
        target.write_bytes(raw)
        production[source.name] = target
    fixtures = []
    for source in sorted(FIXTURE.glob('*.kt')):
        target = snapshot / source.name
        target.write_bytes(source.read_bytes())
        fixtures.append(target)
    ui_text = LEGACY_UI.read_text(encoding='utf-8')
    supports_text = SUPPORTS.read_text(encoding='utf-8')
    callbacks, supports, extracted_blocks = legacy_callbacks_source(ui_text, supports_text)
    assert before == hashes(INPUTS), 'Production changed while extracting callbacks'
    for name, content in [('LegacyAvatarCallbacks.kt', callbacks), ('OriginalSettingsSupport.kt', supports)]:
        target = snapshot / name
        target.write_text(content, encoding='utf-8')
        production[name] = target

    def compile_sources(label, sources, classpath):
        folder = work / label
        folder.mkdir(exist_ok=True)
        classes = folder / 'classes'
        arguments = ['-nowarn', '-no-stdlib', '-no-reflect', '-jvm-target', '17',
                     '-classpath', os.pathsep.join(map(str, [standard, *classpath])),
                     '-d', str(classes), *map(str, sources)]
        argfile = folder / 'compile.args'
        argfile.write_text('\n'.join('"' + arg.replace('\\', '/').replace('"', '\\"') + '"' for arg in arguments), encoding='utf-8')
        command = [java, '-Xmx512m', '-cp', str(libs / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '@' + str(argfile)]
        result = subprocess.run(command, capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=150)
        (folder / 'compile.log').write_text(result.stdout + result.stderr, encoding='utf-8')
        assert result.returncode == 0, f'{label} compilation failed: {folder / "compile.log"}\n{result.stdout}{result.stderr}'
        return classes

    outputs = {}
    data = Path(tempfile.mkdtemp(prefix='data-', dir=work))
    classes = compile_sources('production', [*production.values(), *fixtures], [json_library])
    for label, args in [('behavior', []), ('restart', ['restart'])]:
        result = subprocess.run([java, '-cp', os.pathsep.join(map(str, [classes, standard, json_library])),
            't.mma.hooks.items.homesidepanel.ChecksKt', str(data), *args],
            capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=40)
        output = result.stdout + result.stderr
        (work / 'production' / f'{label}.log').write_text(output, encoding='utf-8')
        print(output, end='', flush=True)
        assert result.returncode == 0 and 'PASS real avatar preferences/geometry assertions=' in output, (label, result.returncode, output)
        outputs[label] = output

    sdk_results = {}
    for label, android in sdk_jars().items():
        with ZipFile(android) as archive:
            archive.getinfo('android/content/SharedPreferences.class')
            archive.getinfo('android/os/Build$VERSION_CODES_FULL.class')
        folder = work / label
        folder.mkdir(exist_ok=True)
        port = folder / 'Storage.kt'
        port.write_text('package t.mma.preferences\nobject HchatStorage {\n'
                        'fun preferences(context:android.content.Context,name:String):android.content.SharedPreferences = error("project storage port")\n}\n', encoding='utf-8')
        sdk_classes = compile_sources(label, [*[production[path.name] for path in CONFIGURATION], port,
            production['LegacyAvatarCallbacks.kt'], production['OriginalSettingsSupport.kt']], [android])
        for name in ('HomeAvatarPreferences', 'HomeAvatarHeaderGeometry', 'AvatarEffectOptions', 'HomeAvatarAppearance'):
            assert (sdk_classes / 't/mma/hooks/items/homesidepanel' / f'{name}.class').is_file(), name
        sdk_results[label] = {'jar': str(android), 'sha256': hashlib.sha256(android.read_bytes()).hexdigest()}
        print(f'PASS {label} full production avatar preferences/options/geometry + real settings SDK compile', flush=True)

    rejected = []
    if mutants:
        mutations = {
            'explicit-off-lost': ('HomeAvatarPreferences.kt', 'normalizeMode(home.getString(KEY_MODE, MODE_OFF))', 'legacyMode',
                                  'explicit off wins over legacy enabled and lightning switches'),
            'geometry-right-overlap': ('HomeAvatarHeaderGeometry.kt',
                'requested.coerceAtLeast(0).coerceAtMost((available - minimumWidth).coerceAtLeast(0))',
                'requested.coerceAtLeast(0)', 'pure geometry case'),
            'geometry-fixed-minimum': ('HomeAvatarHeaderGeometry.kt',
                'return kotlin.math.ceil(maxOf(52f, 32f + 18f * scale + halo + 2f) * density.toDouble()).toInt()',
                'return kotlin.math.ceil(52.0 * density).toInt()', 'high size/stroke minimum has fixed independent pixel expectation'),
            'geometry-unfitted-request': ('HomeAvatarHeaderGeometry.kt',
                'val fitted = minOf(requested, (radius - halo) / 18f)',
                'val fitted = requested', '56dp home host has independent per-mode height cap'),
            'legacy-mode-desync': ('HomeAvatarPreferences.kt',
                'value == AvatarEffectOptions.MODE_FLOW)', 'false)', 'mode setter keeps old two-switch renderer synchronized'),
            'legacy-callback-period-lost': ('LegacyAvatarCallbacks.kt',
                'remove(HomeAvatarPreferences.KEY_PERIOD)', 'remove("unrelated")', 'exact3220 old speed callback must clear explicit period'),
        }
        for label, (name, old, new, marker) in mutations.items():
            body = production[name].read_text(encoding='utf-8')
            assert body.count(old) == 1, (label, body.count(old))
            folder = work / label
            folder.mkdir(exist_ok=True)
            mutant = folder / name
            mutant.write_text(body.replace(old, new), encoding='utf-8')
            compiled = compile_sources(label, [*[mutant if item.name == name else item for item in production.values()], *fixtures], [json_library])
            mutant_data = Path(tempfile.mkdtemp(prefix='data-', dir=folder))
            result = subprocess.run([java, '-cp', os.pathsep.join(map(str, [compiled, standard, json_library])),
                't.mma.hooks.items.homesidepanel.ChecksKt', str(mutant_data)],
                capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=40)
            output = result.stdout + result.stderr
            (folder / 'runtime.log').write_text(output, encoding='utf-8')
            assert result.returncode == 42 and f'BEHAVIOR_ASSERTION: {marker}' in output, (label, result.returncode, output)
            print(f'PASS rejected compiled avatar preference/geometry mutant: {label}', flush=True)
            rejected.append(label)

    assert before == hashes(INPUTS), 'Production inputs changed during execution; rerun frozen snapshot'
    report = {'production_sha256': before, 'fixture_sha256': hashes(sorted(FIXTURE.glob('*.kt'))),
              'compiled_snapshot_sha256': {path.name: hashlib.sha256(path.read_bytes()).hexdigest() for path in (*production.values(), *fixtures)},
              'dependency_sha256': {path.name: hashlib.sha256(path.read_bytes()).hexdigest() for path in (standard, json_library)},
              'android_sdk': sdk_results, 'outputs': outputs, 'mutants': rejected, 'windows_archive_adaptations': adaptations, 'data_directory': str(data),
              'verbatim_part10_callbacks': extracted_blocks,
              'boundaries': 'Real full preferences/options/geometry/HomeSettings/BackgroundSettings/Gradient + HchatStorage/Exclusion/HchatConfigBackup; typed Android/FastKV/Color ports, three Windows-only POSIX separator adapters; separate JVM persistence reload; installed real Android SDK configuration closure; no device/Compose/native FastKV'}
    (work / 'summary.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--work-dir', type=Path)
    parser.add_argument('--mutants', action='store_true')
    args = parser.parse_args()
    if args.work_dir:
        run(args.work_dir, mutants=args.mutants)
    else:
        parent = Path(os.environ.get('HCHAT_TEST_TMP', tempfile.gettempdir()))
        parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(prefix='avatar-prefs-', dir=parent) as directory:
            run(Path(directory), mutants=args.mutants)


if __name__ == '__main__':
    main()
