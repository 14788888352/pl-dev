# Settings open failure contract fixture

`test_settings_open_failure.py` extracts the current production `closePage` and
`reportOpenFailure` declarations and compiles them into a small probe class.
`Android.kt`, `Activity.kt`, `View.kt`, `Widgets.kt` and `R.kt` are explicit JVM
doubles only; they are never used for the API 36/37 compile.
`XposedPort.kt`, `HLogPort.kt`, `OwnerPort.kt` and `ComposeViewPort.kt` are
project ports compiled against the real Android platform jars for the SDK
checks.

The JVM harness covers all four fixed stages (`Owner`, `资源`, `ComposeView`,
`Composition`), original Throwable identity, cleanup suppression and logging,
Toast failure isolation, Composition disposal, and the absence of an attached
full-screen page after ordinary failure.  `--mutant` removes only the Toast
block from a temporary extracted source and requires exit 42.
