#!/usr/bin/env python3
"""Compile and execute the actual pure Kotlin branch-author viewport on the JVM.

No Gradle, Android, Compose, APK or device is used.  The production viewport and
heart layout are compiler inputs unchanged; the harness independently checks
transform math, focus-preserving pinch, clamp, inverse coordinates, reset and
circular hit testing.  Outputs stay outside the repository unless --report is
specified with an external path.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time

sys.dont_write_bytecode = True
import check_native_jump_bar_sdk as tools

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/t/mma/ui/miuix/BranchAuthorViewport.kt"
LAYOUT = ROOT / "app/src/main/java/t/mma/ui/miuix/BranchAuthorLayout.kt"
HARNESS = r'''
package t.mma.ui.miuix

import kotlin.math.abs
import java.util.Random

private fun near(actual: Float, expected: Float, epsilon: Float = 0.0001f) {
    check(abs(actual - expected) <= epsilon) { "expected=$expected actual=$actual" }
}
private fun finite(viewport: BranchAuthorViewport) {
    check(viewport.scale.isFinite() && viewport.offsetX.isFinite() && viewport.offsetY.isFinite())
    check(viewport.scale in 1f..4f)
}
private fun screen(content: Float, scale: Float, offset: Float): Float = content * scale + offset

fun main() {
    val viewport = BranchAuthorViewport()
    viewport.resize(1000f, 800f)
    check(viewport.scale == 1f && viewport.offsetX == 0f && viewport.offsetY == 0f)
    near(viewport.contentX(300f), 300f)
    near(viewport.contentY(200f), 200f)

    // Pinch focus conservation at a point that is not the origin.
    val focusX = 300f; val focusY = 200f
    viewport.zoom(2f, focusX, focusY)
    check(viewport.scale == 2f)
    near(viewport.contentX(focusX), focusX)
    near(viewport.contentY(focusY), focusY)
    near(viewport.offsetX, -300f); near(viewport.offsetY, -200f)
    finite(viewport)

    // Actual scale ratio is used at both limits, avoiding focus jumps.
    viewport.zoom(100f, 100f, 100f)
    check(viewport.scale == 4f)
    check(viewport.offsetX == -700f && viewport.offsetY == -500f)
    viewport.zoom(0.00001f, 100f, 100f)
    check(viewport.scale == 1f && viewport.offsetX == 0f && viewport.offsetY == 0f)
    finite(viewport)

    // Pan clamps to the exact scaled content bounds.
    viewport.zoom(2f, 500f, 400f)
    near(viewport.offsetX, -500f); near(viewport.offsetY, -400f)
    viewport.pan(10000f, 10000f)
    near(viewport.offsetX, 0f); near(viewport.offsetY, 0f)
    viewport.pan(-10000f, -10000f)
    near(viewport.offsetX, -1000f); near(viewport.offsetY, -800f)
    finite(viewport)

    // Invalid gesture samples are no-ops; invalid resize axes collapse translation safely.
    val state = listOf(viewport.scale, viewport.offsetX, viewport.offsetY)
    viewport.zoom(Float.NaN, Float.NaN, 0f)
    viewport.zoom(Float.POSITIVE_INFINITY, 0f, 0f)
    viewport.pan(Float.NaN, 0f)
    viewport.pan(0f, Float.NEGATIVE_INFINITY)
    check(state == listOf(viewport.scale, viewport.offsetX, viewport.offsetY))
    viewport.resize(Float.NaN, Float.POSITIVE_INFINITY)
    near(viewport.offsetX, 0f); near(viewport.offsetY, 0f)
    check(viewport.contentX(0f) == 0f && viewport.contentY(0f) == 0f)
    finite(viewport)

    // Resize preserves zoom but clamps against the new dimensions.
    viewport.resize(400f, 300f)
    check(viewport.scale == 2f)
    near(viewport.offsetX, 0f); near(viewport.offsetY, 0f)
    viewport.pan(-1000f, -1000f)
    near(viewport.offsetX, -400f); near(viewport.offsetY, -300f)
    viewport.resize(200f, 100f)
    near(viewport.offsetX, -200f); near(viewport.offsetY, -100f)
    check(viewport.scale == 2f)
    viewport.reset()
    check(viewport.scale == 1f && viewport.offsetX == 0f && viewport.offsetY == 0f)

    // Hit testing uses the same inverse transform and excludes points outside radius.
    viewport.resize(500f, 500f)
    val slot = BranchAuthorLayout.AvatarSlot(memberIndex = 7, x = 100f, y = 120f, radius = 30f)
    check(viewport.hit(slot, 100f, 120f))
    check(viewport.hit(slot, 130f, 120f))
    check(!viewport.hit(slot, 130.01f, 120f))
    viewport.zoom(2f, 100f, 120f)
    val transformedX = screen(slot.x, viewport.scale, viewport.offsetX)
    val transformedY = screen(slot.y, viewport.scale, viewport.offsetY)
    check(viewport.hit(slot, transformedX, transformedY))
    check(viewport.hit(slot, transformedX + slot.radius * viewport.scale, transformedY))
    check(!viewport.hit(slot, transformedX + slot.radius * viewport.scale + 0.01f, transformedY))
    check(!viewport.hit(slot, Float.NaN, transformedY))
    finite(viewport)

    // Very large inputs remain finite and bounded.
    viewport.resize(Float.MAX_VALUE, Float.MAX_VALUE)
    viewport.zoom(4f, 1f, 1f)
    viewport.pan(-Float.MAX_VALUE, Float.MAX_VALUE)
    finite(viewport)
    viewport.reset()
    check(viewport.contentX(Float.NaN) == 0f && viewport.contentY(Float.POSITIVE_INFINITY) == 0f)
    var gestureSamples = 0
    val random = Random(20261212L)
    for ((w, h) in listOf(320f to 360f, 1080f to 960f, 1920f to 620f, 180f to 900f, 1f to 1f)) {
        viewport.reset(); viewport.resize(w, h)
        repeat(10000) { step ->
            when (step % 4) {
                0, 1 -> {
                    val fx = random.nextFloat() * w
                    val fy = random.nextFloat() * h
                    val beforeX = viewport.contentX(fx)
                    val beforeY = viewport.contentY(fy)
                    val oldScale = viewport.scale
                    val oldX = viewport.offsetX
                    val oldY = viewport.offsetY
                    val factor = 0.25f + random.nextFloat() * 3f
                    viewport.zoom(factor, fx, fy)
                    val ratio = viewport.scale.toDouble() / oldScale.toDouble()
                    val candidateX = fx.toDouble() - (fx.toDouble() - oldX.toDouble()) * ratio
                    val candidateY = fy.toDouble() - (fy.toDouble() - oldY.toDouble()) * ratio
                    if (candidateX >= -w.toDouble() * (viewport.scale - 1) && candidateX <= 0) {
                        near(viewport.contentX(fx), beforeX, maxOf(0.001f, w * 0.000002f))
                    }
                    if (candidateY >= -h.toDouble() * (viewport.scale - 1) && candidateY <= 0) {
                        near(viewport.contentY(fy), beforeY, maxOf(0.001f, h * 0.000002f))
                    }
                }
                2 -> viewport.pan((random.nextFloat() - 0.5f) * w, (random.nextFloat() - 0.5f) * h)
                else -> if (step % 103 == 0) viewport.reset()
            }
            finite(viewport)
            check(viewport.offsetX <= 0 && viewport.offsetY <= 0)
            check(viewport.offsetX.toDouble() >= -w.toDouble() * (viewport.scale - 1) - 0.001)
            check(viewport.offsetY.toDouble() >= -h.toDouble() * (viewport.scale - 1) - 0.001)
            val cx = random.nextFloat() * w
            val cy = random.nextFloat() * h
            near(viewport.contentX(screen(cx, viewport.scale, viewport.offsetX)), cx, maxOf(0.001f, w * 0.000002f))
            near(viewport.contentY(screen(cy, viewport.scale, viewport.offsetY)), cy, maxOf(0.001f, h * 0.000002f))
            gestureSamples++
        }
    }

    // Every real seeded slot remains the same member target after parent zoom and pan.
    var slotChecks = 0
    for ((w, h) in listOf(320f to 360f, 1080f to 960f, 1920f to 620f, 180f to 900f, 1f to 1f)) {
        for (count in listOf(1, 2, 3, 10, 100, 499)) {
            val slots = BranchAuthorLayout.arrange(count, w, h, 123L)
            for (zoom in listOf(1f, 1.5f, 2f, 4f)) {
                viewport.reset(); viewport.resize(w, h)
                viewport.zoom(zoom, w * 0.41f, h * 0.63f)
                viewport.pan(-w * 0.13f, h * 0.17f)
                slots.forEach { current ->
                    val sx = screen(current.x, viewport.scale, viewport.offsetX)
                    val sy = screen(current.y, viewport.scale, viewport.offsetY)
                    val radius = current.radius * viewport.scale
                    check(viewport.hit(current, sx, sy)) { "center hit lost count=$count member=${current.memberIndex}" }
                    check(viewport.hit(current, sx + radius * 0.95f, sy))
                    check(!viewport.hit(current, sx + radius * 1.05f, sy))
                    check(!viewport.hit(current, sx + radius * 0.9f, sy + radius * 0.9f))
                    slotChecks += 4
                }
            }
        }
    }
    for (invalid in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
        check(!viewport.hit(slot.copy(x = invalid), 0f, 0f))
        check(!viewport.hit(slot.copy(y = invalid), 0f, 0f))
        check(!viewport.hit(slot.copy(radius = invalid), 0f, 0f))
        val old = listOf(viewport.scale, viewport.offsetX, viewport.offsetY)
        viewport.zoom(2f, invalid, 0f); viewport.zoom(2f, 0f, invalid)
        viewport.zoom(invalid, 0f, 0f); viewport.pan(invalid, 1f); viewport.pan(1f, invalid)
        check(old == listOf(viewport.scale, viewport.offsetX, viewport.offsetY))
    }
    check(!viewport.hit(slot.copy(radius = 0f), 0f, 0f))
    check(!viewport.hit(slot.copy(radius = -1f), 0f, 0f))
    println("PASS actual Kotlin viewport: $gestureSamples randomized gesture samples, $slotChecks seeded slot hit checks; " +
        "focus-preserving pinch, 1..4 scale, pan clamp, inverse coordinates, resize/reset, invalid samples, finite extremes")
}
'''


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--toolchain", type=Path, help="复用已有工具目录，绝不下载")
    parser.add_argument("--report", type=Path, help="可选 JSON 测试证据路径")
    args = parser.parse_args()
    if args.report and (args.report.resolve() == ROOT or ROOT in args.report.resolve().parents):
        parser.error("--report must be outside repository")
    for source in (SOURCE, LAYOUT):
        if not source.is_file():
            raise FileNotFoundError(source)
    toolchains = tools.existing_toolchains(args.toolchain)
    java, _ = tools.discover_jdk(toolchains)
    jars, _, version, stdlib, annotations = tools.discover_compiler(toolchains)
    started = time.monotonic()
    before = {source.relative_to(ROOT).as_posix(): hashlib.sha256(source.read_bytes()).hexdigest()
              for source in (SOURCE, LAYOUT)}
    with tempfile.TemporaryDirectory(prefix="hchat-branch-viewport-", dir=ROOT.parent) as temporary:
        temp = Path(temporary)
        harness = temp / "BranchAuthorViewportHarness.kt"
        harness.write_text(HARNESS, encoding="utf-8")
        output = temp / "classes"
        output.mkdir()
        classpath = os.pathsep.join(map(str, (stdlib, annotations)))
        compile_command = [str(java), "-Xmx384m", "-cp", os.pathsep.join(map(str, jars)),
                           "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-jvm-target", "17",
                           "-no-stdlib", "-no-reflect", "-classpath", classpath,
                           "-d", str(output), str(LAYOUT), str(SOURCE), str(harness)]
        compile_log = temp / "compile.log"
        with compile_log.open("w", encoding="utf-8") as stream:
            compile_result = subprocess.run(compile_command, stdout=stream, stderr=subprocess.STDOUT, timeout=90)
        diagnostics = compile_log.read_text(encoding="utf-8", errors="replace")
        print(diagnostics, end="", flush=True)
        compile_result.check_returncode()
        run_command = [str(java), "-Xmx384m", "-cp", os.pathsep.join((str(output), classpath)),
                       "t.mma.ui.miuix.BranchAuthorViewportHarnessKt"]
        run_log = temp / "runtime.log"
        with run_log.open("w", encoding="utf-8") as stream:
            result = subprocess.run(run_command, stdout=stream, stderr=subprocess.STDOUT, timeout=90)
        text = run_log.read_text(encoding="utf-8", errors="replace")
        print(text, end="", flush=True)
        result.check_returncode()
        after = {source.relative_to(ROOT).as_posix(): hashlib.sha256(source.read_bytes()).hexdigest()
                 for source in (SOURCE, LAYOUT)}
        if before != after:
            raise ValueError("Production source changed while compiling/executing; rerun settled snapshot")
        evidence = {"result": "PASS", "test": "actual-production-kotlin-jvm",
                    "sources": [SOURCE.relative_to(ROOT).as_posix(), LAYOUT.relative_to(ROOT).as_posix()],
                    "sha256": after, "sha256Before": before, "productionUnchanged": before == after,
                    "kotlinVersion": version, "java": str(java),
                    "elapsedSeconds": round(time.monotonic() - started, 3),
                    "stdout": text, "gradle": False, "apk": False,
                    "deviceTested": False, "gestureDeviceTested": False,
                    "compileCommand": compile_command, "runCommand": run_command}
        if args.report:
            if args.report.resolve() == ROOT or ROOT in args.report.resolve().parents:
                raise ValueError("--report must be outside repository")
            args.report.parent.mkdir(parents=True, exist_ok=True)
            args.report.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
