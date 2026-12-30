# Feature startup boundary

The runner compiles the complete production `HomeSidePanelFeature.kt`, the real
`FeatureResourceScope.kt`, production `KavaReflector`, its compatibility classes
and the real prepared KavaRef libraries. No production declaration is extracted.

Android preferences/PackageManager, BaseFeature registration, Runtime rendering,
QuickRead, Native8080 and public API subscriptions are explicit observable edges.
The separate 3220 Runtime suite covers actual Drawer/Host/Gesture rendering;
this suite measures Feature ownership and optional-service fault propagation.

`--expect-legacy-failure` records the pre-isolation defect: each optional service
exception tears down the complete UI owner. It is a baseline evidence mode,
not a successful fixed-behavior result. Normal mode requires optional faults to
preserve the pure UI only on the precise target build, with legacy behavior held.

## Execution

Run `python -B scripts/test_home_side_panel_feature_start.py` with the repository's
prepared `JAVA_HOME`, `KOTLIN_LIB_DIR` and `MONET_TEST_DEPS` dependencies.
`HCHAT_TEST_TMP` selects the temporary parent; no dependency is downloaded.
Use a fresh `--work-dir PATH` to preserve sources, arguments, classes and logs.
The runner snapshots every compiled source, then rejects production changes
detected between the beginning and end of the run.

Normal mode executes:

- Disabled installation, preference ownership, event forwarding, repeated enable,
  disable/re-enable, idempotent destruction and retired callbacks.
- Cold/warm failures at QuickRead, Native8080, lifecycle subscription, chat
  subscription and current-activity lookup; every later stage is still attempted.
- A second off/on while each fault persists, followed by another off/on after
  recovery, proving each user enable retries once with no background retry queue.
- Synchronous disable inside each optional stage, including owners/subscriptions
  returned after scope closure and immediate cleanup on late registration.
- Mandatory Runtime `false` and Throwable failures, plus synchronous replacement
  followed by a retired install result: the newer owner must survive both paths.
- All five optional failures on 8.0.78/3180 and 8.0.80/3221, preserving legacy
  QuickRead-first construction order and serial fail-closed behavior.

Eight independent mutants are compiled from the complete Feature and executed:
five restore propagation for one optional stage, one opens the precise-version
gate, and two restore unconditional stop after a retired mandatory failure.
Only exit 42 plus exactly one expected `FEATURE_BEHAVIOR_ASSERT:<scenario>` line
counts as rejection; a compiler failure, unexpected exception or different
assertion fails the runner. `--skip-mutants` runs the production matrix alone.

`--source-revision REV --expect-legacy-failure` reads only the complete Feature
from git without editing the checkout, for reproducible pre-fix evidence.
The report records both current production hashes and the compiled Feature hash.

## Scope limits

The version-support service is an explicit PackageManager-backed edge, rather
than a compilation of the Compose-dependent settings object. BaseFeature is a
small registration/cleanup boundary, not the real Dex scheduler. Runtime's
retired-owner gate is modeled here; the separate Runtime suite executes it.
This suite does not execute real QuickRead/DexKit/native internals, Android
Compose, Xposed, an APK or a device and does not establish the cause of a
particular user's on-device failure.
