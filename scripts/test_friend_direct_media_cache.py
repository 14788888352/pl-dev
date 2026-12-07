"""Execute the production cache helper with real JVM FileChannel locks, without Android.

CI-only compiler invocation; separate JVM processes verify OS lock ownership and
process-exit cleanup, including POSIX descriptor-close/overlapping-lock behavior.
This is a cache ownership regression, not a device or WeChat send completion test.
"""
from __future__ import annotations

import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
PRODUCTION = ROOT / "app/src/main/java/t/mma/hooks/items/floatingchat/FriendDirectMediaCache.kt"
MAIN = r'''package t.mma.hooks.items.floatingchat
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.UUID

private fun name() = "session_" + UUID.randomUUID().toString().replace("-", "")
private fun inactive(root: File): File {
    val folder = File(root, name())
    File(root, folder.name + ".lock").writeText("")
    check(folder.mkdir())
    File(folder, "submitted.mp4").writeText("host input")
    return folder
}
fun main(args: Array<String>) {
    val cache = File(args[1])
    when (args[0]) {
        "owner" -> {
            check(FriendDirectMediaCache.cleanInactive(cache) == 0)
            val legacy = File(cache, "hchat_friend_direct").apply { mkdirs() }
            File(legacy, "still_sending.jpg").writeText("legacy no lease")
            val directory = FriendDirectMediaCache.directory(cache)
            val root = directory.parentFile
            File(directory, "submitted.mp4").writeText("submitted host async input")
            check(FriendDirectMediaCache.directory(cache) == directory)
            check(FriendDirectMediaCache.directory(File(cache, ".")) == directory)
            val unlocked = inactive(root)
            check(FriendDirectMediaCache.cleanInactive(cache) == 1)
            check(!unlocked.exists() && File(root, unlocked.name + ".lock").isFile)
            val markerless = File(root, name()).apply { mkdir() }
            File(markerless, "unknown.jpg").writeText("no existing lease marker")
            val unknown = File(root, "unrecognized").apply { mkdir() }
            File(unknown, "unknown.jpg").writeText("unknown folder")
            val overlap = inactive(root)
            val external = FileChannel.open(File(root, overlap.name + ".lock").toPath(), StandardOpenOption.WRITE)
            val lease = external.tryLock() ?: error("fixture could not acquire live lease")
            repeat(3) {
                FriendDirectMediaCache.cleanInactive(cache)
                check(File(directory, "submitted.mp4").isFile)
                check(File(overlap, "submitted.mp4").isFile && lease.isValid)
                check(File(markerless, "unknown.jpg").isFile && File(unknown, "unknown.jpg").isFile)
                check(File(legacy, "still_sending.jpg").isFile)
            }
            // Both real process and unregistered same-JVM/other-loader lease remain live.
            println("READY\t${directory.absolutePath}\t${overlap.absolutePath}\t${markerless.absolutePath}")
            System.out.flush()
            check(readLine() == "finish")
            lease.release()
            external.close()
            println("PASS live session, same-root instances, inactive cleanup, markerless/legacy preservation and overlapping lease")
        }
        "probe" -> {
            FileChannel.open(cache.toPath(), StandardOpenOption.WRITE).use { channel ->
                val lease = channel.tryLock()
                if (lease == null) println("BUSY")
                else { lease.release(); println("FREE") }
            }
        }
        "clean" -> {
            val current = FriendDirectMediaCache.directory(cache)
            FriendDirectMediaCache.cleanInactive(cache)
            println("CURRENT\t${current.absolutePath}")
        }
        "concurrent" -> {
            repeat(12) { FriendDirectMediaCache.cleanInactive(cache) }
            println("PASS concurrent cleaner kept stable lock markers")
        }
        else -> error("unknown fixture mode")
    }
}
'''


