# GroupBar 3220 late-install regression

This fixture executes the **complete unmodified production** `GroupBarFeature`,
`GroupBarRuntime`, `GroupBarHooks`, `GroupBarOptions`, `WeChatCurrentActivityApi.java`,
`KavaReflector.kt` and five KavaRef compatibility sources using cached KavaRef 1.1.0.

Explicit observable ports replace Android scheduling/View trees, Xposed registration,
host ABI resolution, Compose drawing, filtering/database subscriptions and feature
framework services. The real Runtime's install/preference/restore/bootstrap/attach/
close bodies are compiled as-is. This test does not prove Android rendering, DEX/R8,
native database behavior, or device timing. The separate existing
`check_group_bar_sdk.py` compiles the entire production groupbar/settings closure
against real Android SDK and Compose, with unrelated project-service ports only.

## Reproduction

The launcher executes `onResume()` **before both** the real Java CurrentActivityApi
and production Feature are installed. Installing CurrentActivityApi leaves its weak
reference empty; no replay or synthetic resume occurs. A valid, attached/focused
launcher with an adapter is already in the native static accessor. Baseline never
mounts; the same running feature mounts after a genuine pause/resume control.

Baseline commit: `d2e7d268096b25cf643f66908e3074eb8e27487e`.
Baseline Runtime SHA-256:
`f92df65d0d7e323cd9c0d05db82855373b7881252d01419668f7c37b1cf323b2`.
The observed result is preserved in `baseline-red.txt`.

## Commands

Provide existing `JAVA_HOME` (JDK21), `KOTLIN_LIB_DIR` (K2/stdlib/reflect/coroutines),
`MONET_TEST_DEPS` or `WEKIT_PANEL_TEST_DEPS` (both pinned KavaRef jars).
`HCHAT_TEST_TMP` is optional and defaults to the system temporary directory.
No downloads or Gradle are performed.

```sh
python3 scripts/test_group_bar_cold_start.py
python3 scripts/test_group_bar_cold_start.py --mutant missing-native
python3 scripts/test_group_bar_cold_start.py --mutant wrong-gate
python3 scripts/test_group_bar_cold_start.py --mutant unfocused-native
python3 scripts/test_group_bar_cold_start.py --mutant stale-probe
```

`--expect-baseline-red` applies only to unfixed production. A baseline or compiled
mutant succeeds as a negative control **only** after Java exits 42 and writes the
expected behavior assertion marker. Compilation/setup failures, unrelated exit
codes, missing markers and wrong assertion identities all fail the Python runner.
Mutants are temporary source copies; the runner verifies production byte hashes
remain unchanged.

## Coverage

- Current API first for ListView and RecyclerView, repeated resumes deduplicated.
- Runtime first, real MainUI owner destroy, unrelated current Activity priority.
- Both late-install lists mount without another lifecycle event after the fix.
- Native host/adapter delayed readiness and exact existing startup retry budget:
  one initial lookup plus restore-triggered restart of 28 attempts, ending 5814ms.
- Null/wrong/finishing/destroyed/unfocused/unattached native host rejection, with
  zero composition/session creation.
- 8.0.78/3180 and mismatched name/code pairs make zero native calls and preserve
  the original later-resume recovery behavior.
- Disable/re-enable task ownership, forcibly delivered retired callbacks, complete
  close cancellation, fixed 10 fixture hook handles (3 real API + 7 real Runtime).
- Original native accessor Throwable/cause retained and logged once per Runtime.
- Layout independent of delayed database restore; close rejects late completion.
- Bootstrap-owned source detach releases listeners, session and composition.
