# MomentsCard 8.0.80 Improve ABI

APK: WeChat 8.0.80 / versionCode 3220, SHA-256 `024c53bfc192c463d56b66a676d9133f6d5b1cdcd435601d02d4f6632a333152`.

## Improve row binding

- Hook target class: `yk4.o2`, whose inherited `getDivider(): android.view.View` is declared by `yk4.d2`.
- Concrete method owner: `yk4.f2`; exact method `h(qw5.s0, el4.b, int): boolean`.
- DEX hierarchy: `yk4.f2 -> yk4.s2 -> yk4.d1 -> yk4.j2 -> yk4.o2 -> yk4.d2 -> android.widget.LinearLayout`.
- `yk4.f2.h` invokes `super yk4.o2.h(qw5.s0, el4.b, int):boolean`. An instance of `yk4.f2` is therefore both an `yk4.o2` target and a `ViewGroup`; the runtime checks `yk4.o2.isAssignableFrom(yk4.f2)` before registering the method hook.
- The post-hook styles the same row object (`param.thisObject`) only when it is both the target and concrete dispatch-owner type, then reads the inherited divider through `yk4.o2.getDivider()`.

The concern that these were unrelated superclass chains came from stopping at `yk4.d1`; `yk4.j2` connects that branch to `yk4.o2`. The DEX `invoke-super` and hierarchy agree with the runtime profile.

## Evidence and regression boundary

The DEX declarations and method body were checked from the APK with Android SDK `apkanalyzer` commands:

```powershell
apkanalyzer dex code --class yk4.f2 微信8.0.80.apk
apkanalyzer dex code --class yk4.o2 微信8.0.80.apk
apkanalyzer dex code --class yk4.d2 微信8.0.80.apk
apkanalyzer dex code --class yk4.s2 微信8.0.80.apk
apkanalyzer dex code --class yk4.d1 微信8.0.80.apk
apkanalyzer dex code --class yk4.j2 微信8.0.80.apk
```

`scripts/test_moments_card.py` compiles an isolated host hierarchy matching these DEX relationships and checks assignability, the exact `h(qw5.s0, el4.b, int):boolean` declaration, inherited divider lookup, and callback dispatch. It also exercises production card styling/restoration code. This fixture is not a live WeChat install or visual/click acceptance.
