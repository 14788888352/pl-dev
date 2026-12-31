# Native startup / real storage contract

`python3 -B scripts/test_home_native_startup_storage.py --mutants`

The default invocation uses current working-tree production sources, compiles them against the genuine Android SDK37, and runs normal behavior in fresh JVMs.
The optional `--mutants` adds exactly three compiled negative controls: the original invalid Native store name, bypassed runtime registration in DexMethodCache, and a weakened runtime name gate in HchatStorage.
Only executed assertions with `HOME_NATIVE_STARTUP_ASSERT42` and exit 42 count as negative-control rejection; compiler/linkage errors never count.
There is no static-only mode, Git/ref lookup, network fetch, Gradle, dependency-cache repair, device requirement, or fake HchatStorage/prefs layer.

## Actual production closure

- Whole, unmodified Native, DexMethodCache, HchatStorage, WalletBalanceSource, ConversationGroupingExclusion, KavaReflector and project KavaRef compatibility sources.
- Real SHA-256-locked K2 2.4.0 / KavaRef / DexKit / coroutines dependencies from the existing panel dependency cache.
- TextStatus, HomeSidePanelStatusUiState and WeLogger are exact declarations sliced from current production HostBridge/Profile/Resources, not rewritten fixture models; whole input hashes and declaration hashes are recorded.

The startup assertion runs **before either native installer executes**.
It checks that install returns its published live Owner, status remains Loading, exactly two distinct status/wallet installers are queued, runtime classification creates its marker on an actual filesystem, close cancels the owned jobs and clears current, and reinstall can continue without old close retiring its replacement.
No WeChat status, service, wallet, enum, cache or query ABI is fabricated for this regression.

Separate JVMs verify legal names, still-rejected illegal names, an ordinary user-settings positive backup control, persisted runtime markers and exclusion of unopened runtime stores after restart.
Tests use newly created real directories, and `--work <empty-directory>` preserves generated sources, classes, JVM data, compiler logs, behavioral logs and evidence.json.

## Explicit boundaries

- Android **execution** is a JVM fixture; SDK37 **compilation** uses the actual android.jar and never the Android execution fixtures.
- FastKV is an explicit fake backend: in-memory values plus a sentinel `.kva` file, **not actual FastKV binary IO, mmap, durability or multiprocess behavior**.
  Real HchatStorage performs all namespace checks, runtime marker writes and backup classification/enumeration.
- Scheduler records queued tasks and their ownership/cancellation; installers deliberately never run.
- Xposed is a compile/recording boundary, not ART hooking.
- FeatureContext, WeChatVersionApi, WeChatApis and HLog are explicit host compile ports.
  Runtime-key construction, real account discovery, installer ABI, UI rendering, ART/R8 and device behavior are outside this startup test.

## Isolated baseline overlay

`--source-root <directory>` is an explicit source **overlay**.
Files present at their repository-relative locations override current inputs; absent inputs come from the current working tree.
This supports placing only the old Native source under `app/src/main/java/t/mma/hooks/items/homesidepanel/original/HomeSidePanelNative8080.kt` while keeping real current storage and all other production sources.
The script itself reads no Git objects and depends on no historical ref.
Evidence records every selected absolute input path and hash.

Example, after independently placing a baseline Native single-source snapshot:

```sh
python3 -B scripts/test_home_native_startup_storage.py --source-root /tmp/baseline-native --work /tmp/startup-red
python3 -B scripts/test_home_native_startup_storage.py --mutants --work /tmp/startup-green
```

The baseline must compile and then terminate at `HOME_NATIVE_STARTUP_ASSERT42` with `Invalid runtime store name`, unpublished current, Error status and zero installer schedules.
Merely failing to compile is an infrastructure failure, not baseline reproduction.
