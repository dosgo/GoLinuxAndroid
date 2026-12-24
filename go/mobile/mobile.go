// Package mobile is the gomobile-bind facade for go-linux.
//
// It exposes only simple Go types (string, bool, error) so that
// `gomobile bind` can generate Java/Kotlin bindings for an AAR.
package mobile

import (
	"context"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	linux "github.com/goccy/go-linux"
	golinuxnet "github.com/goccy/go-linux/net"
	"github.com/goccy/go-linux/oci"
)

const (
	// Guest RAM defaults. The rootfs overlay is an ext4 image on the phone's
	// flash, so this is mostly page cache and guest processes. Callers can
	// choose another size with StartWithMemory; host memory is committed
	// lazily as the guest touches pages.
	defaultGuestMemoryMB = 1024
	minGuestMemoryMB     = 512
	maxGuestMemoryMB     = 8192
	execTimeout          = 240 * time.Second
	maxOutputBytes       = 4 << 20

	// sshUser / sshPassword are the demo credentials created by EnsureSSH.
	sshUser     = "root"
	sshPassword = "golinux"

	defaultRootDiskGB = 2
	minRootDiskGB     = 2
	maxRootDiskGB     = 16

	rootDiskLabel = "golinux"

	// defaultRootDiskName is the root disk of the bundled Alpine image.
	// Other base images get a disk of their own (see rootDiskNameFor), so
	// switching base images keeps each distribution's root disk intact.
	defaultRootDiskName = "rootfs.img"

	sshSetupScript = `set -e
if [ ! -x /usr/sbin/sshd ]; then
  if command -v apk >/dev/null 2>&1; then
    apk add --no-cache openssh-server >/dev/null 2>&1 || apk add --no-cache openssh-server
  elif command -v apt-get >/dev/null 2>&1; then
    DEBIAN_FRONTEND=noninteractive apt-get update >/dev/null 2>&1 || true
    DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends openssh-server
  else
    echo "openssh-server is missing and the guest has no apk or apt-get" >&2
    exit 1
  fi
fi
if ! grep -q '^sshd:' /etc/passwd; then
  echo 'sshd:x:74:74:Privilege-separated SSH:/var/empty:/sbin/nologin' >> /etc/passwd
  echo 'sshd:x:74:' >> /etc/group
fi
mkdir -p /etc/ssh /run/sshd /var/empty
chmod 700 /var/empty
ssh-keygen -A >/dev/null 2>&1
cat > /etc/ssh/sshd_config <<'EOF'
Port 22
PermitRootLogin yes
PasswordAuthentication yes
PermitEmptyPasswords no
UseDNS no
Subsystem sftp internal-sftp
EOF
if [ -f /etc/pam.d/sshd ]; then
  echo 'UsePAM yes' >> /etc/ssh/sshd_config
fi
echo 'root:golinux' | chpasswd >/dev/null 2>&1 || true
is_running() {
  for p in /proc/[0-9]*; do
    [ "$(cat "$p/comm" 2>/dev/null)" = sshd ] && return 0
  done
  return 1
}
is_running || /usr/sbin/sshd
sleep 1
is_running || /usr/sbin/sshd
`

	// provisionRootDiskScript runs in a temporary RAM-overlay machine with the
	// new sparse disk attached as /dev/wdb, to format it as the ext4 file
	// system that later boots use as the writable root overlay.
	provisionRootDiskScript = `set -e
if ! command -v mkfs.ext4 >/dev/null 2>&1; then
  if command -v apk >/dev/null 2>&1; then
    apk add --no-cache e2fsprogs >/dev/null 2>&1 || apk add --no-cache e2fsprogs
  elif command -v apt-get >/dev/null 2>&1; then
    DEBIAN_FRONTEND=noninteractive apt-get update >/dev/null 2>&1 || true
    DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends e2fsprogs
  else
    echo "mkfs.ext4 is missing and the guest has no apk or apt-get" >&2
    exit 1
  fi
fi
mkfs.ext4 -F -q -L ` + rootDiskLabel + ` /dev/wdb
sync
`

	// growRootDiskScript runs in a temporary RAM-overlay machine with the
	// enlarged disk attached as /dev/wdb, to grow its ext4 file system
	// offline (the disk is not mounted as the root overlay yet) after the host
	// truncated the image file to a larger size.
	growRootDiskScript = `set -e
if ! command -v resize2fs >/dev/null 2>&1 || ! command -v e2fsck >/dev/null 2>&1; then
  if command -v apk >/dev/null 2>&1; then
    apk add --no-cache e2fsprogs e2fsprogs-extra >/dev/null 2>&1 || apk add --no-cache e2fsprogs e2fsprogs-extra
  elif command -v apt-get >/dev/null 2>&1; then
    DEBIAN_FRONTEND=noninteractive apt-get update >/dev/null 2>&1 || true
    DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends e2fsprogs
  else
    echo "resize2fs is missing and the guest has no apk or apt-get" >&2
    exit 1
  fi
fi
e2fsck -f -y /dev/wdb >/dev/null 2>&1 || true
resize2fs /dev/wdb
sync
`

	// shrinkRootDiskTemplate runs in a temporary RAM-overlay machine with the
	// disk still attached at its current (larger) size as /dev/wdb, to shrink
	// its ext4 file system down to {{SIZE}} before the host truncates the
	// image file. If the data does not fit in the target size resize2fs fails
	// and the disk is left as it was.
	shrinkRootDiskTemplate = `set -e
if ! command -v resize2fs >/dev/null 2>&1 || ! command -v e2fsck >/dev/null 2>&1; then
  if command -v apk >/dev/null 2>&1; then
    apk add --no-cache e2fsprogs e2fsprogs-extra >/dev/null 2>&1 || apk add --no-cache e2fsprogs e2fsprogs-extra
  elif command -v apt-get >/dev/null 2>&1; then
    DEBIAN_FRONTEND=noninteractive apt-get update >/dev/null 2>&1 || true
    DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends e2fsprogs
  else
    echo "resize2fs is missing and the guest has no apk or apt-get" >&2
    exit 1
  fi
fi
e2fsck -f -y /dev/wdb >/dev/null 2>&1 || true
resize2fs /dev/wdb {{SIZE}}
sync
`
)

