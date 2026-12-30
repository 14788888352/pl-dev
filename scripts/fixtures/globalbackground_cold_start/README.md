# Cold-start JVM fixture boundary

Run `python scripts/test_globalbackground_cold_start.py` with the repository's
existing `JAVA_HOME` and `KOTLIN_LIB_DIR` toolchain configuration.
No Gradle, network, SDK installation, sleeps or device are involved.

## Executed production

- Complete `GlobalBackgroundRuntime` class, production Settings/Store, policy,
  feature, preference runtime owner, resource scope and status-bar code.
- The existing `test_globalbackground_1970.py` source list and platform fixtures
  are imported unchanged. The new test overrides only Android/platform edges,
  host-version service, error sink and deterministic Owned queue boundaries.
- Actual Store opens a real small file. BitmapFactory controls null, success,
  exception and an action between decode and the real runtime's receipt.
- Saved queued jobs can deliberately be delivered after close, revision change
  or host removal. An isolated window test rejects one executor submission to
  prove that the attached-window main-thread compensation makes a real attempt.
- Three mutants are separately compiled and executed: retry disabled, version
  gate open, generation check removed. Only an executable assertion exit 42
  counts as rejection; compiler failure or other process errors fail the test.

## Beauty scope (explicitly partial class)

Complete production `install`, `updateBackgroundHooks`, version gate,
`hookOnce` and `reportHookFailure` methods are extracted at execution time and compiled unchanged in an
observable host shell. Installers/class availability and task delivery are
boundaries; the six-install dispatch, preload callback, member deduplication
and registered resource cleanup execute production method bodies.
The whole Beauty renderer class, Android drawing and actual Xposed dispatch
are outside this suite. The resume trigger shell invokes the extracted update
method; it is not a complete compilation of the Activity hook installer.

The script prints hashes of the complete runtime and extracted Beauty methods
and rejects production changes detected during the respective run.
