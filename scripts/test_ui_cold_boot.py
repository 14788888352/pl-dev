#!/usr/bin/env python3
"""Execute production Java boot wiring, without Android/Gradle or modeled ordering.

Boundary: extract complete handleLoadPackage, installCustomBottomBarEarlyHook,
installEarlyUiFeatures and process-filter methods from ModuleEntry. Android,
Xposed, individual feature installers and asynchronous Thread scheduling are
observable doubles. Monet's internal version/API/terms/cache gates belong to
its separate production tests; this suite proves wrapper delegation only.
"""
from pathlib import Path
import hashlib
import json
import os
import re
import subprocess
import tempfile

from ci.jvm_runtime import java_executable

ROOT = Path(__file__).resolve().parents[1]
FIXTURE = ROOT / "scripts/fixtures/ui_cold_boot/BootHarness.java"
ENTRY = ROOT / "app/src/main/java/t/mma/ModuleEntry.java"


def method(source, name):
    # Mask strings/comments while retaining offsets for exact source extraction.
    masked = re.sub(r'"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|//[^\n]*|/\*.*?\*/',
                    lambda m: " " * len(m[0]), source, flags=re.S)
    match = re.search(r'(?:public|private)\s+(?:static\s+)?[\w.<>]+\s+' + name + r'\s*\([^)]*\)(?:\s+throws\s+\w+)?\s*\{', masked)
    assert match, name
    start = match.start()
    depth = 1
    end = match.end()
    while depth:
        depth += (masked[end] == "{") - (masked[end] == "}")
        end += 1
    return source[start:end]


def main():
    source = ENTRY.read_text(encoding="utf-8")
    names = ["handleLoadPackage", "isWeChatPackage", "isMainProcess", "isAppBrandProcess",
             "installCustomBottomBarEarlyHook", "installEarlyUiFeatures"]
    extracted = "\n".join(method(source, name) for name in names)
    early = re.search(r'                        try \{\s*MonetEngineFeature\.installEarly8080.*?\n                        \}', extracted, re.S)
    assert early, "Missing real isolated early installer"
    # Include its complete catch, not just the try body.
    complete = re.search(re.escape(early[0]) + r' catch \(Throwable error\) \{.*?\n                        \}', extracted, re.S)[0]
    launch = 'new Thread(() -> initModule(app, lpparam), "Hchat-Init").start();'
    assert extracted.count(launch) == 1
    variants = {"current": extracted,
                "early-after-thread": extracted.replace(complete, "", 1).replace(launch, launch + "\n" + complete, 1),
                "uncaught-early": extracted.replace(complete, 'MonetEngineFeature.installEarly8080(app, resolveHostClassLoader(app, lpparam));', 1),
                "missing-init": extracted.replace(launch, "", 1)}
    scaffold = '''package t.mma;
class ModuleEntry {
 static final String TAG="entry", WECHAT_PKG="com.tencent.mm";
 void installHotUpdateEarlyHook(XC_LoadPackage.LoadPackageParam p){ Trace.add("hot-hook"); }
 void installTabletEarlyHook(XC_LoadPackage.LoadPackageParam p){ Trace.add("tablet-hook"); }
 void installStartupSyncRecoveryHook(XC_LoadPackage.LoadPackageParam p){ Trace.add("recovery-hook"); }
 void installAppBrandProcessHook(XC_LoadPackage.LoadPackageParam p){ Trace.add("appbrand-hook"); }
 ClassLoader resolveHostClassLoader(Context c, XC_LoadPackage.LoadPackageParam p){ return p.classLoader; }
 ClassLoader resolveTinkerClassLoader(Object o){ return null; }
 void initModule(Context c, XC_LoadPackage.LoadPackageParam p){ Trace.add("init-body"); }
'''
    java = Path(java_executable(ROOT.parent / ".toolchain"))
    javac = java.with_name("javac.exe" if os.name == "nt" else "javac")
    with tempfile.TemporaryDirectory(prefix=".generated-", dir=FIXTURE.parent) as tmp:
        tmp = Path(tmp)
        for name, body in variants.items():
            target = tmp / name
            target.mkdir()
            (target / "t/mma").mkdir(parents=True)
            entry = target / "ModuleEntry.java"
            entry.write_text(scaffold + body + "\n}", encoding="utf-8")
            result = subprocess.run([str(javac), "-encoding", "UTF-8", "-d", str(target),
                                     str(entry), str(FIXTURE)], capture_output=True, text=True, timeout=40)
            assert result.returncode == 0, name + " compile failed:\n" + result.stderr
            result = subprocess.run([str(java), "-cp", str(target), "t.mma.BootHarness"],
                                    capture_output=True, text=True, timeout=20)
            if name == "current":
                assert result.returncode == 0, result.stdout + result.stderr
                print(result.stdout.strip())
            else:
                assert result.returncode != 0 and ("AssertionError" in result.stderr or "LinkageError: fixture" in result.stderr), name + " mutant survived"
                print("PASS rejected compiled behavioral mutant: " + name)
    print(json.dumps({"production_sha256": hashlib.sha256(source.encode()).hexdigest(),
                      "executed_complete_methods": names, "scope": "real boot wrapper; feature/Android doubles, not device or Monet gate test"}))


if __name__ == "__main__":
    main()
