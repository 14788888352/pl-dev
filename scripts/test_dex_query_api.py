"""Compile the new detached-result DexKit query API against the real ABI."""
from pathlib import Path
import os
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
libs = Path(os.environ.get('KOTLIN_LIB_DIR', '/tmp/pl-kotlin-libs'))
stdlib = next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
dexkit = Path(os.environ.get('DEXKIT_JAR', '/tmp/pl-dexkit.jar'))
java = os.environ.get('JAVA') or 'java'

# Ignore cleanup-only Windows file locks, never compiler/JVM failures.
with tempfile.TemporaryDirectory(dir=os.environ.get('HCHAT_TEST_TMP'), ignore_cleanup_errors=True) as td:
    p = Path(td)
    classes = p / 'classes'
    classes.mkdir()
    (p / 'Log.kt').write_text(
        'package t.mma.utils\n'
        'object HLog { @JvmStatic fun d(s:String){}; @JvmStatic fun i(s:String){}; @JvmStatic fun w(s:String){}; '
        'fun e(s:String,t:Throwable?=null){} }\n'
        'object KavaReflector { fun loadClass(n:String,l:ClassLoader):Class<*>?=null }\n'
    )
    (p / 'Handler.kt').write_text(
        'package android.os\n'
        'class Looper { companion object { fun getMainLooper()=Looper() } }\n'
        'class Handler(l:Looper) { fun removeCallbacks(r:Runnable){}; '
        'fun postDelayed(r:Runnable,d:Long)=true }\n'
    )
    cp = os.pathsep.join(map(str, [classes, stdlib, dexkit]))
    compiler = [
        java, '-Xmx256m', '-cp', os.pathsep.join(map(str, libs.glob('*.jar'))),
        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib',
        '-no-reflect', '-classpath', cp, '-d', str(classes)
    ]
    subprocess.run(
        compiler + [
            str(root / 'app/src/main/java/t/mma/hooks/core/DexInstallScheduler.kt'),
            str(root / 'app/src/main/java/t/mma/hooks/core/DexKitQueryApi.kt'),
            str(root / 'app/src/main/java/t/mma/dexkit/DexKitBridgeManager.java'),
            str(p / 'Log.kt'), str(p / 'Handler.kt')
        ],
        check=True,
        timeout=60,
    )
    print('PASS new detached-result DexKit query API compiles with real DexKit ABI')
