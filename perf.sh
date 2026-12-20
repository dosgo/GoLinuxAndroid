#!/bin/sh
# perf.sh - end-to-end performance report for the GoLinux guest.
#
# Run inside the guest (e.g. from the VS Code terminal):
#   sh /root/perf.sh
#
# What it measures:
#   1. micro      - locks, atomics, goroutine/thread switches, timers, calls,
#                   interface dispatch, map/alloc (the JIT's optimisation points)
#   2. interactive - what makes the VS Code server and its terminal feel slow:
#                   process spawn, node startup, timer wake-up, filesystem ops,
#                   loopback TCP/HTTP, HTTP ping to the VS Code server and its
#                   node event-loop lag
#   3. cold build - `go build encoding/json` with a cold cache (-p 4), per-tool
#                   breakdown via -toolexec
#   4. under load - the same interactive probes while a cold `go build` runs in
#                   the background (this is where "compiles fine but VS Code
#                   freezes" shows up)
#
# The full raw output is saved to /tmp/perfbench/report.txt.
# Set SKIP_LOAD=1 to skip phases 3 and 4 (quick micro + idle interactive run).
set -u

D=/tmp/perfbench
mkdir -p "$D"
REPORT="$D/report.txt"
: > "$REPORT"

say() { echo "$@" | tee -a "$REPORT"; }

# --- locate the Go toolchain and the VS Code server -------------------------
if [ -x /opt/go126/bin/go ]; then GOROOT=/opt/go126
elif [ -x /usr/lib/go/bin/go ]; then GOROOT=/usr/lib/go
else GOROOT=$(dirname "$(dirname "$(command -v go)")")
fi
GO="$GOROOT/bin/go"
export GOROOT PATH="$GOROOT/bin:$PATH"

