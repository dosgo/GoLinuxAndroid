#!/bin/sh
# perf.sh - end-to-end performance report for the GoLinux guest.
#
# Run inside the guest (e.g. from the VS Code terminal):
#   sh /root/perf.sh
#
# The report answers two questions: how fast does a cold Go build run, and
# how responsive does the guest feel while that build is running. A build
# that looks fast on its own can still make an interactive session sluggish
# when every small operation (starting a command, saving a file, a timer
# wake-up, a loopback request) is delayed by CPU load.
#
# What it measures:
#   1. micro       - locks, atomics, goroutine/thread switches, timers, calls,
#                    interface dispatch, map/alloc (the JIT's optimisation points)
#   2. interactive - small foreground operations, idle: starting a shell
#                    command, saving a file, a 5ms timer wake-up, a loopback
#                    TCP round trip
#   3. cold build  - `go build encoding/json` with a cold cache (-p 4), per-tool
#                    breakdown via -toolexec
#   4. under load  - the same interactive operations while a cold `go build`
#                    runs in the background; the summary table shows idle vs
#                    load and the slowdown ratio
#
# The full raw output is saved to /tmp/perfbench/report.txt.
# Set SKIP_LOAD=1 to skip phases 3 and 4 (quick micro + idle interactive run).
set -u

D=/tmp/perfbench
mkdir -p "$D"
REPORT="$D/report.txt"
: > "$REPORT"

say() { echo "$@" | tee -a "$REPORT"; }

# --- locate the Go toolchain -------------------------------------------------
if [ -x /opt/go126/bin/go ]; then GOROOT=/opt/go126
elif [ -x /usr/lib/go/bin/go ]; then GOROOT=/usr/lib/go
else GOROOT=$(dirname "$(dirname "$(command -v go)")")
fi
GO="$GOROOT/bin/go"
export GOROOT PATH="$GOROOT/bin:$PATH"

say "=== GoLinux performance report ==="
say "date:        $(date -u '+%Y-%m-%d %H:%M:%S UTC' 2>/dev/null)"
say "kernel:      $(uname -srm 2>/dev/null)"
say "go:          $("$GO" version 2>/dev/null)"
say "cpus:        $(nproc 2>/dev/null)  load: $(cut -d' ' -f1-3 /proc/loadavg 2>/dev/null)"
say "memory:      $(awk '/^MemTotal:/{printf "%.0f MB", $2/1024}' /proc/meminfo 2>/dev/null)"

# --- embedded probe sources ---------------------------------------------------
cat > "$D/go.mod" <<'MODEOF'
module perfbench

go 1.26
MODEOF

cat > "$D/main.go" <<'GOEOF'
// perfbench measures what the user feels inside the GoLinux guest: how
// responsive small interactive operations are (idle and under a cold Go
// build) and the primitive costs (locks, atomics, goroutine/thread switches,
// timers, calls) that the JIT's optimisations target.
package main

import (
	"fmt"
	"io"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"sort"
	"sync"
	"sync/atomic"
	"time"
)

func main() {
	if len(os.Args) < 2 {
		fmt.Println("usage: perfbench micro|probe")
		os.Exit(2)
	}
	switch os.Args[1] {
	case "micro":
		micro()
	case "probe":
		probe()
	default:
		fmt.Fprintln(os.Stderr, "unknown mode", os.Args[1])
		os.Exit(2)
	}
}

func metric(name string, v float64, unit string) {
	fmt.Printf("metric %-32s %10.3f %s\n", name, v, unit)
}

// stats prints the p50, p95, p99 and max of ds.
func stats(prefix string, ds []time.Duration, unit string, scale float64) {
	if len(ds) == 0 {
		return
	}
	s := append([]time.Duration(nil), ds...)
	sort.Slice(s, func(i, j int) bool { return s[i] < s[j] })
	q := func(p float64) time.Duration { return s[int(p*float64(len(s)-1))] }
	metric(prefix+"_p50", float64(q(0.5))/scale, unit)
	metric(prefix+"_p95", float64(q(0.95))/scale, unit)
	metric(prefix+"_p99", float64(q(0.99))/scale, unit)
	metric(prefix+"_max", float64(s[len(s)-1])/scale, unit)
}

//go:noinline
func addOne(x int) int { return x + 1 }

type shaper interface{ area() int }

type square struct{ s int }

func (q square) area() int { return q.s * q.s }