var (
	mu           sync.Mutex
	vm           *linux.Machine
	dataMount    *linux.HostDir
	imageFile    *os.File
	rootDiskFile *os.File
	sshPort      *linux.PublishedPort
	diskRootMode bool
	lastNotice   string
)

// rootDiskNameFor returns the root disk file name used with the base image
// file at imagePath. The bundled Alpine image keeps the historic rootfs.img;
// other images get a disk of their own so switching base images preserves
// each distribution's installed software.
func rootDiskNameFor(imagePath string) string {
	base := strings.ToLower(filepath.Base(imagePath))
	if i := strings.IndexByte(base, '.'); i > 0 {
		base = base[:i]
	}
	base = strings.TrimSuffix(base, "-e2fsprogs")
	if base == "" || strings.HasPrefix(base, "alpine") {
		return defaultRootDiskName
	}
	return "rootfs-" + base + ".img"
}

// rootDiskDir is the host directory that holds the persistent root disk
// images: a directory next to the shared dataDir, not mounted into the guest.
// The disks are attached as native block devices, never through /data's 9p.
func rootDiskDir(dataDir string) string {
	return filepath.Join(filepath.Dir(filepath.Clean(dataDir)), "disks")
}

// bootDiskTool boots the base image with a RAM overlay and the disk attached
// as an extra native block device (/dev/wdb), without mounting /data, so a
// command in the guest can format, check or grow the image before it becomes
// the root overlay.
func bootDiskTool(cfg linux.Config, f *os.File, size int64) (*linux.Machine, error) {
	tool := cfg
	tool.Mounts = nil
	tool.RootDiskBlock = nil
	tool.RawDisks = []*linux.DiskFile{{File: f, Size: size}}
	return linux.New(tool)
}

func shrinkRootDiskScript(diskGB int64) string {
	return strings.ReplaceAll(shrinkRootDiskTemplate, "{{SIZE}}", fmt.Sprintf("%dM", diskGB<<10))
}

// runDiskTool runs script in a temporary RAM-overlay machine with the disk at
// diskPath attached as /dev/wdb (at its current file size), and returns the
// last part of the error output when it fails.
func runDiskTool(cfg linux.Config, diskPath, script string) error {
	f, err := os.OpenFile(diskPath, os.O_RDWR, 0)
	if err != nil {
		return err
	}
	defer f.Close()
	st, err := f.Stat()
	if err != nil {
		return err
	}
	m, err := bootDiskTool(cfg, f, st.Size())
	if err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(context.Background(), execTimeout+5*time.Second)
	defer cancel()
	res, execErr := m.Exec(ctx, "sh", "-c", script)
	closeErr := m.Close()
	if execErr != nil {
		return execErr
	}
	if res.ExitCode != 0 {
		msg := strings.TrimSpace(res.Stderr + " " + res.Stdout)
		if msg == "" {
			msg = fmt.Sprintf("exit %d", res.ExitCode)
		}
		return fmt.Errorf("%s", msg)
	}
	return closeErr
}

