#!/usr/bin/env bash
set -euo pipefail

project_dir=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
source_dir="$project_dir/app/src/main/cpp/silk_codec"
output_root="$project_dir/app/src/main/jniLibs"
build_root="${RUNNER_TEMP:-${TMPDIR:-/tmp}}/hchat-silk-native"
ndk_root=${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}

if [[ -z "$ndk_root" || ! -d "$ndk_root" ]]; then
  echo "缺少 Android NDK：请设置 ANDROID_NDK_HOME 或 ANDROID_NDK_ROOT" >&2
  exit 1
fi

ndk_build=${NDK_BUILD:-$ndk_root/ndk-build}
if [[ ! -x "$ndk_build" ]]; then
  echo "找不到 ndk-build：$ndk_build" >&2
  exit 1
fi

test -f "$source_dir/Android.mk"
test -f "$source_dir/Application.mk"
rm -rf -- "$build_root"
mkdir -p "$build_root" "$output_root"

"$ndk_build" \
  NDK_PROJECT_PATH="$project_dir" \
  APP_BUILD_SCRIPT="$source_dir/Android.mk" \
  NDK_APPLICATION_MK="$source_dir/Application.mk" \
  NDK_OUT="$build_root/obj" \
  NDK_LIBS_OUT="$output_root" \
  APP_ABI='arm64-v8a armeabi-v7a' \
  V=0

readelf_bin=${LLVM_READELF:-$ndk_root/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf}
for abi in arm64-v8a armeabi-v7a; do
  so="$output_root/$abi/libsilk_codec.so"
  test -s "$so"
  test -x "$readelf_bin"
  "$readelf_bin" -h "$so" | grep -E 'Class:|Machine:'
  if "$readelf_bin" -lW "$so" | awk '$1 == "LOAD" { print $NF }' | grep -Ev '^0x4000$' >/dev/null; then
    echo "${so} 的 LOAD 段未全部按 16KB 对齐" >&2
    exit 1
  fi
done

printf 'Silk native 双 ARM 库已生成：\n'
ls -lh "$output_root/arm64-v8a/libsilk_codec.so" \
  "$output_root/armeabi-v7a/libsilk_codec.so"