func micro() {
	runtime.GOMAXPROCS(4)
	const N = 200000

	// 1. Uncontended mutex: lock/unlock fast path (atomic CAS + store).
	{
		var mu sync.Mutex
		x := 0
		const iters = 2000000
		t := time.Now()
		for i := 0; i < iters; i++ {
			mu.Lock()
			x++
			mu.Unlock()
		}
		d := time.Since(t)
		_ = x
		metric("micro.mutex_uncontended", float64(d.Nanoseconds())/iters, "ns/op")
	}

	// 2. Contended mutex: two goroutines hand the lock back and forth
	// (futex park/unpark = thread switch).
	{
		var mu sync.Mutex
		x := 0
		ch := make(chan bool)
		t := time.Now()
		go func() {
			for i := 0; i < N; i++ {
				mu.Lock()
				x++
				mu.Unlock()
				ch <- true
				<-ch
			}
		}()
		for i := 0; i < N; i++ {
			<-ch
			mu.Lock()
			x++
			mu.Unlock()
			ch <- true
		}
		d := time.Since(t)
		_ = x
		metric("micro.mutex_contended", float64(d.Nanoseconds())/N, "ns/roundtrip")
	}

	// 3. CAS spinlock hand-off: pure LSE CAS + barriers on two CPUs.
	{
		var flag int32
		x := 0
		ch := make(chan bool)
		spin := func() {
			for !atomic.CompareAndSwapInt32(&flag, 0, 1) {
			}
		}
		unspin := func() { atomic.StoreInt32(&flag, 0) }
		t := time.Now()
		go func() {
			for i := 0; i < N; i++ {
				spin()
				x++
				unspin()
				ch <- true
				<-ch
			}
		}()
		for i := 0; i < N; i++ {
			<-ch
			spin()
			x++
			unspin()
			ch <- true
		}
		d := time.Since(t)
		_ = x
		metric("micro.spinlock_handoff", float64(d.Nanoseconds())/N, "ns/roundtrip")
	}

	// 4. Unbuffered channel ping-pong: scheduler park/unpark, two Ps.
	{
		ping := make(chan bool)
		pong := make(chan bool)
		t := time.Now()
		go func() {
			for i := 0; i < N; i++ {
				<-ping
				pong <- true
			}
		}()
		for i := 0; i < N; i++ {
			ping <- true
			<-pong
		}
		d := time.Since(t)
		metric("micro.chan_pingpong", float64(d.Nanoseconds())/N, "ns/roundtrip")
	}

	// 5. Atomic add from 4 goroutines on one word (LSE LDADD contention).
	{
		var v atomic.Int64
		const per = 250000
		var wg sync.WaitGroup
		t := time.Now()
		for g := 0; g < 4; g++ {
			wg.Add(1)
			go func() {
				defer wg.Done()
				for i := 0; i < per; i++ {
					v.Add(1)
				}
			}()
		}
		wg.Wait()
		d := time.Since(t)
		metric("micro.atomic_add_4cpu", float64(d.Nanoseconds())/(4*per), "ns/op")
		_ = v.Load()
	}

	// 6. Single-thread CAS loop and load-acquire/store-release hand-off.
	{
		var cur int64
		const iters = 3000000
		t := time.Now()
		for i := 0; i < iters; i++ {
			for {
				old := atomic.LoadInt64(&cur)
				if atomic.CompareAndSwapInt64(&cur, old, old+1) {
					break
				}
			}
		}
		d := time.Since(t)
		metric("micro.atomic_cas", float64(d.Nanoseconds())/iters, "ns/op")
	}
	{
		// Store/load acquire-release ping-pong (LDAR/STLR) between two Ps.
		var a, b atomic.Int64
		const n = 100000
		done := make(chan bool)
		t := time.Now()
		go func() {
			for i := int64(1); i <= n; i++ {
				for a.Load() < i {
				}
				b.Store(i)
			}
			done <- true
		}()
		for i := int64(1); i <= n; i++ {
			a.Store(i)
			for b.Load() < i {
			}
		}
		<-done
		d := time.Since(t)
		metric("micro.atomic_ordered_handoff", float64(d.Nanoseconds())/n, "ns/roundtrip")
	}

	// 7. System timer reads (MRS CNTVCT_EL0 / clock_gettime).
	{
		const iters = 1000000
		t := time.Now()
		var sum int64
		for i := 0; i < iters; i++ {
			sum += time.Now().UnixNano()
		}
		d := time.Since(t)
		_ = sum
		metric("micro.time_now", float64(d.Nanoseconds())/iters, "ns/call")
	}

	// 8. Direct call/return and interface dispatch (jump cache, short blocks).
	{
		x := 0
		const iters = 10000000
		t := time.Now()
		for i := 0; i < iters; i++ {
			x = addOne(x)
		}
		d := time.Since(t)
		_ = x
		metric("micro.call_direct", float64(d.Nanoseconds())/iters, "ns/call")
	}
	{
		var shapes []shaper
		for i := 0; i < 1000; i++ {
			shapes = append(shapes, square{i})
		}
		const loops = 10000
		total := 0
		t := time.Now()
		for j := 0; j < loops; j++ {
			for _, s := range shapes {
				total += s.area()
			}
		}
		d := time.Since(t)
		_ = total
		metric("micro.iface_call", float64(d.Nanoseconds())/float64(loops*len(shapes)), "ns/call")
	}
	{
		var fib func(int) int
		fib = func(n int) int {
			if n < 2 {
				return n
			}
			return fib(n-1) + fib(n-2)
		}
		t := time.Now()
		r := fib(32)
		d := time.Since(t)
		_ = r
		metric("micro.fib32_ms", float64(d.Microseconds())/1000, "ms")
	}

	// 9. Goroutine spawn: scheduler + stack alloc + thread switching.
	{
		const n = 50000
		var wg sync.WaitGroup
		var sum atomic.Int64
		t := time.Now()
		for i := 0; i < n; i++ {
			wg.Add(1)
			go func(i int) {
				sum.Add(int64(i))
				wg.Done()
			}(i)
		}
		wg.Wait()
		d := time.Since(t)
		_ = sum.Load()
		metric("micro.goroutine_spawn", float64(d.Nanoseconds())/n, "ns/goroutine")
	}

	// 10. Condition-variable hand-off: park/unpark with mutex wake-up.
	{
		var mu sync.Mutex
		cond := sync.NewCond(&mu)
		turn := 0
		const n = 50000
		go func() {
			mu.Lock()
			for i := 0; i < n; i++ {
				for turn != 1 {
					cond.Wait()
				}
				turn = 0
				cond.Signal()
			}
			mu.Unlock()
		}()
		t := time.Now()
		mu.Lock()
		for i := 0; i < n; i++ {
			for turn != 0 {
				cond.Wait()
			}
			turn = 1
			cond.Signal()
		}
		mu.Unlock()
		d := time.Since(t)
		metric("micro.condvar_handoff", float64(d.Nanoseconds())/n, "ns/roundtrip")
	}

	// 11. Map insert/lookup and small allocations (compiler workloads).
	{
		const n = 1000000
		m := make(map[int]int, n)
		t := time.Now()
		for i := 0; i < n; i++ {
			m[i] = i * 3
		}
		d := time.Since(t)
		metric("micro.map_insert", float64(d.Nanoseconds())/n, "ns/op")
		s := 0
		t = time.Now()
		for i := 0; i < n; i++ {
			s += m[i]
		}
		d = time.Since(t)
		_ = s
		metric("micro.map_lookup", float64(d.Nanoseconds())/n, "ns/op")
	}
	{
		const n = 300000
		total := 0
		t := time.Now()
		for i := 0; i < n; i++ {
			b := make([]byte, 512)
			b[0] = byte(i)
			b[511] = byte(i >> 1)
			total += int(b[0]) + int(b[511])
		}
		d := time.Since(t)
		_ = total
		metric("micro.alloc_512b", float64(d.Nanoseconds())/n, "ns/op")
	}
}