// truncTail keeps the last n bytes of msg, for notices.
func truncTail(msg string, n int) string {
	if len(msg) > n {
		return msg[len(msg)-n:]
	}
	return msg
}

func fileExists(path string) bool {
	st, err := os.Stat(path)
	return err == nil && !st.IsDir()
}

// Start boots the Linux machine with default RAM (1 GiB) and root disk (2 GiB).
//
//	dataDir       host directory mounted at /data in the guest; already on flash
//	imagePath     optional path to an OCI image saved by `golinux save`
//	              (for example alpine.img). Empty boots the built-in base
//	              busybox system.
//	allowNetwork  when true, lets the guest reach any host/IP (net.AllowAll);
//	              when false the guest only has loopback.
//
// For an OCI image the writable root overlay is an ext4 image file in the
// "disks" directory next to dataDir (e.g. .../golinux/disks/rootfs.img,
// created on first start), attached as the guest's native block device
// /dev/wdb. All rootfs writes go through the guest's ext4 driver to that file
// on the phone's flash, so hard links and root ownership work exactly as on a
// normal Linux disk instead of depending on Android's app-storage rules.
//
// It returns an error if a machine is already running.
func Start(dataDir, imagePath string, allowNetwork bool) error {
	return StartWithOptions(dataDir, imagePath, allowNetwork, 0, 0)
}

// StartWithOptions is Start with explicit guest RAM (MiB) and root disk size
// (GiB). memoryMB <= 0 uses the default (1024 MiB), clamped to 512–8192.
// diskGB <= 0 uses the default (2 GiB), clamped to 2–16. For an existing
// rootfs.img the disk can only grow: when diskGB asks for a larger size the
// host truncates the image and the guest's ext4 file system is grown offline
// in a temporary machine during boot. Smaller values never shrink the disk. Use TakeNotice
// after Start to read what happened to the disk.
func StartWithOptions(dataDir, imagePath string, allowNetwork bool, memoryMB, diskGB int64) error {
	return StartWithCPUOptions(dataDir, imagePath, allowNetwork, memoryMB, diskGB, 2)
}

// StartWithCPUOptions starts a VM with 2, 4, or 6 guest CPUs.
func StartWithCPUOptions(dataDir, imagePath string, allowNetwork bool, memoryMB, diskGB, cpuCount int64) error {
	return StartWithJITOptions(dataDir, imagePath, allowNetwork, memoryMB, diskGB, cpuCount, linux.BasicBlockJIT.String())
}

// StartWithJITOptions starts a VM using RegionJIT or BasicBlockJIT.
func StartWithJITOptions(dataDir, imagePath string, allowNetwork bool, memoryMB, diskGB, cpuCount int64, jitMode string) error {
	switch cpuCount {
	case 2, 4, 6:
	default:
		return fmt.Errorf("unsupported vCPU count %d", cpuCount)
	}
	var jit linux.JIT
	switch jitMode {
	case "RegionJIT":
		jit = linux.RegionJIT
	case "BasicBlockJIT":
		jit = linux.BasicBlockJIT
	default:
		return fmt.Errorf("unsupported JIT mode %q", jitMode)
	}
	return startMachine(dataDir, imagePath, allowNetwork, memoryMB, diskGB, linux.CPUConfig{Count: int(cpuCount), JIT: jit})
}

// resolveRootDiskGB clamps a requested root disk size in GiB.
func resolveRootDiskGB(diskGB int64) int64 {
	if diskGB <= 0 {
		diskGB = defaultRootDiskGB
	}
	if diskGB < minRootDiskGB {
		diskGB = minRootDiskGB
	}
	if diskGB > maxRootDiskGB {
		diskGB = maxRootDiskGB
	}
	return diskGB
}

// TakeNotice returns and clears the message left by the most recent Start
// (for example "根盘已扩容到 4 GB" or why resizing failed).
func TakeNotice() string {
	mu.Lock()
	defer mu.Unlock()
	n := lastNotice
	lastNotice = ""
	return n
}

