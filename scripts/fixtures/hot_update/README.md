# Hot-update JVM fixtures

Run from the repository root:

```sh
python3 -B scripts/test_hot_update.py
```

This offline harness compiles the unmodified production
`DisableHotUpdateFeature.kt`, `DisableHotUpdateSettings.kt`, and
`DexMethodCache.kt`. It uses the existing `ci.jvm_runtime.java_executable`
resolver (`JAVA`, `JAVA_HOME`, PATH, then the local bundled JDK) and
`KOTLIN_LIB_DIR` (local fallback `.toolchain/folded-kotlin`). Strict ABI
negative controls also use the selected JDK's existing `javac`.
No Gradle invocation or network resolution occurs.

## Exact target behavior

The 8.0.80/3220 host doubles use the verified ABIs:

- private instance `void TinkerLoader.tryLoadPatchFilesInternal(TinkerApplication, Intent, Guard[])`
- public static `void ShareIntentUtil.setIntentReturnCode(Intent, int)`
- public instance `int f56.b.b(String, String)`

The Xposed double records actual `Method` registrations, exposes hook/unhook
failure injection, and dispatches the installed production callbacks around
observable original-body counters. Assertions never read private production
state. Two independent child-first host ClassLoaders demonstrate actual
Method/Class identity isolation.

The `f56.c -> sn0.v.a -> f56.b.a -> sn0.v.b -> super.b` fixture executes
the verified Java-level control flow: original zero allows bind/start;
blocked `-1` preserves outer MD5 bookkeeping, conditional-stop branch,
subclass reporting and rejection notification while skipping bind/start.
It is a synthetic service/MD5/reporter model, not Android service execution,
an extracted APK method body, ART/Xposed execution, or device acceptance.
The loader fixture similarly models the retained outer timing/Intent lifecycle.

Strict-ABI tests compile 11 same-name malformed Java hosts with wrong
parameter/static/access/return properties, plus three missing-class loaders.
Ordinary File processing, network callbacks, update/rollback consumers, MD5
helper, legacy result notification and wrong overloads remain negative controls.

The Feature/Core, scheduler, preferences, Android, DexKit and KavaReflector
surfaces are deterministic fixture doubles. The actual production scheduler's
bounded retries are represented by an explicitly pumped seven-attempt ticket;
this harness validates the feature's ticket stage, return value and cancellation
contract, not scheduler timing. Existing scheduler and Kava SDK tests remain
separate integration checks.

`ModuleEntry.java` is checked by a source-wiring contract with six rejected
targeted mutations (before, after, subprocess registration, legacy call,
DexKit inside target, fall-through). It is not presented as full Java compilation.

## Historical red tests

Preserve the old production behavior without checking out or editing sources:

```sh
python3 -B scripts/test_hot_update.py --source-ref 679cb08 --report-name baseline-final \
  --cases baseline-enabled baseline-disabled baseline-dynamic-off baseline-late-retry early-contract
```

This command is expected to fail. The first two cases are controls; the old
callbacks still suppress originals after disabling, a failed late hook is never
retried after its loader was marked installed, and the early path is empty.
The old late-pipeline candidates are explicitly synthetic structural doubles
under `com.tencent.mm.plugin.hp.fixture`, separate from the exact target ABI.
The `legacy` and `legacy-cache` cases retain those structures as controls for
the unchanged 8.0.78 path and execute the real production descriptor cache.

Reports, source snapshots, input SHA-256 values, compiler/JVM logs,
generated ABI variants and JUnit XML all remain in ignored
`build/reports/hot-update-tests/<report-name>/`.