// probe measures small foreground operations: the things a user does or an
// editor/terminal does on every interaction. If these stay fast while a
// build runs, the session feels responsive; if they blow up, it feels frozen.
func probe() {
	runtime.GOMAXPROCS(4)

	// 1. Running a small shell command to completion: fork+exec+shell+output
	// (a terminal command, a task, a git/helper invocation).
	{
		var ds []time.Duration
		for i := 0; i < 20; i++ {
			t := time.Now()
			cmd := exec.Command("/bin/sh", "-c", "echo ok")
			out, _ := cmd.Output()
			_ = out
			ds = append(ds, time.Since(t))
		}
		stats("probe.cmd_echo", ds, "ms", float64(time.Millisecond))
	}

	// 2. Saving a small file: create tmp, write 4KB, rename, read back,
	// remove (editor save / file watcher path).
	{
		dir := "/tmp"
		if _, err := os.Stat("/root"); err == nil {
			dir = "/root"
		}
		tmp := filepath.Join(dir, ".perfbench-save.tmp")
		dst := filepath.Join(dir, ".perfbench-save.txt")
		data := make([]byte, 4096)
		var ds []time.Duration
		for i := 0; i < 50; i++ {
			t := time.Now()
			if err := os.WriteFile(tmp, data, 0644); err == nil {
				os.Rename(tmp, dst)
				os.ReadFile(dst)
				os.Remove(dst)
			}
			ds = append(ds, time.Since(t))
		}
		stats("probe.file_save", ds, "us", float64(time.Microsecond))
	}

	// 3. Timer wake-up latency: how late a 5ms sleep fires. Sleepers that go
	// through the guest scheduler see jitter when the CPU is busy.
	{
		var ds []time.Duration
		for i := 0; i < 40; i++ {
			t := time.Now()
			time.Sleep(5 * time.Millisecond)
			ds = append(ds, time.Since(t))
		}
		stats("probe.sleep5ms", ds, "ms", float64(time.Millisecond))
	}

	// 4. Loopback TCP connect + echo round trip (remote dev / WebSocket /
	// terminal relay traffic all pay this).
	{
		ln, err := net.Listen("tcp", "127.0.0.1:0")
		if err == nil {
			go func() {
				for {
					c, err := ln.Accept()
					if err != nil {
						return
					}
					go func(c net.Conn) {
						io.Copy(c, c)
						c.Close()
					}(c)
				}
			}()
			var ds []time.Duration
			b := make([]byte, 1)
			for i := 0; i < 100; i++ {
				t := time.Now()
				c, err := net.Dial("tcp", ln.Addr().String())
				if err == nil {
					c.Write([]byte{1})
					c.Read(b)
					c.Close()
				}
				ds = append(ds, time.Since(t))
			}
			stats("probe.loopback_tcp", ds, "us", float64(time.Microsecond))
			ln.Close()
		}
	}
}
GOEOF

