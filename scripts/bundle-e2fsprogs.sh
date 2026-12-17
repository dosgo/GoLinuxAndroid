#!/usr/bin/env bash
# Run as root on Linux with apk, erofs-utils and Python 3.
set -euo pipefail

image=$(realpath "${1:?Usage: bundle-e2fsprogs.sh path/to/alpine.img}")
work=$(mktemp -d)
output=$(mktemp "$image.XXXXXX")
trap 'rm -rf -- "$work"; rm -f -- "$output"' EXIT
mkdir "$work/rootfs"
fsck.erofs --extract="$work/rootfs" "$image"

# The target Alpine image supplies its own Alpine signing keys and repositories.
"${APK:-apk}" --root "$work/rootfs" --arch aarch64 --no-cache --no-scripts \
  add e2fsprogs e2fsprogs-extra

mkfs.erofs -L go-linux-root "$work/alpine.img" "$work/rootfs"
python3 - "$image" "$work/alpine.img" <<'PY'
import struct
import sys

with open(sys.argv[1], "rb") as original:
    original.seek(1024)
    superblock = original.read(128)
    original.seek(struct.unpack_from("<I", superblock, 36)[0] << superblock[12])
    trailer = original.read()

magic = b"go-linux image\n"
if not trailer.startswith(magic) or len(trailer) < len(magic) + 16:
    raise SystemExit("missing go-linux OCI image configuration")
_, length = struct.unpack_from("<QQ", trailer, len(magic))
if len(trailer) != len(magic) + 16 + length:
    raise SystemExit("invalid go-linux OCI image configuration length")

with open(sys.argv[2], "ab") as output:
    output.write(trailer)
PY
cat "$work/alpine.img" > "$output"
chmod --reference="$image" "$output"
mv -f -- "$output" "$image"