NODE=$(ls -1 /root/.vscode-server/cli/servers/*/server/node 2>/dev/null | tail -1)
PORT=$(grep -rhoE "WebSocket server listening on 127\.0\.0\.1:[0-9]+" \
  /root/.vscode-server/data/logs 2>/dev/null | tail -1 | sed 's/.*://')
[ -n "$PORT" ] || PORT=""

say "=== GoLinux performance report ==="
say "date:       $(date -u '+%Y-%m-%d %H:%M:%S UTC' 2>/dev/null)"
say "kernel:     $(uname -srm 2>/dev/null)"
say "go:         $("$GO" version 2>/dev/null)"
say "cpus:       $(nproc 2>/dev/null)  load: $(cut -d' ' -f1-3 /proc/loadavg 2>/dev/null)"
say "memory:     $(awk '/^MemTotal:/{printf "%.0f MB", $2/1024}' /proc/meminfo 2>/dev/null)"
say "vscode-node:${NODE:- (not found)}"
say "vscode-port:${PORT:- (not found)}"

# --- embedded probe sources -------------------------------------------------
cat > "$D/go.mod" <<'MODEOF'
module perfbench

go 1.26
MODEOF

cat > "$D/main.go" <<'GOEOF'
// perfbench measures what the user feels inside the GoLinux guest: interactive
// latency (the VS Code server's responsiveness), Go compile time, and the
// primitive costs (locks, atomics, goroutine/thread switches, timers, calls)
// that the JIT's optimisations target.
package main

import (
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

func main() {
	if len(os.Args) < 2 {
		fmt.Println("usage: perfbench micro|probe|ping PORT [N]")
		os.Exit(2)
	}
	switch os.Args[1] {
	case "micro":
		micro()
	case "probe":
		probe()
	case "ping":
		port := "33698"
		if len(os.Args) > 2 {
			port = os.Args[2]
		}
		n := 30
		if len(os.Args) > 3 {
			fmt.Sscan(os.Args[3], &n)
		}
		ping(port, n)
	default:
		fmt.Fprintln(os.Stderr, "unknown mode", os.Args[1])
		os.Exit(2)
	}
}

func metric(name string, v float64, unit string) {
	fmt.Printf("metric %-32s %10.3f %s\n", name, v, unit)
}

func stats(prefix string, ds []time.Duration, unit string, scale float64) {
	if len(ds) == 0 {
		return
	}
	s := append([]time.Duration(nil), ds...)
	sort.Slice(s, func(i, j int) bool { return s[i] < s[j] })
	q := func(p float64) time.Duration { return s[int(p*float64(len(s)-1))] }
	metric(prefix+"_p50", float64(q(0.5))/scale, unit)
	metric(prefix+"_p95", float64(q(0.95))/scale, unit)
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

	// 10. Map insert/lookup and small allocations (compiler workloads).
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

func probe() {
	runtime.GOMAXPROCS(4)

	// Process spawn: what the VS Code server, its tasks and terminals pay
	// for every shell, git, go or node helper they start.
	spawn := func(name string, n int, args ...string) {
		var ds []time.Duration
		for i := 0; i < n; i++ {
			t := time.Now()
			cmd := exec.Command(args[0], args[1:]...)
			cmd.Stdout, cmd.Stderr = io.Discard, io.Discard
			_ = cmd.Run()
			ds = append(ds, time.Since(t))
		}
		stats("probe."+name, ds, "ms", float64(time.Millisecond))
	}
	spawn("spawn_true", 20, "/bin/true")
	spawn("spawn_sh", 10, "/bin/sh", "-c", "true")

	// The VS Code server's own node binary starting (V8 snapshot + init).
	node := os.Getenv("NODE_BIN")
	if node == "" {
		if m, _ := filepath.Glob("/root/.vscode-server/cli/servers/*/server/node"); len(m) > 0 {
			node = m[len(m)-1]
		}
	}
	if node != "" {
		spawn("node_startup", 5, node, "-e", "0")
	}

	// Timer wake-up latency: how late a 5ms sleep fires. Sleepers that go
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

	// File system: metadata stat, open+read, create+write+unlink (what an
	// editor save / file watcher / search does).
	{
		root := "/root/.vscode-server/cli/servers"
		var files []string
		filepath.Walk(root, func(p string, info os.FileInfo, err error) error {
			if err == nil && !info.IsDir() && len(files) < 3000 {
				files = append(files, p)
			}
			return nil
		})
		if len(files) > 500 {
			files = files[:500]
		}
		var ds []time.Duration
		if len(files) > 0 {
			for i := 0; i < 2000; i++ {
				t := time.Now()
				_, _ = os.Stat(files[i%len(files)])
				ds = append(ds, time.Since(t))
			}
			stats("probe.fs_stat", ds, "us", float64(time.Microsecond))

			ds = ds[:0]
			for i := 0; i < 200; i++ {
				t := time.Now()
				f, err := os.Open(files[i%len(files)])
				if err == nil {
					io.ReadFull(f, make([]byte, 4096))
					f.Close()
				}
				ds = append(ds, time.Since(t))
			}
			stats("probe.fs_open_read", ds, "us", float64(time.Microsecond))
		}

		dir := "/tmp"
		if _, err := os.Stat("/root"); err == nil {
			dir = "/root"
		}
		ds = ds[:0]
		path := filepath.Join(dir, ".perfbench.tmp")
		buf := make([]byte, 1024)
		for i := 0; i < 100; i++ {
			t := time.Now()
			f, err := os.Create(path)
			if err == nil {
				f.Write(buf)
				f.Close()
				os.Remove(path)
			}
			ds = append(ds, time.Since(t))
		}
		stats("probe.fs_create_write_unlink", ds, "us", float64(time.Microsecond))
	}

	// Loopback TCP connect + echo round trip (guest network stack baseline,
	// without the VS Code server).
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

	// Loopback HTTP round trip to a server of this process's own: the guest
	// network/HTTP stack cost with no VS Code in the way.
	{
		ln, err := net.Listen("tcp", "127.0.0.1:0")
		if err == nil {
			srv := &http.Server{Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				w.Write([]byte("ok"))
			})}
			go srv.Serve(ln)
			client := &http.Client{Timeout: 3 * time.Second, Transport: &http.Transport{DisableKeepAlives: true}}
			url := "http://" + ln.Addr().String() + "/"
			var ds []time.Duration
			for i := 0; i < 50; i++ {
				t := time.Now()
				resp, err := client.Get(url)
				if err == nil {
					io.Copy(io.Discard, resp.Body)
					resp.Body.Close()
				}
				ds = append(ds, time.Since(t))
			}
			stats("probe.http_self", ds, "ms", float64(time.Millisecond))
			srv.Close()
		}
	}

	// Scheduler/thread switch under contention: two goroutines bounce a
	// token through a mutex-protected condition.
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
		metric("probe.condvar_handoff", float64(d.Nanoseconds())/n, "ns/roundtrip")
	}
}

