# Silk Codec native source

This directory is the Android JNI source from
[YunJavaPro/Silk-Codec-Android](https://github.com/YunJavaPro/Silk-Codec-Android),
tag `v1.0.6`, commit
`c09fc1f534c7435c7b4c11a84a4632c6d177e1b9`.

Hchat keeps the source here so the two packaged ARM libraries can be rebuilt
without relying on a prebuilt binary. The only Hchat codec-policy change in
this copy is the shared offline encoder defaults in `silk_codec.cpp`:

- target bitrate: `100000` bps, the Silk SDK's `MAX_TARGET_RATE_BPS`;
- complexity: `2`, the highest complexity implemented by this SDK;
- DTX and in-band FEC remain disabled for file conversion.

`scripts/build_silk_native.sh` rebuilds `arm64-v8a` and `armeabi-v7a` with
Android NDK 26.3 and checks 16KB ELF LOAD alignment. The upstream Apache 2.0
license is included as `LICENSE`; individual source files retain their own
third-party notices.
