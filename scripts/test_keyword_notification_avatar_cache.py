"""Exercise the production keyword-notification bitmap cache budget and eviction."""
from pathlib import Path
import os
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
source = root / 'app/src/main/java/t/mma/hooks/items/keywordnotify/AvatarBitmapCache.kt'
runtime = (root / 'app/src/main/java/t/mma/hooks/items/keywordnotify/KeywordNotificationRuntime.kt').read_text(encoding='utf-8')
callbacks = (root / 'app/src/main/java/t/mma/hooks/core/ResourceMemoryCallbacks.kt').read_text(encoding='utf-8')
assert 'private val avatarCache = AvatarBitmapCache()' in runtime
assert 'fun trimMemory()' in runtime and 'avatarCache.clear()' in runtime
assert 'KeywordNotificationRuntime.trimMemory()' in callbacks

libs = Path(os.environ.get('KOTLIN_LIB_DIR', '/tmp/pl-kotlin-libs'))
stdlib = next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
fixture = '''package android.graphics
class Bitmap(val allocationByteCount:Int, val byteCount:Int=allocationByteCount, val isRecycled:Boolean=false)
'''
test = '''import android.graphics.Bitmap
import t.mma.hooks.items.keywordnotify.AvatarBitmapCache

fun main() {
    val cache = AvatarBitmapCache(maxEntries = 3, maxBytes = 10)
    val a = Bitmap(4)
    val b = Bitmap(4)
    val c = Bitmap(4)
    val d = Bitmap(2)
    cache.put("a", a)
    cache.put("b", b)
    check(cache.get("a")?.bitmap === a)
    cache.put("c", c)
    check(cache.get("b") == null) // byte-budget LRU eviction
    check(cache.get("a")?.bitmap === a && cache.get("c")?.bitmap === c)
    cache.put("d", d)
    check(cache.size() == 3 && cache.allocatedBytes() == 10L)
    cache.put("missing", null)
    check(cache.get("missing") != null && cache.get("missing")?.bitmap == null)
    check(cache.size() == 3 && cache.allocatedBytes() <= 10L)
    cache.put("a", Bitmap(6))
    check(cache.allocatedBytes() <= 10L)
    cache.put("oversized", Bitmap(11))
    check(cache.get("oversized") == null && cache.allocatedBytes() <= 10L)
    cache.put("recycled", Bitmap(1, isRecycled = true))
    check(cache.get("recycled") == null)
    cache.clear()
    check(cache.size() == 0 && cache.allocatedBytes() == 0L)
    println("PASS production avatar bitmap cache: entry and byte budgets, access LRU, replacement, nullable miss, oversized/recycled rejection and memory trim")
}
'''

with tempfile.TemporaryDirectory() as td:
    temp = Path(td)
    classes = temp / 'classes'
    classes.mkdir()
    (temp / 'Bitmap.kt').write_text(fixture)
    (temp / 'Test.kt').write_text(test)
    compiler = [
        'java', '-Xmx256m', '-cp', os.pathsep.join(map(str, libs.glob('*.jar'))),
        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
        '-classpath', str(stdlib), '-d', str(classes),
        str(temp / 'Bitmap.kt'), str(source), str(temp / 'Test.kt'),
    ]
    subprocess.run(compiler, check=True, timeout=45)
    subprocess.run(['java', '-cp', os.pathsep.join((str(classes), str(stdlib))), 'TestKt'],
                   check=True, timeout=15)