func ping(port string, n int) {
	url := "http://127.0.0.1:" + port + "/"
	client := &http.Client{
		Timeout: 3 * time.Second,
		Transport: &http.Transport{
			DisableKeepAlives: true,
		},
	}
	var ds []time.Duration
	codes := map[int]int{}
	for i := 0; i < n; i++ {
		t := time.Now()
		resp, err := client.Get(url)
		d := time.Since(t)
		if err == nil {
			io.Copy(io.Discard, resp.Body)
			resp.Body.Close()
			codes[resp.StatusCode]++
		}
		ds = append(ds, d)
	}
	if len(codes) == 0 {
		fmt.Println("ping: no response from " + url)
		return
	}
	stats("ping.vscode_http", ds, "ms", float64(time.Millisecond))
	var parts []string
	for k, v := range codes {
		parts = append(parts, fmt.Sprintf("%d=%d", k, v))
	}
	sort.Strings(parts)
	fmt.Println("ping codes:", strings.Join(parts, " "))
}
GOEOF

cat > "$D/eventloop.js" <<'JSEOF'
// Node.js event-loop lag using the VS Code server's own node binary: a 10ms
// interval timer that records how late it fires (extension-host proxy).
const dur = Number(process.argv[2] || 3000);
const interval = 10;
let last = process.hrtime.bigint();
const lags = [];
const iv = setInterval(() => {
  const now = process.hrtime.bigint();
  lags.push(Number(now - last) / 1e6 - interval);
  last = now;
}, interval);
setTimeout(() => {
  clearInterval(iv);
  lags.sort((a, b) => a - b);
  const q = (p) => lags[Math.min(lags.length - 1, Math.floor(lags.length * p))];
  const f = (x) => x.toFixed(1);
  console.log(`samples=${lags.length} p50=${f(q(0.5))} p95=${f(q(0.95))} p99=${f(q(0.99))} max=${f(lags[lags.length - 1])} ms`);
}, dur);
JSEOF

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

# --- helper to print a metric file section ----------------------------------
show() {
  cat "$1" | tee -a "$REPORT"
}

# --- 1. micro benchmarks ----------------------------------------------------
say ""
say "=== 1. micro: locks / atomics / thread switch / timers / calls ==="
"$BIN" micro > "$D/micro.out" 2>&1
show "$D/micro.out"

# --- 2. interactive probes, idle --------------------------------------------
say ""
say "=== 2. interactive probes (idle) ==="
NODE_BIN="$NODE" "$BIN" probe > "$D/idle-probe.out" 2>&1
show "$D/idle-probe.out"
if [ -n "$NODE" ]; then
  "$NODE" "$D/eventloop.js" 3000 > "$D/idle-eventloop.out" 2>&1
  say "eventloop: $(cat "$D/idle-eventloop.out")"
fi
if [ -n "$PORT" ]; then
  "$BIN" ping "$PORT" 30 > "$D/idle-ping.out" 2>&1
  show "$D/idle-ping.out"
fi

if [ "${SKIP_LOAD:-0}" = "1" ]; then
  say ""
  say "(SKIP_LOAD=1: cold build and under-load phases skipped)"
  exit 0
fi

# --- 3. cold go build --------------------------------------------------------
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

# --- 4. interactive probes under cold-build load ----------------------------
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
sleep 3
say "loadavg during load: $(cut -d' ' -f1-3 /proc/loadavg)"
NODE_BIN="$NODE" "$BIN" probe > "$D/load-probe.out" 2>&1
show "$D/load-probe.out"
if [ -n "$NODE" ]; then
  "$NODE" "$D/eventloop.js" 4000 > "$D/load-eventloop.out" 2>&1
  say "eventloop: $(cat "$D/load-eventloop.out")"
