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
	maxGuestMemoryMB     = 3072
	execTimeout          = 240 * time.Second
	maxOutputBytes       = 4 << 20

	// sshUser / sshPassword are the demo credentials created by EnsureSSH.
	sshUser     = "root"
	sshPassword = "golinux"

	defaultRootDiskGB = 2
	minRootDiskGB     = 2
	maxRootDiskGB     = 16

	rootDiskName    = "rootfs.img"
	rootDiskLabel   = "golinux"
	rootHostBaseDir = "/run/go-linux/hostdisk"

	// growResizeMarker is written next to rootfs.img when the disk was enlarged
	// on the host but the guest's ext4 file system has not been resized yet
	// (for example because the resize needed network access and failed).
	growResizeMarker = "rootfs.img.needresize"

	sshSetupScript = `set -e
if ! command -v apk >/dev/null 2>&1; then
  echo "apk not found: SSH requires the bundled alpine.img" >&2
  exit 1
fi
if [ ! -x /usr/sbin/sshd ]; then
  apk add --no-cache openssh-server >/dev/null 2>&1 || apk add --no-cache openssh-server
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
EOF
echo 'root:golinux' | chpasswd >/dev/null 2>&1 || true
if ! pgrep -x sshd >/dev/null 2>&1; then
  /usr/sbin/sshd
fi
sleep 1
pgrep -x sshd >/dev/null 2>&1 || /usr/sbin/sshd
`

	// provisionRootDisk runs on the first boot, while the overlay is still in
	// RAM, to create the ext4 image file that later boots use as the writable
	// root overlay.
	provisionRootDisk = `set -e
if ! command -v apk >/dev/null 2>&1; then
  echo "apk not found: an Alpine image with network is required to create the root disk" >&2
  exit 1
fi
apk add --no-cache e2fsprogs >/dev/null 2>&1 || apk add --no-cache e2fsprogs
rm -f /data/` + rootDiskName + `
truncate -s ` + "{{SIZE}}" + ` /data/` + rootDiskName + `
mkfs.ext4 -F -q -L ` + rootDiskLabel + ` /data/` + rootDiskName + `
sync
`

	// growRootDiskScript runs in a temporary RAM-overlay machine before the
	// real boot, while rootfs.img is not mounted, to grow its ext4 file system
	// offline after the host truncated the image to a larger size. The guest's
	// resize2fs cannot resize the mounted loop device online (Resource busy),
	// so the resize is done here with e2fsprogs-extra from the network.
	growRootDiskScript = `set -e
if ! command -v resize2fs >/dev/null 2>&1; then
  apk add --no-cache e2fsprogs e2fsprogs-extra >/dev/null 2>&1 || apk add --no-cache e2fsprogs e2fsprogs-extra
fi
[ -b /dev/loop0 ] || mknod /dev/loop0 b 7 0
losetup -d /dev/loop0 2>/dev/null || true
losetup /dev/loop0 /data/` + rootDiskName + `
e2fsck -f -y /dev/loop0 >/dev/null 2>&1 || true
resize2fs /dev/loop0
losetup -d /dev/loop0
sync
`
)

var (
	mu           sync.Mutex
	vm           *linux.Machine
	dataMount    *linux.HostDir
	baseMounts   []*linux.HostDir
	imageFile    *os.File
	sshPort      *linux.PublishedPort
	diskRootMode bool
	lastNotice   string
)

const rootDiskPlaceholder = "{{SIZE}}"

func provisionRootDiskScript(diskGB int64) string {
	return strings.ReplaceAll(provisionRootDisk, rootDiskPlaceholder, fmt.Sprintf("%dG", diskGB))
}

func fileExists(path string) bool {
	st, err := os.Stat(path)
	return err == nil && !st.IsDir()
}

// Start boots the Linux machine.
//
//	dataDir       host directory mounted at /data in the guest; already on flash
//	imagePath     optional path to an OCI image saved by `golinux save`
//	              (for example alpine.img). Empty boots the built-in base
//	              busybox system.
//	snapshotPath  optional snapshot written by SaveSnapshot. With an OCI image
//	              on the ext4 root disk (the normal case) snapshots are not
//	              used: the disk itself is persistent.
//	allowNetwork  when true, lets the guest reach any host/IP (net.AllowAll);
//	              when false the guest only has loopback.
//
// For an OCI image the writable root overlay is an ext4 image file
// (dataDir/rootfs.img, created on first start) attached to /dev/loop0 inside
// the guest. All rootfs writes go through the guest's ext4 driver to that
// file on the phone's flash, so hard links and root ownership work exactly as
// on a normal Linux disk instead of depending on Android's app-storage rules.
//
// It returns an error if a machine is already running.
func Start(dataDir, imagePath, snapshotPath string, allowNetwork bool) error {
	return startMachine(dataDir, imagePath, snapshotPath, allowNetwork, 0, 0)
}

