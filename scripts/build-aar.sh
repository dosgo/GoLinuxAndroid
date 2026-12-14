#!/usr/bin/env bash
# Rebuild app/libs/golinux.aar from go/mobile using gomobile.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export ANDROID_HOME="${ANDROID_HOME:-C:/Users/DosGo/AppData/Local/Android/Sdk}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-D:/toolchain/ndk/android-ndk-r27c}"

if ! command -v gomobile >/dev/null 2>&1; then
  echo "gomobile not found; run: go install golang.org/x/mobile/cmd/gomobile@latest" >&2
  exit 1
fi
if [ ! -d "$ANDROID_NDK_HOME" ]; then
  echo "ANDROID_NDK_HOME not found: $ANDROID_NDK_HOME" >&2
  exit 1
fi

mkdir -p "$ROOT/app/libs"
cd "$ROOT/go"
gomobile bind \
  -target=android/arm64 \
  -androidapi 26 \
  -javapkg=com.dosgo.golinux \
  -ldflags "-extldflags=-Wl,-z,max-page-size=16384" \
  -o "$ROOT/app/libs/golinux.aar" \
  ./mobile

ls -lh "$ROOT/app/libs/golinux.aar"
