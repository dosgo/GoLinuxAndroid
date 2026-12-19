#!/usr/bin/env bash
# Builds the two arm64 prebuilt native files used by the in-app terminal:
#   terminal-emulator/src/main/jniLibs/arm64-v8a/libtermux.so  (Termux JNI)
#   app/src/main/jniLibs/arm64-v8a/libgolinux-bridge.so       (PTY <-> socket relay)
# Requires the Android NDK (ANDROID_NDK_HOME).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NDK="${ANDROID_NDK_HOME:-${ANDROID_SDK_ROOT:-$ANDROID_HOME}/ndk/27.2.12479018}"
HOST_TAG="linux-x86_64"
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) HOST_TAG="windows-x86_64" ;;
  Darwin*) HOST_TAG="darwin-x86_64" ;;
esac
CC="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin/aarch64-linux-android26-clang"
[ -x "$CC" ] || CC="$CC.cmd"

TERMUX_OUT="$ROOT/terminal-emulator/src/main/jniLibs/arm64-v8a"
BRIDGE_OUT="$ROOT/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$TERMUX_OUT" "$BRIDGE_OUT"

"$CC" -shared -fPIC -O2 -Wall -Wextra -Werror \
  -Wl,-z,max-page-size=16384 -Wl,--gc-sections \
  -o "$TERMUX_OUT/libtermux.so" \
  "$ROOT/terminal-emulator/src/main/jni/termux.c"

"$CC" -O2 -Wall -Wextra -Werror -fPIE -pie \
  -Wl,-z,max-page-size=16384 -Wl,--gc-sections \
  -o "$BRIDGE_OUT/libgolinux-bridge.so" \
  "$ROOT/app/src/main/cpp/golinux-bridge.c"

ls -lh "$TERMUX_OUT/libtermux.so" "$BRIDGE_OUT/libgolinux-bridge.so"
