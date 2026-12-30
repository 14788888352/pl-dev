#!/usr/bin/env python3
"""Original switch-branch fidelity, route behavior and offline SDK37 function-closure compile."""
from __future__ import annotations
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile

import test_wekit_panel_original as panel

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / 'app/src/main/java/t/mma'
UI = MAIN / 'ui/miuix'
ORIGINAL = MAIN / 'hooks/items/homesidepanel/original'
FIXTURES = ROOT / 'scripts/fixtures/wekit_panel_settings'


def declaration(text: str, marker: str) -> str:
    start = text.index(marker)
    opening = text.index('{', start)
    # Kotlin braces inside quoted strings/comments are balanced in the selected production declarations.
    depth = 1
    cursor = opening + 1
    while depth:
        depth += (text[cursor] == '{') - (text[cursor] == '}')
        cursor += 1
    if text[cursor:].startswith('.getOrDefault(false)'):
        cursor += len('.getOrDefault(false)')
    return text[start:cursor]


def source(name: str) -> str:
    return (UI / name).read_text(encoding='utf-8')


def fidelity(reference: Path | None) -> dict:
    manifest = json.loads((FIXTURES / 'sources.json').read_text(encoding='utf-8'))
    assert manifest['schema'] == 1 and manifest['upstream'] == panel.UPSTREAM
    target = (ORIGINAL / 'settings/OriginalSwitchFeatureRow.kt').read_text(encoding='utf-8')
    actual = target[target.index('    SwitchWidget(') + 4:target.rindex('\n}')]
    digest = hashlib.sha256(actual.encode()).hexdigest()
    assert digest == manifest['normalized_sha256'], 'Original SwitchFeature branch drift'
    if reference is not None:
        raw = (reference / manifest['source']).read_bytes()
        assert hashlib.sha256(raw).hexdigest() == manifest['source_sha256'], 'Reference source snapshot drift'
        upstream = raw.decode('utf-8')
        branch = upstream.split('is SwitchFeature -> ', 1)[1].split('\n    }', 1)[0]
        expected = '\n'.join(line[4:] if line.startswith('    ') else line for line in branch.splitlines())
        assert actual == expected, 'Original SwitchFeature branch differs from reference'
    assert 'onClick =' not in actual and 'trailingDivider =' not in actual
    adapter = (ORIGINAL / 'OriginalHomeSidePanelSettings.kt').read_text(encoding='utf-8')
    assert adapter.count('.putBoolean(') == 1
    assert '.putBoolean(HomeSidePanelSettings.KEY_ENABLE, enabled)' in adapter
    assert 'registerOnSharedPreferenceChangeListener(listener)' in adapter
    assert 'unregisterOnSharedPreferenceChangeListener(listener)' in adapter
    assert adapter.count('LaunchedEffect(focus) { if (focus) bringIntoView.bringIntoView() }') == 1
    assert 'fun Row(context: Context, focus: Boolean = false)' in adapter
    route = declaration(source('MiuixSettingsPagePart02.kt'), 'internal fun normalizeOriginalPanelRoute(')
    assert 'toggle(' not in route and 'setEnabled(' not in route
    shell = source('MiuixSettingsPage.kt')
    assert 'mutableStateOf(normalizeOriginalPanelRoute(activity,' in shell
    assert 'else detailPage.value = normalizeOriginalPanelRoute(activity, target)' in shell
    fallback = source('MiuixSettingsPagePart03.kt').split('HomeSidePanelFeature.ID -> {', 1)[1].split('MonetEngineFeature.ID', 1)[0]
    assert 'LaunchedEffect(provider.featureId()) { onBack() }' in fallback
    assert 'else HomeSidePanelMiuixPage(context, provider, onBack)' in fallback
    assert 'toggle(' not in fallback
    groups = source('MiuixSettingsPagePart02.kt')
    beautify = groups.split('title = "美化",', 1)[1].split('FeatureGroupEntry(', 1)[0]
    assert 't.mma.hooks.items.homesidepanel.HomeSidePanelFeature.ID' in beautify
    assert 'currentGroup.focusFeatureId)' in groups
    return {'switchBranchSha256': digest, 'upstream': manifest['upstream'],
            'sourceSha256': manifest['source_sha256'], 'referenceChecked': reference is not None}


