#!/usr/bin/env python3
"""Compile all three unmodified folded-header production classes with real Android API 36.

Only unrelated project services are replaced. Environment: JAVA_HOME,
KOTLIN_LIB_DIR (directory or os.pathsep-separated directories), ANDROID_JAR.
No Gradle, APK, installation, downloaded dependencies, or Android API mocks.
"""
from __future__ import annotations
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SOURCE_DIR = ROOT / 'app/src/main/java/t/mma/hooks/items/foldedheader'
SOURCES = [SOURCE_DIR / f'FoldedHeader{name}.kt' for name in ('Geometry', 'Runtime', 'Feature', 'HostProfile')]


def toolchain():
    home = os.environ.get('JAVA_HOME')
    java = str(Path(home) / 'bin' / ('java.exe' if os.name == 'nt' else 'java')) if home else shutil.which('java')
    if not java or not Path(java).is_file():
        raise RuntimeError('Set JAVA_HOME to an existing JDK; no installation is performed')
    configured = os.environ.get('KOTLIN_LIB_DIR', '/tmp/pl-kotlin-libs')
    folders = [Path(item) for item in configured.split(os.pathsep) if item]
    jars = sorted({p.resolve() for folder in folders for p in folder.glob('*.jar')})
    stdlib = next((p for p in jars if p.name.startswith('kotlin-stdlib') and
                   not any(x in p.name for x in ('jdk', 'sources', 'common'))), None)
    if not stdlib or not jars:
        raise RuntimeError('Set KOTLIN_LIB_DIR to existing Kotlin compiler and stdlib jars')
    return java, jars, stdlib


def project_stubs():
    """Executable unrelated services; production geometry/runtime are never replaced."""
    return {
        'ProjectCore.kt': r'''package t.mma.hooks.core
import android.content.Context
import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Member
class FeatureContext(private val host: Context, private val loader: ClassLoader) {
    fun hostContext(): Context = host
    fun hostClassLoader(): ClassLoader = loader
}
open class BaseFeature {
    private val closers = mutableListOf<() -> Unit>()
    open fun featureId(): String = ""
    open fun name(): String = ""
    open fun isEnabled(context: FeatureContext): Boolean = true
    protected open fun onFeatureInstall(context: FeatureContext) {}
    fun trackResource(close: () -> Unit) { closers.add(close) }
    fun installForTest(context: FeatureContext) { onFeatureInstall(context) }
    fun closeForTest() { closers.asReversed().forEach { it() }; closers.clear() }
}
class FeatureResourceScope(private val onError: (Throwable) -> Unit) {
    private val closers = mutableListOf<() -> Unit>()
    fun register(close: () -> Unit) { closers.add(close) }
    fun close() { closers.asReversed().forEach { runCatching(it).onFailure(onError) }; closers.clear() }
}
class HookRegistry {
    data class Handle(val member: Member, val callback: XC_MethodHook)
    val handles = mutableListOf<Handle>()
    var failMethod: String? = null
    fun hook(member: Member, callback: XC_MethodHook): Handle {
        check(member.name != failMethod) { "fixture hook failure ${member.name}" }
        return Handle(member, callback).also { handles.add(it) }
    }
    fun unhook(handle: Handle) { handles.remove(handle) }
    fun before(type: String, method: String, receiver: Any?, vararg args: Any?) {
        handles.toList().filter { it.member.declaringClass.name == type && it.member.name == method }
            .forEach { it.callback.beforeHookedMethod(XC_MethodHook.MethodHookParam(receiver, args)) }
    }
    fun after(type: String, method: String, receiver: Any?, vararg args: Any?) {
        handles.toList().filter { it.member.declaringClass.name == type && it.member.name == method }
            .forEach { it.callback.afterHookedMethod(XC_MethodHook.MethodHookParam(receiver, args)) }
    }
    companion object { private val instance = HookRegistry(); @JvmStatic fun get() = instance }
}
''',
        'Xposed.kt': r'''package de.robv.android.xposed
open class XC_MethodHook {
    class MethodHookParam(val thisObject: Any?, val args: Array<out Any?>)
    open fun beforeHookedMethod(param: MethodHookParam) {}
    open fun afterHookedMethod(param: MethodHookParam) {}
}
''',
        'ProjectUtils.kt': r'''package t.mma.utils
import java.lang.reflect.Method
object HLog {
    val errors = mutableListOf<Throwable>()
    val messages = mutableListOf<String>()
    fun e(message: String, error: Throwable) { errors.add(error); messages.add(message) }
    fun i(message: String) { messages.add(message) }
}
object KavaReflector {
    val missingMethods = mutableSetOf<String>()
    fun loadClass(name: String, loader: ClassLoader): Class<*>? = runCatching { loader.loadClass(name) }.getOrNull()
    fun findMethodRecursive(type: Class<*>, name: String, vararg parameters: Class<*>): Method? {
        var current: Class<*>? = type
        while (current != null) {
            val owner = current
            runCatching { owner.getDeclaredMethod(name, *parameters).also { it.isAccessible = true } }.getOrNull()?.let { return it }
            current = owner.superclass
        }
        return null
    }
    fun findDeclaredMethod(type: Class<*>, name: String, vararg parameters: Class<*>): Method? =
        if (name in missingMethods) null else
        runCatching { type.getDeclaredMethod(name, *parameters).also { it.isAccessible = true } }.getOrNull()
    fun readField(value: Any, name: String): Any? {
        var current: Class<*>? = value.javaClass
        while (current != null) {
            val owner = current
            runCatching { owner.getDeclaredField(name).also { it.isAccessible = true }.get(value) }.getOrNull()?.let { return it }
            current = owner.superclass
        }
        return null
    }
}
''',
    }


