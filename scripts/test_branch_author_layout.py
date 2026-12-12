#!/usr/bin/env python3
"""Compile and execute the actual pure Kotlin heart geometry on the JVM; no Gradle/APK.

Requires an existing JDK and Kotlin compiler; discovery reuses the repository's offline
SDK-tool discovery helpers. JAVA/JAVA_HOME, KOTLIN_LIB_DIR or an ancestor .toolchain
are supported. All compiler outputs are in a TemporaryDirectory outside the repo.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time

import check_native_jump_bar_sdk as tools

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/t/mma/ui/miuix/BranchAuthorLayout.kt"
HARNESS = r'''
package t.mma.ui.miuix

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

private var cases = 0
private var pairs = 0L
private var disks = 0L
private fun validate(n: Int, w: Float, h: Float, seed: Long, stable: Boolean = false) {
    val slots = BranchAuthorLayout.arrange(n, w, h, seed)
    check(slots.size == max(0, n)) { "size n=$n w=$w h=$h seed=$seed" }
    check(slots.map { it.memberIndex }.sorted() == (0 until max(0, n)).toList()) { "mapping n=$n" }
    if (stable) check(slots == BranchAuthorLayout.arrange(n, w, h, seed)) { "unstable n=$n" }
    val valid = w.isFinite() && h.isFinite() && w > 0 && h > 0
    for (slot in slots) {
        check(slot.x.isFinite() && slot.y.isFinite() && slot.radius.isFinite() && slot.radius >= 0f) {
            "nonfinite n=$n w=$w h=$h slot=$slot"
        }
        if (valid && slot.radius > 0f) {
            check(slot.x - slot.radius >= 0f && slot.x + slot.radius <= w &&
                slot.y - slot.radius >= 0f && slot.y + slot.radius <= h) { "canvas escape $slot" }
            check(BranchAuthorLayout.contains(slot.x, slot.y, w, h, slot.radius)) {
                "heart escape n=$n w=$w h=$h seed=$seed slot=$slot"
            }
            // Independent point-in-polygon implementation below checks disk boundary points,
            // avoiding a test which merely trusts production contains() to validate itself.
            val polygon = BranchAuthorLayout.outlinePoints(w, h)
            repeat(32) { i ->
                val angle = i * Math.PI * 2.0 / 32
                val x = slot.x.toDouble() + Math.cos(angle) * slot.radius
                val y = slot.y.toDouble() + Math.sin(angle) * slot.radius
                check(inside(x, y, polygon)) { "independent polygon escape n=$n slot=$slot" }
            }
        }
        if (!valid) check(slot.radius == 0f)
        disks++
    }
    for (i in slots.indices) for (j in 0 until i) {
        val a = slots[i]; val b = slots[j]
        val dx = a.x.toDouble() - b.x.toDouble()
        val dy = a.y.toDouble() - b.y.toDouble()
        check(sqrt(dx * dx + dy * dy) >= a.radius.toDouble() + b.radius.toDouble()) {
            "overlap n=$n w=$w h=$h seed=$seed i=$i j=$j a=$a b=$b"
        }
        pairs++
    }
    cases++
}

private fun inside(x: Double, y: Double, polygon: List<BranchAuthorLayout.HeartPoint>): Boolean {
    var result = false
    for (i in polygon.indices) {
        val a = polygon[i]; val b = polygon[(i + 1) % polygon.size]
        if ((a.y > y) != (b.y > y) && x <
            (b.x.toDouble() - a.x) * (y - a.y) / (b.y.toDouble() - a.y) + a.x) result = !result
    }
    return result
}

fun main() {
    val started = System.nanoTime()
    for (n in -1..499) validate(n, 420f, 440f, 17L, n % 61 == 0)
    val screens = listOf(320f to 360f, 1080f to 960f, 1440f to 1560f,
        1920f to 620f, 180f to 900f, 1f to 1f, 0.001f to 0.002f)
    val seeds = listOf(0L, 1L, -1L, 20261212L, Long.MIN_VALUE, Long.MAX_VALUE)
    for ((w, h) in screens) for (seed in seeds) for (n in listOf(1, 2, 3, 10, 100, 499)) {
        validate(n, w, h, seed, n == 2 || n == 499)
        val slots = BranchAuthorLayout.arrange(n, w, h, seed)
        check(slots.all { it.radius > 0 }) { "normal screen zero radius n=$n w=$w h=$h" }
        if (n == 2) {
            val left = slots.minBy { it.x }; val right = slots.maxBy { it.x }
            check(left.x < w / 2 && right.x > w / 2)
            check(left.y < h / 2 && right.y < h / 2) { "pair must inhabit upper lobes" }
            check(left.radius > minOf(w, h) * 0.13f) { "pair too small: $left" }
        }
        if (n >= 100) {
            val outline = BranchAuthorLayout.outlinePoints(w, h)
            val minX = outline.minOf { it.x }; val maxX = outline.maxOf { it.x }
            val minY = outline.minOf { it.y }; val maxY = outline.maxOf { it.y }
            // Detect prefix truncation / missing right lobe or tip. Thin-area tip may have
            // a smaller disk count, but the whole silhouette must still be populated.
            check(slots.minOf { it.x - it.radius } < minX + (maxX - minX) * 0.12f)
            check(slots.maxOf { it.x + it.radius } > maxX - (maxX - minX) * 0.12f)
            // The cusp has vanishing width: identical positive-radius disks cannot fill
            // its last pixel. Require more coverage as disks get smaller, not an impossible
            // fixed bottom margin independent of radius/member count.
            val tipFraction = if (n >= 400) 0.88f else 0.80f
            check(slots.maxOf { it.y + it.radius } > minY + (maxY - minY) * tipFraction) {
                "tip coverage n=$n w=$w h=$h seed=$seed max=${slots.maxOf { it.y + it.radius }} " +
                    "expected=${minY + (maxY - minY) * tipFraction} radius=${slots.first().radius}"
            }
            val leftCount = slots.count { it.x < w / 2 }
            check(leftCount in (n * 0.35).toInt()..(n * 0.65).toInt()) { "unbalanced lobes" }
        }
    }
    val bad = listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
    for (size in bad) for (n in listOf(0, 1, 2, 10, 499)) {
        validate(n, size, 400f, 9L, true)
        validate(n, 400f, size, 9L, true)
        check(BranchAuthorLayout.outlinePoints(size, 400f).isEmpty())
    }
    for ((w, h) in listOf(Float.MIN_VALUE to Float.MIN_VALUE, 1e-20f to 1e-20f,
        Float.MAX_VALUE to Float.MAX_VALUE, Float.MAX_VALUE to 1f, 1f to Float.MAX_VALUE)) {
        for (n in listOf(1, 2, 3, 10, 100, 499)) validate(n, w, h, 9L, true)
    }
    for (n in listOf(1, 2, 3, 10, 100, 499)) {
        check(BranchAuthorLayout.arrange(n, 420f, 440f, 0L) !=
            BranchAuthorLayout.arrange(n, 420f, 440f, Long.MIN_VALUE)) { "64-bit seed truncated n=$n" }
        check(BranchAuthorLayout.arrange(n, 420f, 440f, -1L) !=
            BranchAuthorLayout.arrange(n, 420f, 440f, Long.MAX_VALUE)) { "64-bit seed truncated n=$n" }
        val a = BranchAuthorLayout.arrange(n, 420f, 440f, 17L)
        check(a != BranchAuthorLayout.arrange(n, 420f, 440f, 18L)) { "seed ignored n=$n" }
        val b = BranchAuthorLayout.arrange(n, 840f, 880f, 17L)
        a.zip(b).forEach { (left, right) ->
            check(left.memberIndex == right.memberIndex)
            check(abs(left.x * 2 - right.x) < 0.0001f && abs(left.y * 2 - right.y) < 0.0001f &&
                abs(left.radius * 2 - right.radius) < 0.0001f) { "scaling shuffled layout" }
        }
    }
    check(!BranchAuthorLayout.contains(Float.NaN, 10f, 400f, 400f))
    check(!BranchAuthorLayout.contains(0f, 0f, 400f, 400f))
    check(!BranchAuthorLayout.contains(200f, 200f, 400f, 400f, -1f))
    println("PASS actual Kotlin geometry: $cases cases, $disks disks, $pairs pair checks; " +
        "counts -1..499, 7 screens, 6 seeds, independent polygon boundary, large lobes, " +
        "whole-heart coverage, deterministic mapping, scaling, invalid/extreme sizes; " +
        "elapsedMs=${(System.nanoTime() - started) / 1000000}")
}
'''


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--toolchain", type=Path, help="复用已有工具目录，绝不下载")
    parser.add_argument("--report", type=Path, help="可选 JSON 测试证据路径")
    args = parser.parse_args()
    toolchains = tools.existing_toolchains(args.toolchain)
    java, _ = tools.discover_jdk(toolchains)
    jars, _, version, stdlib, annotations = tools.discover_compiler(toolchains)
    started = time.monotonic()
    # Keep the test inside the declared workspace tree; Windows JVM may lack write
    # access to Python-created directories under the system temp root.
    with tempfile.TemporaryDirectory(prefix="hchat-branch-layout-", dir=ROOT.parent) as temporary:
        temp = Path(temporary)
        harness = temp / "BranchAuthorLayoutHarness.kt"
        harness.write_text(HARNESS, encoding="utf-8")
        output = temp / "classes"
        output.mkdir()
        classpath = os.pathsep.join(map(str, (stdlib, annotations)))
        compile_command = [str(java), "-Xmx384m", "-cp", os.pathsep.join(map(str, jars)),
                           "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-jvm-target", "17",
                           "-no-stdlib", "-no-reflect", "-classpath", classpath,
                           "-d", str(output), str(SOURCE), str(harness)]
        subprocess.run(compile_command, check=True, timeout=90)
        run_command = [str(java), "-Xmx384m", "-cp", os.pathsep.join((str(output), classpath)),
                       "t.mma.ui.miuix.BranchAuthorLayoutHarnessKt"]
        result = subprocess.run(run_command, check=False, timeout=240, text=True,
                                encoding="utf-8", stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        print(result.stdout, end="", flush=True)
        result.check_returncode()
        evidence = {"result": "PASS", "test": "actual-production-kotlin-jvm",
                    "source": SOURCE.relative_to(ROOT).as_posix(),
                    "sha256": hashlib.sha256(SOURCE.read_bytes()).hexdigest(),
                    "kotlinVersion": version, "java": str(java),
                    "elapsedSeconds": round(time.monotonic() - started, 3),
                    "stdout": result.stdout, "gradle": False, "apk": False,
                    "compileCommand": compile_command, "runCommand": run_command}
        if args.report:
            args.report.parent.mkdir(parents=True, exist_ok=True)
            args.report.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