def sdk_path() -> Path:
    return Path(os.environ.get('WEKIT_PANEL_ANDROID_JAR', os.environ.get('ANDROID_JAR',
        panel.TOOLS / 'android-sdk/platforms/android-37.0/android.jar')))


def miuix_dependency(work: Path) -> Path:
    """Offline only: consume the existing Monet preparer's cache or explicit MIUIX_JAR."""
    record = json.loads((FIXTURES / 'sources.json').read_text(encoding='utf-8'))['miuix']
    configured = os.environ.get('MIUIX_JAR')
    folders = [Path(os.environ.get('MONET_TEST_DEPS', '/tmp/hchat-monet-regression'))]
    candidates = [Path(configured)] if configured else []
    for folder in folders:
        candidates.extend((folder / 'miuix-android-0.8.8.jar', folder / record['filename']))
    artifact = next((path for path in candidates if path.is_file()), None)
    if artifact is None:
        raise RuntimeError('Prepare Monet regression dependencies in MONET_TEST_DEPS or set MIUIX_JAR; no download is performed')
    raw = artifact.read_bytes()
    if artifact.suffix == '.aar':
        assert hashlib.sha256(raw).hexdigest() == record['sha256'], 'Miuix AAR hash mismatch'
        with zipfile.ZipFile(artifact) as archive: raw = archive.read('classes.jar')
    assert hashlib.sha256(raw).hexdigest() == record['classes_sha256'], 'Miuix classes hash mismatch'
    result = work / 'miuix.jar'
    result.write_bytes(raw)
    return result


def dependencies(folder: Path):
    records = panel.dependencies.verify(folder)
    runtime = [panel.classpath_file(folder, item) for item in records if item['role'] != 'plugin']
    cp = [panel.classpath_file(folder, item) for item in records if item['role'] == 'classpath']
    plugins = [folder / item['filename'] for item in records if item['role'] == 'plugin']
    return runtime, cp, plugins


def compile_kotlin(work: Path, name: str, sources: list[Path], cp: list[Path], runtime: list[Path], plugins: list[Path]):
    classes = work / name
    args = ['-no-stdlib', '-no-reflect', '-jvm-target', '17', '-module-name', name,
            *(f'-Xplugin={path}' for path in plugins), f'-Xfriend-paths={work / "classes"}', '-classpath', os.pathsep.join(map(str, cp)),
            '-d', classes, *sources]
    argfile = work / (name + '.args')
    argfile.write_text('\n'.join(map(panel.quoted_argument, args)), encoding='utf-8')
    result = subprocess.run([panel.java_executable(), '-Xmx1536m', '-cp', os.pathsep.join(map(str, runtime)),
        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '@' + str(argfile)], cwd=ROOT, timeout=240,
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding='utf-8', errors='replace')
    (work / (name + '.log')).write_text(result.stdout, encoding='utf-8')
    print(result.stdout, end='')
    assert result.returncode == 0, name + ' compilation failed'
    return classes


