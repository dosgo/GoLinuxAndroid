#!/usr/bin/env bash
# Run as root on Linux/WSL with qemu-user-static, erofs-utils and Python 3.
# Installs openssh-server, ca-certificates and libatomic1 into a saved Debian
# OCI image (the format written by `golinux save`) and points apt at a mirror
# reachable from China, then repacks the erofs filesystem and restores the
# go-linux image configuration trailer.
set -euo pipefail

image=$(realpath "${1:?Usage: bundle-debian-packages.sh path/to/debian.img}")
mirror="${APT_MIRROR:-http://mirrors.tuna.tsinghua.edu.cn}"
work=$(mktemp -d)
output=$(mktemp "$image.XXXXXX")
cleanup() {
  umount "$work/rootfs/proc" 2>/dev/null || true
  umount "$work/rootfs/dev" 2>/dev/null || true
  rm -rf -- "$work"
  rm -f -- "$output"
}
trap cleanup EXIT
mkdir -p "$work/rootfs"
fsck.erofs --extract="$work/rootfs" "$image" >/dev/null 2>&1

# Prefer a fast mirror for apt inside the image (the guest runs on phones in CN).
if [ -f "$work/rootfs/etc/apt/sources.list.d/debian.sources" ]; then
  sed -i "s|http://deb.debian.org|$mirror|g; s|http://security.debian.org|$mirror|g" \
    "$work/rootfs/etc/apt/sources.list.d/debian.sources"
fi
if [ ! -x /usr/bin/qemu-aarch64-static ]; then
  echo "qemu-aarch64-static is missing: install qemu-user-static" >&2
  exit 1
fi
cp /usr/bin/qemu-aarch64-static "$work/rootfs/usr/bin/qemu-aarch64-static"
echo 'nameserver 223.5.5.5' > "$work/rootfs/etc/resolv.conf"

# Register qemu-aarch64 with binfmt_misc when it is not registered yet.
if [ ! -e /proc/sys/fs/binfmt_misc/qemu-aarch64 ]; then
  echo ':qemu-aarch64:M::\x7fELF\x02\x01\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x02\x00\xb7\x00:\xff\xff\xff\xff\xff\xff\xff\x00\xff\xff\xff\xff\xff\xff\xff\xff\xfe\xff\xff\xff:/usr/bin/qemu-aarch64-static:F' \
    > /proc/sys/fs/binfmt_misc/register
fi

mount -t proc proc "$work/rootfs/proc"
mount --bind /dev "$work/rootfs/dev"
chroot "$work/rootfs" /bin/sh -c '
set -e
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
export DEBIAN_FRONTEND=noninteractive
apt-get update
apt-get install -y --no-install-recommends openssh-server ca-certificates libatomic1 e2fsprogs
rm -rf /var/lib/apt/lists/* /var/cache/apt/archives/*.deb /tmp/*
'
# The chroot bind mounts must not leak into the packed image.
umount "$work/rootfs/proc"
umount "$work/rootfs/dev"
find "$work/rootfs/proc" "$work/rootfs/dev" -mindepth 1 -delete 2>/dev/null || true
rm -f "$work/rootfs/usr/bin/qemu-aarch64-static"

mkfs.erofs -L go-linux-root "$work/debian.erofs" "$work/rootfs" >/dev/null
python3 - "$image" "$work/debian.erofs" "$output" <<'PY'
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

with open(sys.argv[3], "wb") as out, open(sys.argv[2], "rb") as fs:
    while True:
        block = fs.read(1 << 20)
        if not block:
            break
        out.write(block)
    out.write(trailer)
PY
chmod --reference="$image" "$output"
mv -f -- "$output" "$image"
# The APK bundles the gzipped image (keeps the repository file under
# GitHub's 100 MB limit); LinuxService inflates it on first start.
gzip -9 -n -c "$image" > "$image.gz"
rm -f -- "$image"
ls -lh "$image.gz"