// StartWithMemory is Start with an explicit guest RAM size in MiB. Values
// <= 0 use defaultGuestMemoryMB; smaller than minGuestMemoryMB or larger than
// maxGuestMemoryMB are clamped. The size takes effect at boot only and is
// independent of the persistent ext4 root disk (rootfs.img).
func StartWithMemory(dataDir, imagePath, snapshotPath string, allowNetwork bool, memoryMB int64) error {
	return startMachine(dataDir, imagePath, snapshotPath, allowNetwork, memoryMB, 0)
}

// StartWithOptions is Start with explicit guest RAM (MiB) and root disk size
// (GiB). diskGB <= 0 means the default (2 GiB). For an existing rootfs.img the
// disk can only grow: when diskGB asks for a larger size the host truncates
// the image and the guest's ext4 file system is resized online during boot
// (first time needs network for e2fsprogs). Smaller values never shrink the
// disk. Use TakeNotice after Start to read what happened to the disk.
func StartWithOptions(dataDir, imagePath, snapshotPath string, allowNetwork bool, memoryMB, diskGB int64) error {
	return startMachine(dataDir, imagePath, snapshotPath, allowNetwork, memoryMB, diskGB)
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

func startMachine(dataDir, imagePath, snapshotPath string, allowNetwork bool, memoryMB, diskGB int64) error {
	mu.Lock()
	defer mu.Unlock()
	if vm != nil {
		return fmt.Errorf("linux machine already running")
	}
	lastNotice = ""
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
		CPU: linux.CPUConfig{JIT: true},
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

	var openedBase []*linux.HostDir
	cleanup := func() {
		for _, d := range openedBase {
			d.Close()
		}
		if imgFile != nil {
			imgFile.Close()
		}
		mount.Close()
	}

	useDiskRoot := false
	markerPath := ""
	if cfg.Image != nil {
		diskPath := filepath.Join(dataDir, rootDiskName)
		markerPath = filepath.Join(dataDir, growResizeMarker)
		if !fileExists(diskPath) {
			// First start: boot once with the RAM overlay to install e2fsprogs
			// and format the ext4 image on /data (real host storage).
			pvm, bootErr := linux.New(cfg)
			if bootErr != nil {
				cleanup()
				return fmt.Errorf("provision boot: %w", bootErr)
			}
			ctx, cancel := context.WithTimeout(context.Background(), execTimeout+5*time.Second)
			res, execErr := pvm.Exec(ctx, "sh", "-c", provisionRootDiskScript(diskSizeGB))
			cancel()
			closeErr := pvm.Close()
			if execErr != nil {
				cleanup()
				return fmt.Errorf("create root disk: %w", execErr)
			}
			if res.ExitCode != 0 {
				cleanup()
				return fmt.Errorf("create root disk failed (exit %d): %s%s", res.ExitCode, res.Stdout, res.Stderr)
			}
			if closeErr != nil {
				cleanup()
				return fmt.Errorf("close provision machine: %w", closeErr)
			}
			if !fileExists(diskPath) {
				cleanup()
				return fmt.Errorf("create root disk: %s was not created", diskPath)
			}
		} else {
			// Existing root disk: growing is allowed, shrinking is not. The
			// host truncates rootfs.img, then a temporary RAM-overlay machine
			// grows the ext4 file system offline (rootfs.img is not mounted
			// yet). If that fails, the marker file makes the next boot retry.
			st, statErr := os.Stat(diskPath)
			if statErr != nil {
				cleanup()
				return fmt.Errorf("stat root disk: %w", statErr)
			}
			wantBytes := diskSizeGB << 30
			_, markerErr := os.Stat(markerPath)
			needResize := markerErr == nil
			if wantBytes > st.Size() {
				if err := os.Truncate(diskPath, wantBytes); err != nil {
					cleanup()
					return fmt.Errorf("grow root disk: %w", err)
				}
				_ = os.WriteFile(markerPath, []byte(fmt.Sprintf("%d", diskSizeGB)), 0o644)
				needResize = true
			}
			if needResize {
				rvm, bootErr := linux.New(cfg)
				if bootErr != nil {
					cleanup()
					return fmt.Errorf("resize boot: %w", bootErr)
				}
				ctx, cancel := context.WithTimeout(context.Background(), execTimeout+5*time.Second)
				res, execErr := rvm.Exec(ctx, "sh", "-c", growRootDiskScript)
				cancel()
				closeErr := rvm.Close()
				if execErr != nil || res.ExitCode != 0 {
					msg := ""
					if execErr != nil {
						msg = execErr.Error()
					} else {
						msg = strings.TrimSpace(res.Stderr + " " + res.Stdout)
					}
					if len(msg) > 200 {
						msg = msg[len(msg)-200:]
					}
					lastNotice = fmt.Sprintf("根盘扩容失败（下次启动自动重试）: %s", msg)
				} else if closeErr != nil {
					lastNotice = fmt.Sprintf("根盘扩容失败（下次启动自动重试）: %v", closeErr)
				} else {
					_ = os.Remove(markerPath)
					lastNotice = fmt.Sprintf("根盘已扩容到 %d GB", diskSizeGB)
				}
			}
		}

		// Base-system mount of dataDir, so enterRoot can attach rootfs.img to
		// /dev/loop0 before the image's overlay is mounted.
		baseHost, err := linux.OpenHostDir(dataDir)
		if err != nil {
			cleanup()
			return fmt.Errorf("open root disk host dir: %w", err)
		}
		openedBase = append(openedBase, baseHost)
		cfg.BaseMounts = []linux.Mount{{Path: rootHostBaseDir, FS: baseHost}}
		cfg.RootDiskImage = rootDiskName
		useDiskRoot = true
	}

	var m *linux.Machine
	if snapshotPath != "" && !useDiskRoot {
		if _, statErr := os.Stat(snapshotPath); statErr == nil {
			f, openErr := os.Open(snapshotPath)
			if openErr != nil {
				cleanup()
				return fmt.Errorf("open snapshot: %w", openErr)
			}
			snap, readErr := linux.ReadSnapshot(f)
			f.Close()
			if readErr != nil {
				cleanup()
				return fmt.Errorf("read snapshot: %w", readErr)
			}
			m, err = linux.Restore(snap, cfg)
			if err != nil {
				cleanup()
				return fmt.Errorf("restore snapshot: %w", err)
			}
		} else if !os.IsNotExist(statErr) {
			cleanup()
			return fmt.Errorf("stat snapshot: %w", statErr)
		}
	}
	if m == nil {
		m, err = linux.New(cfg)
		if err != nil {
			cleanup()
			return fmt.Errorf("boot linux: %w", err)
		}
	}

	vm = m
	dataMount = mount
	baseMounts = openedBase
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

// SaveSnapshot writes the running machine (all processes, in-memory root
// changes and /tmp) to path. With an ext4 root disk the rootfs is already
// persistent and snapshots cannot be restored, so it is a no-op.
func SaveSnapshot(path string) error {
	mu.Lock()
	defer mu.Unlock()
	if vm == nil {
		return fmt.Errorf("linux machine is not running")
	}
	if diskRootMode {
		return nil
	}
	if path == "" {
		return fmt.Errorf("snapshot path is empty")
	}
	ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
	defer cancel()
	snap, err := vm.Snapshot(ctx)
	if err != nil {
		return err
	}
	tmp := path + ".tmp"
	f, err := os.Create(tmp)
	if err != nil {
		return err
	}
	if _, err := snap.WriteTo(f); err != nil {
		f.Close()
		os.Remove(tmp)
		return err
	}
	if err := f.Close(); err != nil {
		os.Remove(tmp)
		return err
	}
	if err := os.Rename(tmp, path); err != nil {
		os.Remove(tmp)
		return err
	}
	return nil
}

// DiskPersistent reports whether the running machine's root filesystem is the
// persistent ext4 root disk (so snapshots are neither needed nor used).
func DiskPersistent() bool {
	mu.Lock()
	defer mu.Unlock()
	return diskRootMode && vm != nil
}

// EnsureSSH installs openssh-server inside an Alpine guest if needed, sets
// root's password to "golinux", enables password login for root, starts
// sshd, and publishes guest 127.0.0.1:22 on the host at listenAddr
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
	if dataMount != nil {
		if err := dataMount.Close(); err != nil && firstErr == nil {
			firstErr = err
		}
		dataMount = nil
	}
	for _, d := range baseMounts {
		if err := d.Close(); err != nil && firstErr == nil {
			firstErr = err
		}
	}
	baseMounts = nil
	diskRootMode = false
	return firstErr
}