def sdk(work: Path, deps: Path):
    manifest = panel.fidelity(None)
    production = panel.production_sources()
    refs = panel.resource_ids(production, manifest, None)
    panel.compile_sdk(deps, sdk_path(), production, refs, work)
    # Complete changed list/search/category/normalization declarations; existing unrelated UI is explicit fixture boundary.
    prelude = '''package t.mma.ui.miuix
import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import t.mma.ui.FeatureSettingsProvider
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
@Composable fun SettingsCard(content: @Composable () -> Unit) { content() }
@Composable fun EmptyText(text: String) {}
@Composable fun InsetDivider() {}
@Composable fun FeatureRow(provider: FeatureSettingsProvider, onClick: () -> Unit) {}
@Composable fun FeatureSearchResultRow(result: FeatureSearchResult, onClick: () -> Unit) {}
@Composable fun BottomActionBar(text: String, onClick: () -> Unit) {}
@Composable fun PageScaffold(title: String, largeTitle: String, scrollBehavior: top.yukonga.miuix.kmp.basic.ScrollBehavior,
 bottomBar: @Composable () -> Unit, content: @Composable (PaddingValues) -> Unit) {}
object ConversationGroupFeature { const val ID = "conversation_group" }
fun refreshedFeatureGroup(group: FeatureGroupEntry) = group
object UIRegistry { fun get() = this; fun getAllProviders(): List<FeatureSettingsProvider> = TODO() }
fun practicalFeatureGroups(a: List<FeatureSettingsProvider>, b: List<FeatureSettingsProvider>): List<FeatureGroupEntry> = TODO()
data class FeatureGroupEntry(val title: String, val providers: List<FeatureSettingsProvider>, val focusFeatureId: String? = null)
data class FeatureSearchResult(val provider: FeatureSettingsProvider, val group: FeatureGroupEntry?, val summary: String)
sealed class DetailPage { data class Feature(val provider: FeatureSettingsProvider): DetailPage(); data class FeatureGroup(val group: FeatureGroupEntry): DetailPage() }
'''
    functions = [('@Composable\n' + declaration(source('MiuixSettingsPagePart14.kt'), 'internal fun FeatureListCard(')),
                 ('@Composable\n' + declaration(source('MiuixSettingsPagePart02.kt'), 'internal fun FeatureSearchResultCard(')),
                 ('@Composable\n' + declaration(source('MiuixSettingsPagePart02.kt'), 'internal fun FeatureGroupSettingsPage(')),
                 declaration(source('MiuixSettingsPagePart02.kt'), 'internal fun normalizeOriginalPanelRoute(')]
    target = work / 'SettingsCallerClosure.kt'
    target.write_text(prelude + '\n'.join(functions), encoding='utf-8')
    runtime, cp, plugins = dependencies(deps)
    cp = [sdk_path(), *cp]
    # Compile production adapter in the same module as its internal callers; use compiled panel for frozen widgets/theme.
    cp.append(work / 'classes')
    cp.append(miuix_dependency(work))
    compile_kotlin(work, 'settings-callers', [target, MAIN / 'ui/FeatureSettingsProvider.kt',
        ORIGINAL / 'OriginalHomeSidePanelSettings.kt', ORIGINAL / 'settings/OriginalSwitchFeatureRow.kt',
        ORIGINAL / 'HomeSidePanelTheme.kt'], cp, runtime, plugins)
    return {'sdk': 37, 'completeModifiedCallerFunctions': 4, 'fullHchatSettingsPageCompiled': False}


