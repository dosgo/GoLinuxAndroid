//go:build linux || android

package mobile

import (
	"fmt"
	"os"
	"sort"
	"strconv"
	"strings"
	"syscall"
	"unsafe"
)

const cpuSetBytes = 128 // 1024 CPUs

type cpuSet [cpuSetBytes]byte

func (s *cpuSet) add(cpu int) {
	if cpu >= 0 && cpu < cpuSetBytes*8 {
		s[cpu/8] |= 1 << uint(cpu%8)
	}
}

func cpuListLabel(cpus []int) string {
	sort.Ints(cpus)
	if len(cpus) == 0 {
		return ""
	}
	var parts []string
	start, prev := cpus[0], cpus[0]
	flush := func() {
		if start == prev {
			parts = append(parts, strconv.Itoa(start))
		} else {
			parts = append(parts, fmt.Sprintf("%d-%d", start, prev))
		}
	}
	for _, c := range cpus[1:] {
		if c == prev+1 {
			prev = c
			continue
		}
		flush()
		start, prev = c, c
	}
	flush()
	return strings.Join(parts, ",")
}

func applyHostTuning(taskDir string) string {
	freqs := map[int]int{}
	maxFreq := 0
	for cpu := 0; cpu < 256; cpu++ {
		b, err := os.ReadFile(fmt.Sprintf("/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", cpu))
		if err != nil {
			continue
		}
		f, err := strconv.Atoi(strings.TrimSpace(string(b)))
		if err != nil || f <= 0 {
			continue
		}
		freqs[cpu] = f
		if f > maxFreq {
			maxFreq = f
		}
	}
	if maxFreq == 0 {
		return ""
	}
	// Fastest cluster: cores within 80% of the max frequency. On the test
	// phone that is cpu4-7 (3.3 GHz big + 3.73 GHz prime), excluding the
	// 2.4 GHz little cores cpu0-3.
	var mask cpuSet
	var chosen []int
	for cpu, f := range freqs {
		if f*100 >= maxFreq*80 {
			mask.add(cpu)
			chosen = append(chosen, cpu)
		}
	}
	if len(chosen) == 0 {
		return ""
	}
	entries, err := os.ReadDir(taskDir)
	if err != nil {
		return ""
	}
	bound, niceOK := 0, false
	for _, e := range entries {
		tid, err := strconv.Atoi(e.Name())
		if err != nil || tid <= 0 {
			continue
		}
		_, _, errno := syscall.RawSyscall(
			syscall.SYS_SCHED_SETAFFINITY,
			uintptr(tid),
			uintptr(unsafe.Sizeof(mask)),
			uintptr(unsafe.Pointer(&mask)),
		)
		if errno == 0 {
			bound++
		}
		if err := syscall.Setpriority(syscall.PRIO_PROCESS, tid, -10); err == nil {
			niceOK = true
		}
	}
	if bound == 0 {
		return ""
	}
	note := fmt.Sprintf("宿主线程绑大核 cpu%s（%d 线程）", cpuListLabel(chosen), bound)
	if niceOK {
		note += " · 优先级提高"
	}
	return note
}

// tuneHostThreads pins every thread of this process to the fastest CPU
// cluster (big + prime cores) and raises their priority best-effort.
func tuneHostThreads() string {
	return applyHostTuning("/proc/self/task")
}
