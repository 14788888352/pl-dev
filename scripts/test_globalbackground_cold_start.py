#!/usr/bin/env python3
"""Execute the complete production global-background runtime on a deterministic JVM.

Reuses the 1970 platform fixtures; the real Settings/Store/Runtime are compiled.
Android views, task delivery and decoder outcomes are the controlled boundaries.
Beauty coverage compiles extracted complete methods, not its complete class.
No Gradle, downloads, Android device, source-token behavioural assertions or sleeps.
"""
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile

import test_globalbackground_1970 as base
from check_folded_header_sdk import compile_kotlin, write_stubs

ROOT = base.ROOT
FIXTURES = ROOT / 'scripts/fixtures/globalbackground_cold_start'
RUNTIME = base.BG / 'GlobalBackgroundRuntime.kt'
BEAUTY = base.SRC / 'hooks/items/backgroundbeauty/BackgroundBeautyFeature.kt'


def method(source, signature):
    """Extract a complete Kotlin method with balanced braces (these methods have no brace literals)."""
    start = source.index(signature)
    opening = source.index('{', start)
    depth = 1
    pos = opening + 1
    while depth:
        depth += (source[pos] == '{') - (source[pos] == '}')
        pos += 1
    return source[start:pos]


def platform():
    stubs = dict(base.STUBS)
    stubs['Host'] = '''package t.mma.hooks.api.core
object WeChatApis {
    var name = "8.0.80"; var code = 3220L
    @JvmStatic fun version() = Version()
    fun currentActivity() = Current()
}
class Version {
    fun versionName() = WeChatApis.name
    fun versionCode() = WeChatApis.code
}
class Current { fun currentActivity(): android.app.Activity? = null }
'''
    stubs['Application'] = stubs['Application'].replace('val isFinishing = false; val isDestroyed = false',
                                                       'var isFinishing = false; var isDestroyed = false')
    stubs['Graphics'] = stubs['Graphics'].replace('var invalid = false;',
        'var pixels = 0; var throwDecode = false; var afterPixel: (() -> Unit)? = null; var invalid = false;')
    stubs['Graphics'] = stubs['Graphics'].replace(
        'if (invalid || options.inJustDecodeBounds) null else Bitmap(size).also { results.add(it) }',
        '''if (options.inJustDecodeBounds) null else {
            pixels++
            if (throwDecode) error("decoder boundary failure")
            val result = if (invalid) null else Bitmap(size).also { results.add(it) }
            afterPixel?.invoke()
            result
        }''')
    stubs['Platform'] = stubs['Platform'].replace(
        'object HLog { fun e(msg: String, t: Throwable) { throw AssertionError(msg, t) }; fun i(msg: String) {} }',
        'object HLog { val errors = mutableListOf<Throwable>(); fun e(msg: String, t: Throwable) { errors.add(t) }; fun e(msg: String) {}; fun i(msg: String) {} }')
    # Keep the legacy Queue API while modelling owner cancellation. Saved runnables
    # can still be delivered explicitly to exercise callbacks already in flight.
    stubs['Core'] = stubs['Core'].replace('var closed = false\n    fun post(r: Runnable)',
        'val pending = mutableSetOf<Runnable>(); var closed = false\n    fun post(r: Runnable)')
    stubs['Core'] = stubs['Core'].replace('fun post(r: Runnable) = !closed && Queue.ui.add(r)',
        'fun post(r: Runnable) = !closed && Queue.ui.add(r).also { pending.add(r) }')
    stubs['Core'] = stubs['Core'].replace('!closed && Queue.delayed.add(r)',
        '!closed && Queue.delayed.add(r).also { pending.add(r) }')
    stubs['Core'] = stubs['Core'].replace('fun close() { closed = true }\n}\nclass OwnedExecutor',
        'fun close() { closed = true; Queue.ui.removeAll(pending); Queue.delayed.removeAll(pending); pending.clear() }\n}\nclass OwnedExecutor')
    stubs['Core'] = stubs['Core'].replace('object Queue {', 'object Queue {\n    var rejectSubmits = 0')
    stubs['Core'] = stubs['Core'].replace('fun submit(r: Runnable) = !closed && Queue.workers.add(r)',
        'fun submit(r: Runnable): Boolean { if (Queue.rejectSubmits > 0) { Queue.rejectSubmits--; return false }; return !closed && Queue.workers.add(r) }')
    return {f'{name}.kt': value for name, value in stubs.items()}