def main() -> None:
    libraries = Path(os.environ.get("KOTLIN_LIB_DIR", "/tmp/pl-kotlin-libs"))
    jars = sorted(libraries.glob("*.jar"))
    stdlibs = [p for p in jars if p.name.startswith("kotlin-stdlib-")]
    if not stdlibs or not any(p.name.startswith("kotlin-compiler-embeddable-") for p in jars):
        raise SystemExit(f"Missing Kotlin compiler/stdlib in {libraries}; no cache regression executed")
    for jar in jars:
        if not zipfile.is_zipfile(jar):
            raise SystemExit(f"Invalid Kotlin dependency: {jar}")
    compiler_path = os.pathsep.join(map(str, jars))
    with tempfile.TemporaryDirectory(prefix="pl-friend-media-cache-") as temporary:
        folder = Path(temporary)
        source = folder / "Main.kt"
        source.write_text(MAIN, encoding="utf-8")
        classes = folder / "classes"
        subprocess.run([
            "java", "-Xmx512m", "-cp", compiler_path,
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-jvm-target", "17",
            "-nowarn", "-no-stdlib", "-no-reflect", "-classpath", str(stdlibs[0]),
            "-d", str(classes), str(PRODUCTION), str(source),
        ], cwd=ROOT, check=True, timeout=120)
        command = ["java", "-cp", str(classes) + os.pathsep + compiler_path,
                   "t.mma.hooks.items.floatingchat.MainKt"]
        cache = folder / "cache"
        cache.mkdir()
        owner = subprocess.Popen(command + ["owner", str(cache)], cwd=ROOT,
                                 stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                 stderr=subprocess.STDOUT, text=True)
        try:
            # No platform fixtures: this process owns actual FileLocks until we explicitly end it.
            assert owner.stdout is not None and owner.stdin is not None
            ready = owner.stdout.readline().strip()
            assert ready.startswith("READY\t"), ready
            _, directory_text, overlap_text, markerless_text = ready.split("\t")
            directory = Path(directory_text)
            overlap = Path(overlap_text)
            markerless = Path(markerless_text)
            root = directory.parent
            for active in (directory, overlap):
                result = subprocess.run(command + ["probe", str(root / (active.name + ".lock"))],
                                        cwd=ROOT, check=True, text=True, capture_output=True, timeout=15)
                assert result.stdout.strip() == "BUSY", result.stdout
            print("PASS separate JVM observes own-session and same-JVM-overlap locks still held")
            # Two cleaners race over inactive sessions but cannot touch either active session.
            stale = []
            for number in range(16):
                entry = root / ("session_" + f"{number + 1:032x}")
                entry.mkdir()
                (root / (entry.name + ".lock")).write_bytes(b"")
                (entry / "input.mp4").write_bytes(b"stale")
                stale.append(entry)
            cleaners = [subprocess.Popen(command + ["concurrent", str(cache)], cwd=ROOT,
                                         stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
                        for _ in range(2)]
            for cleaner in cleaners:
                output, _ = cleaner.communicate(timeout=20)
                assert cleaner.returncode == 0, output
            assert all(not entry.exists() for entry in stale)
            assert all((root / (entry.name + ".lock")).is_file() for entry in stale)
            assert (directory / "submitted.mp4").is_file() and (overlap / "submitted.mp4").is_file()
            assert (markerless / "unknown.jpg").is_file()
            print("PASS concurrent cleaners reclaim inactive flat sessions, preserve busy inputs and stable marker identity")
            owner.stdin.write("finish\n")
            owner.stdin.flush()
            output, _ = owner.communicate(timeout=15)
            assert owner.returncode == 0, output
            print(output.strip())
            # OS process exit, rather than bridge.close(), releases the lease.
            result = subprocess.run(command + ["clean", str(cache)], cwd=ROOT,
                                    check=True, capture_output=True, text=True, timeout=20)
            assert result.stdout.startswith("CURRENT\t"), result.stdout
            assert not directory.exists() and not overlap.exists()
            assert (markerless / "unknown.jpg").is_file()
            assert (cache / "hchat_friend_direct/still_sending.jpg").is_file()
            print("PASS process exit releases leases and permits later production-helper reclamation")
            print("PASS production locked-session cache regression; no Android fixture classes")
        finally:
            if owner.poll() is None:
                owner.kill()
                owner.communicate(timeout=10)


if __name__ == "__main__":
    main()