def write_stubs(folder, values):
    files = []
    for name, body in values.items():
        path = folder / name
        path.write_text(body, encoding='utf-8')
        files.append(path)
    return files


def compile_kotlin(folder, files, classpath=()):
    java, jars, stdlib = toolchain()
    output = folder / 'compiled'
    output.mkdir()
    compiler_cp = os.pathsep.join(str(folder / '*') for folder in sorted({jar.parent for jar in jars}))
    command = [java, '-Xmx384m', '-cp', compiler_cp,
               'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-jvm-target', '17',
               '-nowarn', '-no-stdlib', '-no-reflect', '-classpath',
               os.pathsep.join(map(str, [stdlib, *classpath])), '-d', str(output), *map(str, files)]
    # Inherit subprocess stdio: Windows sandbox named pipes are intentionally avoided.
    subprocess.run(command, check=True, timeout=90)
    return java, stdlib, output


def source_hashes():
    return {str(p.relative_to(ROOT)).replace('\\', '/'): hashlib.sha256(p.read_bytes()).hexdigest() for p in SOURCES}


def main():
    for path in SOURCES:
        if not path.is_file():
            raise RuntimeError(f'Production source missing: {path}')
    sdk = Path(os.environ.get('ANDROID_JAR', '/usr/lib/android-sdk/platforms/android-36/android.jar'))
    if not sdk.is_file():
        raise RuntimeError('Set ANDROID_JAR to the existing Android API 36 android.jar')
    import zipfile
    with zipfile.ZipFile(sdk) as archive:
        assert 'android/view/WindowInsets$Type.class' in archive.namelist(), 'Real Android SDK required'
    before = source_hashes()
    with tempfile.TemporaryDirectory(prefix='folded-header-sdk-') as temp:
        folder = Path(temp)
        files = write_stubs(folder, project_stubs())
        compile_kotlin(folder, [*SOURCES, *files], [sdk])
    assert before == source_hashes(), 'Production source changed during SDK compile; rerun'
    print('PASS real Android API 36 compile: full production Geometry + Runtime + Feature; project services only')
    print(f'ANDROID_JAR={sdk} SHA256={hashlib.sha256(sdk.read_bytes()).hexdigest()}')
    for name, digest in before.items():
        print(f'SHA256 {digest} {name}')


if __name__ == '__main__':
    main()