// guestMemoryBytesFor resolves the requested guest RAM in bytes.
func guestMemoryBytesFor(memoryMB int64) uint64 {
	if memoryMB <= 0 {
		memoryMB = defaultGuestMemoryMB
	}
	if memoryMB < minGuestMemoryMB {
		memoryMB = minGuestMemoryMB
	}
	if memoryMB > maxGuestMemoryMB {
		memoryMB = maxGuestMemoryMB
	}
	return uint64(memoryMB) << 20
}

func startMachine(dataDir, imagePath string, allowNetwork bool, memoryMB, diskGB int64, cpu linux.CPUConfig) error {
	mu.Lock()
	defer mu.Unlock()
	if vm != nil {
		return fmt.Errorf("linux machine already running")
	}
	lastNotice = ""
	tuningNote := tuneHostThreads()
	diskSizeGB := resolveRootDiskGB(diskGB)
	if dataDir == "" {
		return fmt.Errorf("dataDir is empty")
	}
	if err := os.MkdirAll(dataDir, 0o755); err != nil {
		return fmt.Errorf("create dataDir: %w", err)
	}

	cfg := linux.Config{
		Limits: linux.Limits{
			MemoryBytes:        guestMemoryBytesFor(memoryMB),
			ExecTimeout:        execTimeout,
			MaxExecOutputBytes: maxOutputBytes,
		},
		Process: linux.ProcessConfig{
			Env: []string{"TERM=xterm", "LANG=C.UTF-8"},
		},
		CPU: cpu,
	}
	if allowNetwork {
		cfg.Network = linux.NetworkConfig{Allow: []*golinuxnet.AllowPolicy{golinuxnet.AllowAll()}}
	}

	mount, err := linux.OpenHostDir(dataDir)
	if err != nil {
		return fmt.Errorf("open dataDir: %w", err)
	}
	cfg.Mounts = []linux.Mount{{Path: "/data", FS: mount}}

	var imgFile *os.File
	if imagePath != "" {
		if _, statErr := os.Stat(imagePath); statErr == nil {
			f, openErr := os.Open(imagePath)
			if openErr != nil {
				mount.Close()
				return fmt.Errorf("open image: %w", openErr)
			}
			img, readErr := oci.Read(f)
			if readErr != nil {
				f.Close()
				mount.Close()
				return fmt.Errorf("read image: %w", readErr)
			}
			imgFile = f
			cfg.Image = img
		} else if !os.IsNotExist(statErr) {
			mount.Close()
			return fmt.Errorf("stat image: %w", statErr)
		}
	}

	cleanup := func() {
		if imgFile != nil {
			imgFile.Close()
		}
		if rootDiskFile != nil {
			rootDiskFile.Close()
			rootDiskFile = nil
		}
		mount.Close()
	}

	useDiskRoot := false
	markerPath := ""
	diskName := defaultRootDiskName
	if cfg.Image != nil {
		diskName = rootDiskNameFor(imagePath)
		diskDir := rootDiskDir(dataDir)
		if err := os.MkdirAll(diskDir, 0o755); err != nil {
			cleanup()
			return fmt.Errorf("create root disk dir: %w", err)
		}
		diskPath := filepath.Join(diskDir, diskName)
		markerPath = diskPath + ".needresize"
		wantBytes := diskSizeGB << 30
		if !fileExists(diskPath) {
			// First start: the host creates a sparse image file and a
			// temporary RAM-overlay machine formats it as /dev/wdb.
			pf, createErr := os.OpenFile(diskPath, os.O_RDWR|os.O_CREATE|os.O_EXCL, 0o644)
			if createErr != nil {
				cleanup()
				return fmt.Errorf("create root disk file: %w", createErr)
			}
			if err := pf.Truncate(wantBytes); err != nil {
				pf.Close()
				_ = os.Remove(diskPath)
				cleanup()
				return fmt.Errorf("size root disk file: %w", err)
			}
			pvm, bootErr := bootDiskTool(cfg, pf, wantBytes)
			if bootErr != nil {
				pf.Close()
				_ = os.Remove(diskPath)
				cleanup()
				return fmt.Errorf("provision boot: %w", bootErr)
			}
			ctx, cancel := context.WithTimeout(context.Background(), execTimeout+5*time.Second)
			res, execErr := pvm.Exec(ctx, "sh", "-c", provisionRootDiskScript)
			cancel()
			closeErr := pvm.Close()
			pf.Close()
			if execErr != nil {
				_ = os.Remove(diskPath)
				cleanup()
				return fmt.Errorf("create root disk: %w", execErr)
			}
			if res.ExitCode != 0 {
				_ = os.Remove(diskPath)
				cleanup()
				return fmt.Errorf("create root disk failed (exit %d): %s%s", res.ExitCode, res.Stdout, res.Stderr)
			}
			if closeErr != nil {
				_ = os.Remove(diskPath)
				cleanup()
				return fmt.Errorf("close provision machine: %w", closeErr)
			}
			if !fileExists(diskPath) {
				cleanup()
				return fmt.Errorf("create root disk: %s was not created", diskPath)
			}
		} else {
			// Existing root disk: grow or shrink offline, in a temporary
			// RAM-overlay machine with the disk attached as /dev/wdb (not the
			// root overlay yet).
			st, statErr := os.Stat(diskPath)
			if statErr != nil {
				cleanup()
				return fmt.Errorf("stat root disk: %w", statErr)
			}
			_, markerErr := os.Stat(markerPath)
			needGrow := markerErr == nil
			if wantBytes > st.Size() {
				// Grow: the host enlarges the image file first, then the
				// filesystem is grown to fill it. The marker file makes a
				// failed grow retry on the next boot.
				if err := os.Truncate(diskPath, wantBytes); err != nil {
					cleanup()
					return fmt.Errorf("grow root disk: %w", err)
				}
				_ = os.WriteFile(markerPath, []byte(fmt.Sprintf("%d", diskSizeGB)), 0o644)
				needGrow = true
			}
			if needGrow {
				if err := runDiskTool(cfg, diskPath, growRootDiskScript); err != nil {
					lastNotice = fmt.Sprintf("根盘扩容失败（下次启动自动重试）: %s", truncTail(err.Error(), 200))
				} else {
					_ = os.Remove(markerPath)
					lastNotice = fmt.Sprintf("根盘已扩容到 %d GB", diskSizeGB)
				}
			}
			if wantBytes < st.Size() {
				// Shrink: the filesystem is shrunk while the device is still
				// large, then the host truncates the image file. If the data
				// does not fit, resize2fs fails and the disk is left as it was.
				if err := runDiskTool(cfg, diskPath, shrinkRootDiskScript(diskSizeGB)); err != nil {
					lastNotice = fmt.Sprintf("根盘缩小失败（数据可能超出 %d GB）: %s", diskSizeGB, truncTail(err.Error(), 200))
				} else if err := os.Truncate(diskPath, wantBytes); err != nil {
					lastNotice = fmt.Sprintf("根盘缩小失败（截断镜像文件）: %v", err)
				} else {
					_ = os.Remove(markerPath)
					lastNotice = fmt.Sprintf("根盘已缩小到 %d GB", diskSizeGB)
				}
			}
		}

		// Attach rootfs.img as a native guest block device (/dev/wdb). The
		// kernel's block driver reads/writes the host file through ReadAt/
		// WriteAt directly, skipping the p9/hostfs file protocol.
		blockDiskPath := diskPath
		df, openErr := os.OpenFile(blockDiskPath, os.O_RDWR, 0)
		if openErr != nil {
			cleanup()
			return fmt.Errorf("open root disk block device: %w", openErr)
		}
		st, statErr := df.Stat()
		if statErr != nil {
			df.Close()
			cleanup()
			return fmt.Errorf("stat root disk block device: %w", statErr)
		}
		rootDiskFile = df
		cfg.RootDiskBlock = &linux.DiskFile{File: df, Size: st.Size()}
		useDiskRoot = true
	}

	m, err := linux.New(cfg)
	if err != nil {
		cleanup()
		return fmt.Errorf("boot linux: %w", err)
	}

	if tuningNote != "" {
		if lastNotice != "" {
			lastNotice = tuningNote + " · " + lastNotice
		} else {
			lastNotice = tuningNote
		}
	}

	vm = m
	dataMount = mount
	imageFile = imgFile
	diskRootMode = useDiskRoot
	return nil
}