def compile_run(folder, runtime, probe, args=(), expect_failure=False):
    folder.mkdir()
    harness = platform()
    harness['ColdProbe.kt'] = probe
    source = folder / 'GlobalBackgroundRuntime.kt'
    source.write_text(runtime, encoding='utf-8')
    files = write_stubs(folder, harness)
    sources = [source if p == RUNTIME else p for p in base.SOURCES]
    java, stdlib, output = compile_kotlin(folder, [*sources, *files])
    result = subprocess.run([java, '-Xmx128m', '-cp', os.pathsep.join(map(str, (output, stdlib))),
                             't.mma.hooks.items.globalbackground.ColdProbeKt', *args],
                            cwd=folder, timeout=30)
    if expect_failure:
        assert result.returncode == 42, 'Mutant survived or failed outside an executable behaviour assertion'
    else:
        result.check_returncode()


def main():
    original = RUNTIME.read_text(encoding='utf-8')
    probe = (FIXTURES / 'ColdProbe.kt').read_text(encoding='utf-8')
    with tempfile.TemporaryDirectory(prefix='bgcold') as temp:
        folder = Path(temp)
        compile_run(folder / 'baseline', original, probe)
        mutations = {
            'retry-disabled': ('if (!isWechat8080Code3220() || retryScheduled || closed) return',
                               'if (true) return'),
            'gate-open': ('name == "8.0.80" && code == 3220L', 'true'),
            'generation-disabled': ('generation != coldGeneration', 'false'),
        }
        for label, (old, new) in mutations.items():
            assert original.count(old) >= 1, f'Mutation site changed: {label}'
            compile_run(folder / label, original.replace(old, new), probe,
                        ({'gate-open': 'negative', 'generation-disabled': 'generation'}.get(label, 'recovery'),),
                        expect_failure=True)
            print(f'PASS mutant rejected by JVM assertions: {label}', flush=True)
        beauty_test(folder / 'beauty')
    assert RUNTIME.read_text(encoding='utf-8') == original, 'Production changed during test; rerun'
    print(f'SHA256 {hashlib.sha256(original.encode()).hexdigest()} full GlobalBackgroundRuntime.kt', flush=True)


def beauty_test(folder):
    source = BEAUTY.read_text(encoding='utf-8')
    signatures = ['fun install(): Boolean', 'private fun updateBackgroundHooks()',
                  'private fun isWechat8080Code3220()', 'private fun hookOnce(',
                  'private fun reportHookFailure(']
    methods = '\n'.join(method(source, signature) for signature in signatures)
    template = (FIXTURES / 'BeautyProbe.kt').read_text(encoding='utf-8')
    folder.mkdir()
    harness = platform()
    harness['Beauty'] = '''package t.mma.hooks.items.backgroundbeauty
object BackgroundBeautyStore {
    var image = false; var afterLoad: (() -> Unit)? = null
    fun hasImage(c: android.content.Context, slot: BackgroundBeautySettings.Slot) = image
    fun loadBitmap(c: android.content.Context, slot: BackgroundBeautySettings.Slot): android.graphics.Bitmap? {
        afterLoad?.invoke(); return if (image) android.graphics.Bitmap(400) else null
    }
}
'''
    # platform() returns filenames, unlike the legacy STUBS dictionary.
    harness['Beauty.kt'] = harness.pop('Beauty')
    harness['BeautyProbe.kt'] = template.replace('/* PRODUCTION_METHODS */', methods)
    harness['HookBoundary.kt'] = '''package t.mma.hooks.core
class HookRegistry {
    val members = mutableListOf<java.lang.reflect.Member>()
    fun hook(m: java.lang.reflect.Member, callback: de.robv.android.xposed.XC_MethodHook): java.lang.reflect.Member {
        members.add(m); return m
    }
    fun unhook(m: java.lang.reflect.Member) { members.remove(m) }
    companion object { private val singleton = HookRegistry(); fun get() = singleton }
}
'''
    harness['Xposed.kt'] = '''package de.robv.android.xposed
open class XC_MethodHook {
    class MethodHookParam
    open fun beforeHookedMethod(param: MethodHookParam) {}
    open fun afterHookedMethod(param: MethodHookParam) {}
}
'''
    files = write_stubs(folder, harness)
    java, stdlib, output = compile_kotlin(folder, [*base.SOURCES, *files])
    subprocess.run([java, '-cp', os.pathsep.join(map(str, (output, stdlib))),
                    't.mma.hooks.items.backgroundbeauty.BeautyProbeKt'], cwd=folder, check=True, timeout=30)
    assert BEAUTY.read_text(encoding='utf-8') == source, 'Beauty production changed; rerun'
    print(f'SHA256 {hashlib.sha256(methods.encode()).hexdigest()} Beauty extracted full install/updateBackgroundHooks/isWechat8080Code3220/hookOnce/reportHookFailure methods', flush=True)


if __name__ == '__main__':
    main()
