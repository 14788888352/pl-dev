#!/usr/bin/env python3
"""Focused real Native/Wallet/Profile/Kava regression, genuine SDK37 compilation; no Gradle.

Only Android execution, scheduler and native/service boundaries are explicit doubles.
--apk-only checks real DEX semantics independently of JVM native fixtures.
Failure42 is reserved for executed behavioral assertions, never compilation errors.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

import test_wekit_panel_native_8080 as native
import test_wekit_panel_original as suite
from check_voice_panel_native_apk import Dex

ROOT = Path(__file__).resolve().parents[1]
FIX = ROOT / "scripts/fixtures/home_status_3220"
CASES = ("status-pending", "status-retry", "wallet-late", "wallet-service", "wallet-readiness", "wallet-cancel", "wallet-switch", "wallet-service-error", "wallet-publish-race", "no-demand", "semantics", "failed-abi", "close")


def apk_evidence(path: Path) -> None:
    manifest = json.loads(native.MANIFEST.read_text(encoding="utf-8"))
    with path.open("rb") as stream:
        assert hashlib.file_digest(stream, "sha256").hexdigest() == manifest["sample"]["sha256"]
    wanted = ("classes3.dex", "classes11.dex", "classes12.dex", "classes13.dex")
    with zipfile.ZipFile(path) as archive:
        dex = {name: Dex(archive.read(name)) for name in wanted}
    status = dex["classes12.dex"]
    refs = native.references
    assert "Ljq4/m0;->O()Ljq4/b;" in refs(status, "Ljq4/m0;->H()Lbr4/a;")[0]
    assert "Lzq4/x;->d(Ljava/lang/String;)Lvr4/h;" in refs(status, "Lbr4/c;->b(Ljava/lang/String;)Lvr4/h;")[0]
    assert "Lvr4/v;->I1(Ljava/lang/String;)Lvr4/h;" in refs(status, "Lbr4/f;->b(Ljava/lang/String;)Lvr4/h;")[0]
    assert "Las4/a;->field_ExpireTime:I" in refs(status, "Lvr4/a;->m0()Z")[1]
    assert "Lw41/od;->e()I" in refs(status, "Lvr4/a;->m0()Z")[0]
    assert "Lvr4/k;->u(Z)Lyr4/o0;" in refs(status, "Lhi0/j0;->a(Lhi0/j0;ZILjava/lang/Object;)Lyr4/o0;")[0]
    assert "Lcom/tencent/mm/protobuf/f;->parseFrom([B)Lcom/tencent/mm/protobuf/f;" in refs(status, "Lvr4/k;->u(Z)Lyr4/o0;")[0]
    assert "Las4/a;->field_TopicInfo:[B" in refs(status, "Lvr4/k;->n()[B")[1]
    getter = "Lfi5/n0;->c(Ljava/lang/Class;)Lfi5/m;"
    assert dex["classes13.dex"].defined[getter][0] == 9
    assert "calling getService(...)" in refs(dex["classes13.dex"], getter)[2]
    wallet = dex["classes3.dex"]
    assert getter in refs(wallet, "Lmn3/q;->a(Lmn3/p;ZZI)V")[0]
    callbacks = refs(wallet, "Lmn3/o;->call(Ljava/lang/Object;)Ljava/lang/Object;")
    assert getter in callbacks[0]
    assert "Lcom/tencent/mm/wallet_core/model/j1;->j(Lcom/tencent/mm/storage/u3;Ljava/lang/Object;)V" in callbacks[0]
    assert "Lcom/tencent/mm/storage/u3;->qg:Lcom/tencent/mm/storage/u3;" in callbacks[1]
    print("PASS exact APK 024c53bf: status dispatch/expiry/native topic PB, wallet exact service getter/query/native cache write", flush=True)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-root", type=Path, default=ROOT)
    parser.add_argument("--deps", type=Path)
    parser.add_argument("--android-jar", type=Path)
    parser.add_argument("--apk", type=Path)
    parser.add_argument("--apk-only", action="store_true")
    parser.add_argument("--case", choices=CASES)
    parser.add_argument("--work", type=Path)
    parser.add_argument("--mutant", choices=("pending-error", "drop-wallet-refresh", "wallet-epoch"))
    args = parser.parse_args()
    if args.apk:
        apk_evidence(args.apk)
    if args.apk_only:
        assert args.apk
        return
    chain = ROOT.parent / ".toolchain"
    deps = args.deps or Path(os.environ.get("WEKIT_PANEL_TEST_DEPS", str(chain / "wekit-panel-regression")))
    records = suite.dependencies.verify(deps)
    java = Path(suite.java_executable())
    android = args.android_jar or Path(os.environ.get("WEKIT_PANEL_ANDROID_JAR") or os.environ.get("ANDROID_JAR")
                                     or str(chain / "android-sdk/platforms/android-37.0/android.jar"))
    assert android.is_file(), "Supply genuine Android SDK37 android.jar"
    with zipfile.ZipFile(android) as archive:
        assert "android/os/Build$VERSION_CODES_FULL.class" in archive.namelist()
    compiler = [suite.classpath_file(deps, record) for record in records if record["role"] != "plugin"]
    dependencies = [path for path in compiler if any(token in path.name for token in
                    ("kavaref", "dexkit", "flatbuffers", "stdlib", "reflect", "coroutines-core", "annotations"))]
    source = args.source_root / "app/src/main/java"
    panel = source / "t/mma/hooks/items/homesidepanel/original"
    production = [panel / "HomeSidePanelNative8080.kt", panel / "HomeSidePanelWallet.kt", panel / "HomeSidePanelProfile.kt",
                  source / "t/mma/dexkit/DexMethodCache.kt", source / "t/mma/utils/KavaReflector.kt",
                  *(source / "t/mma/compat/kavaref").rglob("*.kt")]
    digests = {str(path.relative_to(args.source_root)): hashlib.sha256(path.read_bytes()).hexdigest() for path in production}
    def execute(folder: Path) -> None:
        folder.mkdir(parents=True, exist_ok=True)
        inputs_production = list(production)
        mutation_case = None
        if args.mutant:
            mutations = {
                "pending-error": ("HomeSidePanelNative8080.kt", "status-pending",
                    "if (statusFailed) HomeSidePanelStatusUiState.Error else HomeSidePanelStatusUiState.Loading",
                    "if (statusFailed) HomeSidePanelStatusUiState.Error else HomeSidePanelStatusUiState.Error"),
                "drop-wallet-refresh": ("HomeSidePanelWallet.kt", "wallet-late",
                    "refreshIf(pending)",
                    "Unit // compiled negative control drops the retained demand"),
                "wallet-epoch": ("HomeSidePanelWallet.kt", "wallet-publish-race",
                    "if (balanceEpoch == epoch) _updates.value = value",
                    "_updates.value = value"),
            }
            name, mutation_case, old, new = mutations[args.mutant]
            index = next(index for index, path in enumerate(inputs_production) if path.name == name)
            text = inputs_production[index].read_text(encoding="utf-8")
            assert text.count(old) == 1, "Precise compiled mutation site changed: " + args.mutant
            mutated = folder / name
            mutated.write_text(text.replace(old, new), encoding="utf-8")
            inputs_production[index] = mutated
        fixtures = {**native.BOUNDARIES, **native.ANDROID, **native.HOST}
        for old in ("core.kt", "api.kt", "service.kt", "service_native.kt", "wallet_plugin.kt", "wallet_plugin_api.kt", "wallet_query.kt"):
            fixtures.pop(old)
        host_bridge = (panel / "HomeSidePanelHostBridge.kt").read_text(encoding="utf-8")
        start = host_bridge.index("data class TextStatus(")
        end = host_bridge.index("\n)", start) + 2
        fixtures["TextStatus.kt"] = "package t.mma.hooks.items.homesidepanel.original\n" + host_bridge[start:end] + "\n"
        for name, text in fixtures.items():
            (folder / name).write_text(text, encoding="utf-8")
        custom = []
        for path in sorted(FIX.glob("*.kt")):
            copy = folder / path.name
            copy.write_bytes(path.read_bytes())
            custom.append(copy)
        common = [folder / name for name in native.BOUNDARIES if name not in ("core.kt", "api.kt", "service.kt", "service_native.kt")]
        common += [path for path in custom if path.name != "Checks.kt"]
        common.append(folder / "TextStatus.kt")
        host = [folder / name for name in native.HOST if name not in ("wallet_plugin.kt", "wallet_plugin_api.kt", "wallet_query.kt")]
        for phase, inputs, platform in (
            ("sdk37", [*inputs_production, *common, folder / "enum.kt", folder / "wallet_cache.kt"], [android]),
            ("jvm", [*inputs_production, *common, *host, *(folder / name for name in native.ANDROID), folder / "Checks.kt"], []),
        ):
            output = folder / phase
            output.mkdir(exist_ok=True)
            arguments = ["-no-stdlib", "-no-reflect", "-jvm-target", "17", "-nowarn", "-classpath",
                         os.pathsep.join(map(str, [*dependencies, *platform])), "-d", output, *inputs]
            argfile = folder / (phase + ".args")
            argfile.write_text("\n".join(map(suite.quoted_argument, arguments)), encoding="utf-8")
            print("RUN full production Native/Wallet/Profile/Cache/Kava: " + phase, flush=True)
            subprocess.run([str(java), "-Xmx640m", "-cp", os.pathsep.join(map(str, compiler)),
                            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True, timeout=120)
            if phase == "sdk37":
                print("PASS genuine Android SDK37 production compile: " + str(android), flush=True)
            else:
                for case in [mutation_case] if mutation_case else ([args.case] if args.case else CASES):
                    result = subprocess.run([str(java), "-cp", os.pathsep.join(map(str, [output, *dependencies])), "test.ChecksKt", case], timeout=45)
                    if args.mutant:
                        assert result.returncode == 42, f"Compiled {args.mutant} mutant needs behavior42, got {result.returncode}"
                        print("PASS compiled mutant rejected by HOME_STATUS_ASSERT42: " + args.mutant, flush=True)
                    elif result.returncode:
                        raise SystemExit(result.returncode)
        (folder / "production-sha256.json").write_text(json.dumps(digests, indent=2), encoding="utf-8")
    if args.work:
        execute(args.work)
    else:
        with tempfile.TemporaryDirectory(prefix="home-status-3220-") as tmp:
            execute(Path(tmp))
    assert digests == {str(path.relative_to(args.source_root)): hashlib.sha256(path.read_bytes()).hexdigest() for path in production}


if __name__ == "__main__":
    main()