def behavior(work: Path, deps: Path):
    adapter = (ORIGINAL / 'OriginalHomeSidePanelSettings.kt').read_text(encoding='utf-8')
    route = declaration(source('MiuixSettingsPagePart02.kt'), 'internal fun normalizeOriginalPanelRoute(')
    segments = declaration(adapter, 'fun <T> segments(')
    # The real routing function runs unchanged; Android and registry are observable boundary fixtures.
    files = {
      'Context.kt': '''package android.content
class Info(val versionName: String, val versionCode: Int)
class Manager(private val context: Context) { fun getPackageInfo(name: String, flags: Int) = Info(context.version, context.code.toInt()) }
class Context(val version: String, val code: Long, val packageName: String = "com.tencent.mm") { val packageManager = Manager(this) }
''',
      'Provider.kt': (MAIN / 'ui/FeatureSettingsProvider.kt').read_text(encoding='utf-8'),
    }
    files['Original.kt'] = '''package t.mma.hooks.items.homesidepanel.original
import android.content.Context
object HomeSidePanelSettings {
 const val KEY_ENABLE = "enable"
 var value = false; var writes = 0
 fun preferences(context: Context) = this
 fun enabled(context: Context) = value
 fun edit() = this
 fun putBoolean(key: String, enabled: Boolean): HomeSidePanelSettings { check(key == KEY_ENABLE); value = enabled; writes++; return this }
 fun apply() {}
}
object OriginalHomeSidePanelSettings {
 fun handles(context: Context, featureId: String): Boolean = featureId == "home_side_panel" && supports(context)
''' + '\n'.join(declaration(adapter, marker) for marker in ('fun supports(', 'fun setEnabled(', 'fun toggle(')) + '''
}
'''
    files['Behavior.kt'] = '''package t.mma.ui.miuix
import android.content.Context
import t.mma.ui.FeatureSettingsProvider
data class Provider(val id: String): FeatureSettingsProvider { override fun featureId() = id; override fun title() = id; override fun subtitle() = ""; override fun category() = FeatureSettingsProvider.CATEGORY_PRACTICAL }
data class FeatureGroupEntry(val title: String, val providers: List<FeatureSettingsProvider>, val focusFeatureId: String? = null)
sealed class DetailPage { data class Feature(val provider: FeatureSettingsProvider): DetailPage(); data class FeatureGroup(val group: FeatureGroupEntry): DetailPage() }
object UIRegistry { val providers = listOf(Provider("a"), Provider("home_side_panel"), Provider("b")); fun get() = this; fun getAllProviders() = providers }
fun practicalFeatureGroups(a: List<FeatureSettingsProvider>, b: List<FeatureSettingsProvider>) = listOf(FeatureGroupEntry("美化", a))
''' + route + '\n' + segments + '''
fun main() {
 var checks = 0
 fun verify(value: Boolean) { check(value); checks++ }
 val original = Provider("home_side_panel")
 val target = DetailPage.Feature(original)
 val opened = normalizeOriginalPanelRoute(Context("8.0.80", 3220), target) as DetailPage.FeatureGroup
 verify(opened.group.title == "美化")
 verify(opened.group.focusFeatureId == "home_side_panel")
 verify(opened.group.providers.map { it.featureId() } == listOf("a", "home_side_panel", "b"))
 verify(t.mma.hooks.items.homesidepanel.original.HomeSidePanelSettings.writes == 0)
 val switch = t.mma.hooks.items.homesidepanel.original.OriginalHomeSidePanelSettings
 val preferences = t.mma.hooks.items.homesidepanel.original.HomeSidePanelSettings
 switch.toggle(Context("8.0.80", 3220))
 verify(preferences.writes == 1 && preferences.value)
 switch.toggle(Context("8.0.80", 3220))
 verify(preferences.writes == 2 && !preferences.value)
 switch.toggle(Context("8.0.80", 3219))
 switch.toggle(Context("8.0.79", 3220))
 switch.toggle(Context("8.0.80", 3220, "t.mma"))
 verify(preferences.writes == 2)
 verify(normalizeOriginalPanelRoute(Context("8.0.80", 3219), target) === target)
 verify(normalizeOriginalPanelRoute(Context("8.0.79", 3220), target) === target)
 val other = DetailPage.Feature(Provider("a"))
 verify(normalizeOriginalPanelRoute(Context("8.0.80", 3220), other) === other)
 verify(normalizeOriginalPanelRoute(Context("8.0.80", 3220), null) == null)
 for (items in listOf(emptyList(), listOf("a"), listOf("x"), listOf("a", "x", "b", "c", "x", "d"), listOf("x", "x"))) {
   val grouped = segments(items) { it == "x" }
   verify(grouped.flatten() == items)
   verify(grouped.none { it.isEmpty() })
   verify(grouped.all { run -> "x" !in run || run.size == 1 })
 }
 verify(segments(listOf("a", "b", "c")) { false } == listOf(listOf("a", "b", "c")))
 println("PASS production route/segments behavior checks=" + checks)
}
'''
    paths = []
    for name, body in files.items():
        path = work / name; path.write_text(body, encoding='utf-8'); paths.append(path)
    runtime, cp, _ = dependencies(deps)
    classes = compile_kotlin(work, 'settings-behavior', paths, cp, runtime, [])
    result = subprocess.run([panel.java_executable(), '-cp', os.pathsep.join(map(str, [classes, *cp])),
        't.mma.ui.miuix.BehaviorKt'], check=True, stdout=subprocess.PIPE, text=True, encoding='utf-8')
    print(result.stdout, end='')
    return result.stdout


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--reference', type=Path, help='optional local WeKit source root; frozen branch hash is always verified')
    parser.add_argument('--deps', type=Path, default=Path(os.environ.get('WEKIT_PANEL_TEST_DEPS', panel.TOOLS / 'wekit-panel-regression')))
    parser.add_argument('--work-dir', type=Path)
    parser.add_argument('--static-only', action='store_true')
    args = parser.parse_args()
    evidence = fidelity(args.reference)
    print('PASS exact original FeatureRow SwitchFeature branch and caller source contracts')
    if args.static_only: return
    if args.work_dir:
        args.work_dir.mkdir(parents=True, exist_ok=True)
        evidence['behavior'] = behavior(args.work_dir, args.deps)
        evidence.update(sdk(args.work_dir, args.deps))
        (args.work_dir / 'settings-evidence.json').write_text(json.dumps(evidence, indent=2), encoding='utf-8')
    else:
        with tempfile.TemporaryDirectory(prefix='wekit-settings-') as tmp:
            work = Path(tmp); behavior(work, args.deps); sdk(work, args.deps)

if __name__ == '__main__': main()
