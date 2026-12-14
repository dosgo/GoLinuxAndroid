#!/bin/sh
# Same-workload CPU/IO benchmark for GoLinux (go-linux JIT) and Podroid (QEMU TCG).
# Run inside the guest over SSH:
#   GoLinux:  ssh -p 2222 root@127.0.0.1        (password: golinux)
#   Podroid:  ssh -p 9922 root@<phone-ip>       (password: podroid)
# then: sh bench.sh
set -u

T=/tmp/glbench.$$
mkdir -p "$T" || exit 1

now() { cut -d' ' -f1 /proc/uptime; }
ms() { awk -v a="$1" -v b="$2" 'BEGIN { printf "%.0f", (b - a) * 1000 }'; }

measure() {
  name="$1"
  shift
  a=$(now)
  "$@" >/dev/null 2>&1
  b=$(now)
  printf '%-18s %8s ms\n' "$name" "$(ms "$a" "$b")"
}

echo "=== GoLinux / Podroid benchmark ==="
echo "kernel: $(uname -srm 2>/dev/null)"
echo "cpus:   $(nproc 2>/dev/null || grep -c '^processor' /proc/cpuinfo)"
if command -v free >/dev/null 2>&1; then
  free -m 2>/dev/null | head -2
fi
echo "disk:   $(df -h / 2>/dev/null | tail -1)"
echo

measure "dd write 32MB"  sh -c "dd if=/dev/zero of=$T/bench.bin bs=1M count=32 2>/dev/null"
measure "dd read 32MB"   sh -c "dd if=$T/bench.bin of=/dev/null bs=1M 2>/dev/null"
measure "sha256 32MB"    sha256sum "$T/bench.bin"
measure "seq+sort 200k"  sh -c "seq 1 200000 | sort -r > $T/lines.txt"
measure "sort 200k"      sh -c "sort $T/lines.txt > /dev/null"

echo
echo "--- repeats (3x, ms) ---"
i=1
while [ "$i" -le 3 ]; do
  a=$(now); sha256sum "$T/bench.bin" >/dev/null 2>&1; b=$(now)
  printf 'sha256 #%s  %s ms\n' "$i" "$(ms "$a" "$b")"
  a=$(now); sort "$T/lines.txt" >/dev/null 2>&1; b=$(now)
  printf 'sort   #%s  %s ms\n' "$i" "$(ms "$a" "$b")"
  i=$((i + 1))
done

rm -rf "$T"
