#!/usr/bin/env bash
# Optional: build app/src/main/assets/alpine.img from an OCI image so the
# guest can run apk/apt and install packages with a real Alpine userland.
# Run this on Linux or macOS (on Windows golinux save currently fails while
# cleaning its temp dir).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
IMAGE="${1:-alpine:3.22}"
OUT="$ROOT/app/src/main/assets/alpine.img"

cd "$ROOT/go"
go run github.com/goccy/go-linux/cmd/golinux@v0.1.1 save -o "$OUT" "$IMAGE"
ls -lh "$OUT"
echo "Now rebuild: ./gradlew assembleDebug"
