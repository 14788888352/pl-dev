#!/bin/sh
set -eu

# One signed APK per release. Keep the old "main" alias for latest.
repo="14788888352/pl-dev"
apk="Hchat-release-signed.apk"
case "${1:-}" in
  ''|main|latest) tag="" ;;
  v[0-9]*) tag="$1" ;;
  *) printf '用法: %s [v版本号]\n' "$0" >&2; exit 2 ;;
esac
if [ "$#" -gt 1 ]; then
  printf '用法: %s [v版本号]\n' "$0" >&2
  exit 2
fi

cd "$(dirname "$0")/.."
mkdir -p dist
if [ -z "$tag" ]; then
  tag="$(gh release view --repo "$repo" --json tagName --jq .tagName)"
  test -n "$tag"
fi
gh release download "$tag" --repo "$repo" --pattern "$apk" --dir dist --clobber
test -s "dist/$apk"
printf '已下载: dist/%s\n来源: %s %s\n' "$apk" "$repo" "$tag"
