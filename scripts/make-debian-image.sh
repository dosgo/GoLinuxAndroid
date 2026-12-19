#!/usr/bin/env bash
# Build app/src/main/assets/debian.img from a Debian slim OCI image, the
# glibc-based alternative to alpine.img (preinstalled OpenSSH, e2fsprogs and
# ca-certificates). Run on Linux/WSL; the second stage (bundle-debian-packages.sh)
# runs as root and needs qemu-user-static and erofs-utils.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
IMAGE="${1:-docker.m.daocloud.io/library/debian:trixie-slim}"
OUT="$ROOT/app/src/main/assets/debian.img"

cd "$ROOT/go"
go run -tags "experimental_smp experimental_basicblock" \
  github.com/goccy/go-linux/cmd/golinux save -o "$OUT" "$IMAGE"
ls -lh "$OUT"
echo "Next: sudo bash scripts/bundle-debian-packages.sh $OUT (writes ${OUT}.gz)"