# Use a prebuilt probe if one is available (building inside the guest with a
# cold Go cache takes minutes); otherwise build from the embedded source.
BIN="${PERFBENCH_BIN:-/root/perfbench}"
if [ ! -x "$BIN" ]; then
  BIN="$D/perfbench"
  if ! (cd "$D" && CGO_ENABLED=0 "$GO" build -o perfbench .) >>"$REPORT" 2>&1; then
    echo "perf.sh: failed to build perfbench" >&2
    exit 1
  fi
fi

show() { cat "$1" | tee -a "$REPORT"; }

# --- 1. micro benchmarks ------------------------------------------------------
say ""
say "=== 1. micro: locks / atomics / thread switch / timers / calls ==="
"$BIN" micro > "$D/micro.out" 2>&1
show "$D/micro.out"

# --- 2. interactive probes, idle ----------------------------------------------
say ""
say "=== 2. interactive probes (idle) ==="
"$BIN" probe > "$D/idle-probe.out" 2>&1
show "$D/idle-probe.out"

if [ "${SKIP_LOAD:-0}" = "1" ]; then
  say ""
  say "(SKIP_LOAD=1: cold build and under-load phases skipped)"
  exit 0
fi

# --- 3. cold go build ----------------------------------------------------------
cat > "$D/wrap.sh" <<'WRAPEOF'
#!/bin/sh
D=$(dirname "$0")
LOG="${TOOL_LOG:-$D/tool.log}"
tool="$1"; shift
t0=$(cut -d' ' -f1 /proc/uptime)
"$tool" "$@"
rc=$?
t1=$(cut -d' ' -f1 /proc/uptime)
pkg=$(echo " $* " | sed -n 's/.* -p \([^ ]*\) .*/\1/p')
[ -n "$pkg" ] || pkg="-"
case "$tool" in
  *compile) echo "compile $pkg $t0 $t1 $rc" >> "$LOG" ;;
  *link) echo "link - $t0 $t1 $rc" >> "$LOG" ;;
  *asm) echo "asm - $t0 $t1 $rc" >> "$LOG" ;;
  *) echo "other $tool $t0 $t1 $rc" >> "$LOG" ;;
esac
exit $rc
WRAPEOF
chmod +x "$D/wrap.sh"

mkdir -p "$D/gobench"
cat > "$D/gobench/go.mod" <<'MODEOF'
module gobench

go 1.26
MODEOF
cat > "$D/gobench/main.go" <<'GOEOF'
package main

import _ "encoding/json"

func main() {}
GOEOF

sum_kind() { # kind log  (log fields: kind pkg t0 t1 rc)
  awk -v k="$1" '$1==k {s+=$(NF-1)-$(NF-2); n++} END{printf "%.1f %d", s, n+0}' "$2"
}
uptime_now() { cut -d' ' -f1 /proc/uptime; }
elapsed() { awk -v a="$1" -v b="$2" 'BEGIN{printf "%.1f", b-a}'; }