// Exec runs command with the guest's `sh -c` and returns stdout and stderr
// combined. A non-zero exit code is reported in the returned text, not as an
// error; err is only for a failure to run the command at all.
func Exec(command string) (string, error) {
	mu.Lock()
	defer mu.Unlock()
	if vm == nil {
		return "", fmt.Errorf("linux machine is not running")
	}
	ctx, cancel := context.WithTimeout(context.Background(), execTimeout+5*time.Second)
	defer cancel()
	res, err := vm.Exec(ctx, "sh", "-c", command)
	if err != nil {
		return "", err
	}
	out := res.Stdout
	if res.Stderr != "" {
		if out != "" && !strings.HasSuffix(out, "\n") {
			out += "\n"
		}
		out += res.Stderr
	}
	if res.ExitCode != 0 {
		if out != "" && !strings.HasSuffix(out, "\n") {
			out += "\n"
		}
		out += fmt.Sprintf("[exit %d]", res.ExitCode)
	}
	return out, nil
}

// SyncDisk flushes the root disk file to the host's storage on the host side.
// The guest's block writes already reach this file when each request returns,
// so flushing the file's page cache here takes the place of the periodic
// guest `sync` without starting a process inside the guest.
func SyncDisk() error {
	mu.Lock()
	f := rootDiskFile
	mu.Unlock()
	if f == nil {
		return fmt.Errorf("root disk is not attached")
	}
	return f.Sync()
}