fi
if [ -n "$PORT" ]; then
  "$BIN" ping "$PORT" 30 > "$D/load-ping.out" 2>&1
  show "$D/load-ping.out"
fi
wait $BG
if [ -f "$D/load-build.t0" ] && [ -f "$D/load-build.t1" ]; then
  LOAD_TOTAL=$(elapsed "$(cat "$D/load-build.t0")" "$(cat "$D/load-build.t1")")
  say "load_build_total_sec: $LOAD_TOTAL (cold build + concurrent probes)"
fi

# --- summary -----------------------------------------------------------------
val() { # key file
  [ -f "$2" ] || { echo "-"; return; }
  awk -v k="$1" '$1=="metric" && $2==k {print $3; exit}' "$2"
}
row() { # label idleKey loadKey
  printf '%-36s %12s %12s\n' "$1" "$(val "$2" "$D/idle-probe.out")" "$(val "$2" "$D/load-probe.out")" | tee -a "$REPORT"
}
pingrow() { # label key
  printf '%-36s %12s %12s\n' "$1" \
    "$(val "$2" "$D/idle-ping.out")" "$(val "$2" "$D/load-ping.out")" | tee -a "$REPORT"
}
elrow() { # label key p50/p95/max
  awk -v l="$1" -v k="$2" -v fi="$D/idle-eventloop.out" -v fl="$D/load-eventloop.out" '
    function get(f, key,   s, a, i, v) {
      if ((getline s < f) <= 0) return "-"
      close(f)
      n = split(s, a, " ")
      for (i = 1; i <= n; i++) { split(a[i], kv, "="); if (kv[1] == key) return kv[2] }
      return "-"
    }
    BEGIN { printf "%-36s %12s %12s\n", l, get(fi, k), get(fl, k) }' | tee -a "$REPORT"
}

say ""
say "=== SUMMARY (idle vs under cold go build) ==="
printf '%-36s %12s %12s\n' "metric" "idle" "under load" | tee -a "$REPORT"
row "spawn /bin/true p50 (ms)" "probe.spawn_true_p50"
row "spawn /bin/true p95 (ms)" "probe.spawn_true_p95"
row "spawn sh -c true p50 (ms)" "probe.spawn_sh_p50"
row "node startup p50 (ms)" "probe.node_startup_p50"
row "sleep 5ms p95 (ms)" "probe.sleep5ms_p95"
row "sleep 5ms max (ms)" "probe.sleep5ms_max"
row "fs stat p50 (us)" "probe.fs_stat_p50"
row "fs open+read p50 (us)" "probe.fs_open_read_p50"
row "fs create+write+unlink p50 (us)" "probe.fs_create_write_unlink_p50"
row "loopback TCP p50 (us)" "probe.loopback_tcp_p50"
row "loopback TCP p95 (us)" "probe.loopback_tcp_p95"
row "HTTP self p50 (ms)" "probe.http_self_p50"
row "HTTP self p95 (ms)" "probe.http_self_p95"
if [ -n "$PORT" ]; then
  pingrow "VS Code HTTP ping p50 (ms)" "ping.vscode_http_p50"
  pingrow "VS Code HTTP ping p95 (ms)" "ping.vscode_http_p95"
  pingrow "VS Code HTTP ping max (ms)" "ping.vscode_http_max"
fi
if [ -n "$NODE" ]; then
  elrow "node event-loop lag p50 (ms)" "p50"
  elrow "node event-loop lag p95 (ms)" "p95"
  elrow "node event-loop lag max (ms)" "max"
fi
say ""
say "go cold build encoding/json (-p 4): total ${BUILD_TOTAL}s  compile ${BUILD_COMPILE% *}s (${BUILD_COMPILE#* } pkgs)  asm ${BUILD_ASM% *}s (${BUILD_ASM#* } pkgs)"
say ""
say "microbenchmarks (JIT primitives):"
cat "$D/micro.out" | tee -a "$REPORT"
say ""
say "full report: $REPORT"
