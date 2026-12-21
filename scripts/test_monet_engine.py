"""1970 Monet integration contract and offline JVM/Android SDK regressions (no Gradle).

Provide JAVA_HOME, KOTLIN_LIB_DIR, ANDROID_JAR, JSON_JAR, ARSCLIB_JAR and
MONET_TEST_DEPS / MONET_ASSETS_DEPS as needed by the individual runners.
The optional --reference checkout compares binary resources with WeKit e09e52aa.
"""
import argparse
from pathlib import Path
import subprocess
import sys


ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / 'app/src/main/java/t/mma'
MONET = APP / 'hooks/items/monetengine'
UPSTREAM = 'e09e52aabbfbf8370c1b149371821c76258c6c5d'


def text(path):
    return path.read_text(encoding='utf-8')


def contracts():
    engine = MONET / 'engine'
    expected = {
        'MonetApkResourceGraphLoader.kt', 'MonetBinaryXmlReader.kt', 'MonetDexEvidenceCollector.kt',
        'MonetModels.kt', 'MonetResourceGraph.kt', 'MonetResourceResolver.kt', 'MonetRuntimePackageWriter.kt',
        'MonetSemanticRules.kt', 'MonetStructureMatcher.kt', 'MonetThemeRenderer.kt',
    }
    assert {p.name for p in engine.glob('*.kt')} == expected
    for path in engine.glob('*.kt'):
        source = text(path)
        assert UPSTREAM in source and 'GPL-3.0' in source, path
        assert 'package t.mma.hooks.items.monetengine.engine' in source, path
        assert 'monetgenerator' not in source, path
    assert not list((APP / 'hooks/items/monetgenerator').rglob('*.kt'))
    assert not (APP / 'ui/miuix/MonetModuleGeneratorMiuixPage.kt').exists()
    registry = text(APP / 'hooks/core/FeatureRegistry.kt')
    assert registry.count('.register(') == 127
    assert registry.count('MonetEngineFeature()') == 1 and 'MonetModuleGenerator' not in registry
    feature = text(MONET / 'MonetEngineFeature.kt')
    for retired in ('MMSwitchBtn', 'Paint', 'ColorDrawable', 'setColor', 'MonetModule'):
        assert retired not in feature
    assert 'processName != context.loadPackageParam().packageName' in feature
    assert 'trackResource { runtime.close() }' in feature

    settings = text(MONET / 'MonetEngineSettings.kt')
    assert '"Hchat_monet_engine_config"' in settings
    assert '"Hchat_monet_engine"' not in settings and 'apply_to_wechat' not in settings
    for key in ('settings_theme_mode', 'settings_theme_dynamic_wallpaper', 'settings_theme_seed_color',
                'settings_theme_palette_style', 'settings_theme_color_spec', 'monet_bubble_style',
                'monet_multi_scene_corners'):
        assert f'"{key}"' in settings
    assert 'MonetBubbleStyle.MODERN' in settings and '?: true' in settings
    assert 'Build.VERSION_CODES.R' in settings
    backup = text(APP / 'ui/miuix/HchatConfigBackup.kt')
    for retired in ('Hchat_monet_engine', 'Hchat_monet_module_generator'):
        assert f'name == "{retired}"' in backup

    runtime = text(MONET / 'MonetRuntime.kt')
    for required in ('withCurrentBridge', 'MonetDexEvidenceCollector.collect(bridge, candidates)',
                     'postPendingResolve', 'activity.window?.decorView?.post', 'enableWhenDone',
                     'generation', 'live === this', 'currentCoroutineContext()', 'ensureActive()',
                     'cancelWork()', 'ResourcesProvider.loadFromApk', 'injector).swap(provider)',
                     'postDelayed(refresh, 250)', 'prefs.unregisterOnSharedPreferenceChangeListener',
                     'unregisterActivityLifecycleCallbacks', 'unregisterComponentCallbacks', 'disposeOnMain'):
        assert required in runtime, required
    assert 'DexKitBridge.create' not in runtime and 'DexKitBridge.create' not in text(engine / 'MonetDexEvidenceCollector.kt')
    assert 'DexInstallScheduler.queryDexKit' in text(engine / 'MonetDexEvidenceCollector.kt')
    # The color-only path must never run resource/Dex resolution again.
    repaint = runtime.split('private fun requestRender()', 1)[1].split('private fun apply(', 1)[0]
    assert 'MonetResourceResolver.resolve' not in repaint and 'withCurrentBridge' not in repaint
    assert 'MonetRuntimeTables.build' in repaint
    page = text(APP / 'ui/miuix/MonetEngineMiuixPage.kt')
    for retired in ('rroEnabled', 'KEY_APPLY_TO_WECHAT', 'MonetModuleGeneratorSettings'):
        assert retired not in page
    for label in ('现代圆角气泡', '经典微信气泡', 'Pro 圆角气泡', '输入栏、引用与支付键盘圆角', '重新分析微信资源'):
        assert label in page
    assert 'MonetRuntime.requestEnabled' in page and 'MonetRuntime.status' in page
    surfaces = text(MONET / 'MonetSurfaces.kt')
    for role in ('page', 'surface', 'surfaceHigh', 'divider', 'primary', 'primaryContainer', 'onPrimaryContainer'):
        assert f'val {role}: Int' in surfaces
    assert 'if (dark) it.second else it.first' in surfaces
    apply = runtime.split('private fun apply(', 1)[1].split('private fun publishSurfaces(', 1)[0]
    assert apply.index('injector).swap(provider)') < apply.index('MonetSurfaces.publish(surfaces)')
    assert 'if (live === this) MonetSurfaces.publish(null)' in runtime
    print('PASS 1970 source, single entry, retired implementation removal, settings, Dex boundary and runtime contracts', flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--static-only', action='store_true')
    parser.add_argument('--reference', type=Path)
    args = parser.parse_args()
    contracts()
    # Check actual color consumers in static-only mode too, not just their imports.
    print('RUN surface consumers', flush=True)
    subprocess.run([sys.executable, '-B', 'scripts/tests/monet_surfaces/test_surface_consumers.py'],
                   cwd=ROOT, check=True)
    if args.static_only:
        return
    tests = [
        ('bindings/cache', ['scripts/tests/monet_bindings/test_monet_bindings.py']),
        ('binary rendering', ['scripts/tests/monet_render/run.py'] +
         (['--reference', str(args.reference.resolve())] if args.reference else [])),
        ('resource injector', ['scripts/tests/monet_assets/test_monet_assets.py']),
        ('surface SDK integration', ['scripts/check_group_bar_sdk.py']),
        ('runtime/settings/palette', ['scripts/tests/monet_engine/run.py']),
    ]
    for name, command in tests:
        print(f'RUN {name}', flush=True)
        subprocess.run([sys.executable, '-B', *command], cwd=ROOT, check=True)
    print('PASS Monet 1970 offline integration suite; device/OEM verification remains separate', flush=True)


if __name__ == '__main__':
    main()