// DiskPersistent reports whether the running machine's root filesystem is the
// persistent ext4 root disk.
func DiskPersistent() bool {
	mu.Lock()
	defer mu.Unlock()
	return diskRootMode && vm != nil
}

// EnsureSSH installs openssh-server inside the guest if needed (with apk or
// apt-get), sets root's password to "golinux", enables password login for
// root, starts sshd, and publishes guest 127.0.0.1:22 on the host at listenAddr
// (default "0.0.0.0:2222"). It is idempotent and safe to call after every
// boot/restore. It returns a human-readable connection summary.
func EnsureSSH(listenAddr string) (string, error) {
	mu.Lock()
	defer mu.Unlock()
	if vm == nil {
		return "", fmt.Errorf("linux machine is not running")
	}
	if listenAddr == "" {
		listenAddr = "0.0.0.0:2222"
	}
	ctx, cancel := context.WithTimeout(context.Background(), execTimeout+5*time.Second)
	defer cancel()
	res, err := vm.Exec(ctx, "sh", "-c", sshSetupScript)
	if err != nil {
		return "", fmt.Errorf("ssh setup: %w", err)
	}
	if res.ExitCode != 0 {
		msg := strings.TrimSpace(res.Stderr + "\n" + res.Stdout)
		if msg == "" {
			msg = fmt.Sprintf("exit code %d", res.ExitCode)
		}
		return "", fmt.Errorf("ssh setup failed: %s", msg)
	}
	if sshPort == nil {
		p, err := vm.Publish("tcp", listenAddr, "127.0.0.1:22")
		if err != nil {
			return "", fmt.Errorf("publish ssh port: %w", err)
		}
		sshPort = p
	}
	return fmt.Sprintf("listening %s -> guest 22 | user %s password %s", sshPort.Addr().String(), sshUser, sshPassword), nil
}

// IsRunning reports whether a machine is currently running.
func IsRunning() bool {
	mu.Lock()
	defer mu.Unlock()
	return vm != nil
}

// Close stops the machine and releases the mounted directories and image file.
// The ext4 root disk file and /data stay on the host.
func Close() error {
	mu.Lock()
	defer mu.Unlock()
	closeTerminalServer()
	var firstErr error
	if sshPort != nil {
		if err := sshPort.Close(); err != nil && firstErr == nil {
			firstErr = err
		}
		sshPort = nil
	}
	if vm != nil {
		if err := vm.Close(); err != nil {
			firstErr = err
		}
		vm = nil
	}
	if imageFile != nil {
		if err := imageFile.Close(); err != nil && firstErr == nil {
			firstErr = err
		}
		imageFile = nil
	}
	if rootDiskFile != nil {
		if err := rootDiskFile.Sync(); err != nil && firstErr == nil {
			firstErr = err
		}
		if err := rootDiskFile.Close(); err != nil && firstErr == nil {
			firstErr = err
		}
		rootDiskFile = nil
	}
	if dataMount != nil {
		if err := dataMount.Close(); err != nil && firstErr == nil {
			firstErr = err
		}
		dataMount = nil
	}
	diskRootMode = false
	return firstErr
}