say ""
say "=== 3. cold go build encoding/json (-p 4, cold cache) ==="
rm -f "$D/tool.log"
"$GO" clean -cache
t0=$(uptime_now)
(cd "$D/gobench" && TOOL_LOG="$D/tool.log" "$GO" build -p 4 -toolexec="$D/wrap.sh" -o /dev/null encoding/json) > "$D/build.log" 2>&1
brc=$?
t1=$(uptime_now)
BUILD_TOTAL=$(elapsed "$t0" "$t1")
BUILD_COMPILE=$(sum_kind compile "$D/tool.log")
BUILD_ASM=$(sum_kind asm "$D/tool.log")
BUILD_LINK=$(sum_kind link "$D/tool.log")
BUILD_TOOLS=$(wc -l < "$D/tool.log" | tr -d ' ')
say "build_exit: $brc"
say "total_sec:  $BUILD_TOTAL"
say "compile_sum_sec/count: $BUILD_COMPILE"
say "asm_sum_sec/count: $BUILD_ASM"
say "link_sum_sec/count: $BUILD_LINK"
say "tool_lines: $BUILD_TOOLS"
[ "$brc" = 0 ] || tail -5 "$D/build.log" | tee -a "$REPORT"

# --- 4. interactive probes under cold-build load ------------------------------
say ""
say "=== 4. interactive probes under cold go build load ==="
rm -f "$D/tool-load.log" "$D/load-build.t0" "$D/load-build.t1"
"$GO" clean -cache
(
  t0=$(uptime_now)
  echo "$t0" > "$D/load-build.t0"
  (cd "$D/gobench" && TOOL_LOG="$D/tool-load.log" "$GO" build -p 4 -toolexec="$D/wrap.sh" -o /dev/null encoding/json) > "$D/build-load.log" 2>&1
  echo $? > "$D/load-build.rc"
  uptime_now > "$D/load-build.t1"
) &
BG=$!
sleep 5
say "loadavg during load: $(cut -d' ' -f1-3 /proc/loadavg)"
"$BIN" probe > "$D/load-probe.out" 2>&1
show "$D/load-probe.out"
wait $BG
if [ -f "$D/load-build.t0" ] && [ -f "$D/load-build.t1" ]; then
  LOAD_TOTAL=$(elapsed "$(cat "$D/load-build.t0")" "$(cat "$D/load-build.t1")")
  say "load_build_total_sec: $LOAD_TOTAL (cold build + concurrent probes)"
fi

# --- summary -------------------------------------------------------------------
val() { # key file
  [ -f "$2" ] || { echo "-"; return; }
  awk -v k="$1" '$1=="metric" && $2==k {print $3; exit}' "$2"
}
row() { # label key
  i=$(val "$2" "$D/idle-probe.out")
  l=$(val "$2" "$D/load-probe.out")
  r=$(awk -v a="$i" -v b="$l" 'BEGIN{ if (a+0 > 0) printf "%.1fx", b/a; else print "-" }')
  printf '%-34s %11s %11s %9s\n' "$1" "$i" "$l" "$r" | tee -a "$REPORT"
}

say ""
say "=== SUMMARY (idle vs under cold go build) ==="
printf '%-34s %11s %11s %9s\n' "interactive operation" "idle" "under load" "slower" | tee -a "$REPORT"
row "sh -c 'echo ok' p50 (ms)" "probe.cmd_echo_p50"
row "sh -c 'echo ok' p95 (ms)" "probe.cmd_echo_p95"
row "sh -c 'echo ok' p99 (ms)" "probe.cmd_echo_p99"
row "file save p50 (us)" "probe.file_save_p50"
row "file save p95 (us)" "probe.file_save_p95"
row "5ms timer p50 (ms)" "probe.sleep5ms_p50"
row "5ms timer p95 (ms)" "probe.sleep5ms_p95"
row "5ms timer max (ms)" "probe.sleep5ms_max"
row "loopback TCP p50 (us)" "probe.loopback_tcp_p50"
row "loopback TCP p95 (us)" "probe.loopback_tcp_p95"
say ""
say "go cold build encoding/json (-p 4): total ${BUILD_TOTAL}s  compile ${BUILD_COMPILE% *}s (${BUILD_COMPILE#* } pkgs)  asm ${BUILD_ASM% *}s (${BUILD_ASM#* } pkgs)"
say ""
say "microbenchmarks (JIT primitives):"
show "$D/micro.out"
say ""
say "full report: $REPORT"
