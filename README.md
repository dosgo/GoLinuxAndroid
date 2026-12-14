# GoLinuxAndroid

在 Android App 进程里跑一个真实 Linux 内核（[goccy/go-linux](https://github.com/goccy/go-linux)），
用 `gomobile bind` 打成 AAR，Kotlin 通过 `com.dosgo.golinux.mobile.Mobile` 调用。

只做 Android / arm64。

## 当前架构（ext4 整盘 overlay）

- **rootfs 写入直接落手机磁盘**：Alpine 只读镜像（`alpine.img`）作 overlay lower；upper/work 不再是 guest 内存 tmpfs，而是 `/data/rootfs.img`（2GB 稀疏 ext4 镜像，实际用多少占多少），在 guest 里通过 `/dev/loop0` 挂载。
  - 硬链接、root 属主、权限位、apk 数据库都是 guest ext4 原生语义，不受 Android 禁止 App 目录建硬链接、9p 报 uid 1000 的影响。
  - 根分区 `df -h /` 显示 1.9G，这是磁盘容量，不再吃 guest 内存。
  - ext4 以 `rw,commit=1` 挂载，前台服务在磁盘根模式下每 3 秒在 guest 里执行一次 `sync`；强杀 App 最多丢最近约 1–3 秒的写入（未加 `sync` 时曾出现刚装完立刻强杀导致部分文件为 0 字节，已修复）。
- **不再使用快照**：rootfs 本身已持久化到 `rootfs.img`；`vm.snap` 不参与启动/保存（`SaveSnapshot` 在磁盘根模式下是 no-op）。重启后进程和 `/tmp` 不保留，`/etc`、`/var`、`/usr` 等磁盘内容保留。
- **前台服务保活**：VM、sshd 在 `LinuxService` 前台服务里运行；切微信、按 Home、Activity 销毁都不会停 VM，SSH 不会断。
- **Podroid 风格界面（Compose Material 3）**：首次引导 → 首页（启动/停止、状态、根盘/内存/CPU 卡片、SSH 信息一键复制、日志）→ 设置；手动点「启动虚拟机」，启动后**自动**安装/拉起 `sshd` 并发布到手机 `0.0.0.0:2222`；前台服务保活，切后台 SSH 不断。主题跟随系统。
- **可配置内存与磁盘**：内存 1 / 2 / 3 GB（设置页，重启生效）；根盘 2 / 4 / 8 / 16 GB（首次引导或设置页选择；已创建的盘只能扩容，不能缩小）。扩容时宿主 `truncate` 镜像，再用临时内存 VM 离线 `e2fsck -f + resize2fs`（首次需联网装 `e2fsprogs-extra`）；失败写 `rootfs.img.needresize` 标记，下次启动自动重试。
- **首次建盘**：`rootfs.img` 不存在时，先临时启动一次内存 overlay 的 Alpine，联网 `apk add e2fsprogs`，`truncate -s 2G` + `mkfs.ext4` 生成镜像；随后用 ext4 整盘 overlay 启动。
- **CPU JIT 已开启**：facade 设置 `Config.CPU.JIT = true`，fork 把 `internal/jit` 的平台约束扩展到 `android/arm64`；真机验证 Android 允许其匿名可执行内存映射，无崩溃，sha256 约提速 4.8 倍（若某设备不允许，`jit.Available()` 会失败并自动退回解释执行）。
- `/data` 仍单独挂载到 App 私有目录 `filesDir/golinux/data`（`rootfs.img` 也在这个目录里）。

## 已验证（2026-12-14，真机 2602BRT18C / Android 17 / arm64-v8a）

- 真机首次建盘 + 启动：`运行中 · 启动 19349ms · ext4 磁盘根(持久化)`；`df -h /` → `overlay 1.9G`、`free -m` used 13MB。
- `mount` 确认 `/` 是 overlay，`upperdir=/run/go-linux/root.changes/upper`（loop0 上的 ext4）；`/root`、`/var/empty` 属主 `0:0` 权限 700，`/usr/bin` 属主 root 755。
- 硬链接原生可用：`ln /usr/bin/hlt /usr/bin/hll` 成功，同 inode、link count 2。
- `apk add --no-cache go`：**80.9s、rc=0、无错误**，`OK: 360 MiB in 35 packages`；`go version` → `go1.24.13 linux/arm64`，`gcc` → `14.2.0`；`/usr/bin/gcc` 与 `/usr/bin/aarch64-alpine-linux-musl-gcc` 同 inode（link count 3），`/usr/bin/ar` 与目标同 inode（link count 2）。
- `apk add --no-cache tree` 成功；`tree` 在 `/usr/bin/tree`，mode 755，属主 root。
- 强杀 App 重开（无快照）：`go version`、`gcc --version`、`tree` 仍在，硬链接仍是同 inode；`free -m` used 12MB；`rootfs.img` 宿主实际占用 432MB（名义 2.0G 稀疏）。
- SSH：`adb forward tcp:2222 tcp:2222` 后 `root/golinux` 登录正常；`/etc/alpine-release` → `3.22.8`；前台服务下按 Home 回桌面 SSH 不掉。
- 16KB 页对齐：`gomobile bind` 带 `-ldflags "-extldflags=-Wl,-z,max-page-size=16384"`，`llvm-readelf -l` 确认 LOAD 段 align `0x4000`，Android 17 不再弹兼容性警告。

## 目录

```
GoLinuxAndroid/
├─ go/                              Go module：gomobile facade
│  ├─ go.mod                        replace go-linux => ./third_party/go-linux
│  ├─ mobile/mobile.go              Start / Exec / SaveSnapshot / EnsureSSH / DiskPersistent / Close
│  ├─ mobile/mobile_test.go         宿主机单测（base 系统与快照路径）
│  └─ third_party/go-linux/         本地 fork（下列补丁）
├─ app/
│  ├─ libs/golinux.aar              gomobile 产物（16KB 对齐）
│  ├─ src/main/AndroidManifest.xml  前台服务 specialUse
│  ├─ src/main/assets/alpine.img    Alpine 3.22.8 OCI 镜像（8.3MB）
│  └─ src/main/java/com/dosgo/golinux/
│     ├─ MainActivity.kt            界面，轮询 LinuxState
│     ├─ LinuxService.kt            前台服务：VM/sshd 生命周期
│     └─ LinuxState.kt              进程内共享状态
├─ scripts/build-aar.sh             重打 AAR
├─ bench.sh                         GoLinux / Podroid 同口径基准脚本
└─ gradle/ + gradlew                Gradle 9.3.1 / AGP 8.13.0 / Kotlin 2.4.21
```

### third_party/go-linux 本地补丁

1. `container.go` / `linux.go` / `mount.go`：
   - 新增 `Config.BaseMounts`（在进入 OCI 镜像根之前挂到 base 系统）与 `Config.RootDiskImage`（overlay upper/work 用 `/run/go-linux/hostdisk/<img>` 的 ext4 loop，而不是 tmpfs）。
   - `enterRoot`：有 root disk 时 `mknod /dev/loop0` → `losetup /dev/loop0 rootfs.img` → `mount -t ext4` 到 `/run/go-linux/root.changes`，再 `mount -t overlay`。
   - 9p 文件服务改为每台机器共享一个 server（base mount 与 `/data` mount 共用 vsock 端口）。
2. `internal/hostfs/dir.go`（9p HostDir 路径，当前方案未使用，保留作兼容/备用）：
   - 宿主拒绝硬链接时退化为复制文件；
   - `Create` 后补 `chmod`，修正 Android umask 077 把 755 压成 700。
3. `internal/jit/{exec_arm64.go,exec_arm64.s,map_unix_arm64.go,race_off.go,race_on.go,exec_other.go}`：
   - 平台约束从 `darwin || linux` 扩展为 `darwin || linux || android`，使 Android/arm64 也能编译原生 JIT；
   - 真机验证可用（sha256 4.8x），不支持的设备会自动退回解释器。

## 构建

环境（本机已具备）：JDK 25、Android SDK（platform 37、build-tools 36）、
NDK r27c（`D:/toolchain/ndk/android-ndk-r27c`）、Go 1.27.4、gomobile。

```bash
# 1) 改了 go/mobile 或 third_party/go-linux 后：重打 AAR
bash scripts/build-aar.sh

# 2) 编 APK
./gradlew clean assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk

# 3) 安装
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

> 增量打包有时会生成带空洞的 150MB+ APK，交付前用 `clean assembleDebug` 得到约 82MB 的包。

## SSH 远程

- 手机端监听：`0.0.0.0:2222` → guest `127.0.0.1:22`
- 用户：`root`，密码：`golinux`
- USB（手机当前用蜂窝网、没连 WiFi 时）：

```bash
adb forward tcp:2222 tcp:2222
ssh -p 2222 root@127.0.0.1
```

- WiFi：`ssh -p 2222 root@<手机WiFi IP>`（端口已监听 0.0.0.0）。
- 出现 `Connection refused` 先看 `adb forward --list`；拔插 USB、`adb kill-server` 后要重跑 `adb forward tcp:2222 tcp:2222`。
- 安全提醒：`root/golinux` 与 `net.AllowAll()` 仅演示用，长期使用请改密钥登录 + 网络白名单。

## 持久化语义

| 位置 | 存储 | 重启后 |
|---|---|---|
| `/` 下 `/usr` `/lib` `/bin` `/sbin` `/etc` `/var` `/root` 等 | `rootfs.img` ext4（`/data/rootfs.img`） | 保留 |
| `/tmp` | guest 内存 | 丢失 |
| `/data` | 手机 `filesDir/golinux/data` | 保留 |
| 运行中的进程 / 内存 | guest 内存 | 重启不保留（无快照） |

- `rootfs.img` 名义大小由磁盘设置决定（默认 2GB，可选 2/4/8/16GB），稀疏文件；手机实际占用随安装内容增长（装完 go+gcc+tree 后约 432MB，扩容到 4GB 后仍约 674MB 实际占用）。
- 备份/迁移 rootfs 只需拷贝 `filesDir/golinux/data/rootfs.img`（可 `adb exec-out run-as com.dosgo.golinux cat files/golinux/data/rootfs.img > rootfs.img`）；删掉它下次启动会重新建空盘（只剩只读 Alpine 基础系统）。
- 旧版遗留的 `files/golinux/persist/`、`golinux/vm.snap` 在 ext4 根盘模式下都不再使用，可删除。

## Go facade API

```go
func Start(dataDir, imagePath, snapshotPath string, allowNetwork bool) error
func StartWithMemory(dataDir, imagePath, snapshotPath string, allowNetwork bool, memoryMB int64) error
func StartWithOptions(dataDir, imagePath, snapshotPath string, allowNetwork bool, memoryMB, diskGB int64) error
func TakeNotice() string                // 最近一次 Start 的磁盘扩容结果/失败原因
func Exec(command string) (string, error)
func SaveSnapshot(path string) error   // 磁盘根模式下 no-op
func DiskPersistent() bool
func EnsureSSH(listenAddr string) (string, error)
func IsRunning() bool
func Close() error
```

- `Start` / `StartWithMemory` / `StartWithOptions`：有 OCI 镜像时自动检查/创建 `dataDir/rootfs.img`，用 ext4 根盘 overlay 启动；忽略 `snapshotPath`。无镜像时仍走 base busybox + `/data`。`memoryMB` 默认 1024，范围 512–3072；`diskGB` 默认 2，范围 2–16，已有盘只增不减。
- `DiskPersistent`：当前是否 ext4 持久根盘，Kotlin 前台服务据此显示“不再需要快照”并跳过自动快照。
- `EnsureSSH`：幂等，检查/安装 `openssh-server`、补 `sshd` 用户与 `/var/empty`、写 sshd 配置、设置 root 密码、启动 `sshd`、发布端口。

## 性能实测（真机 2602BRT18C，ext4 根盘）

| 项目 | 结果 |
|---|---:|
| 顺序写 128MB `/root`（`dd conv=fsync + sync`） | 0.52s，约 257MB/s |
| 顺序读 128MB `/root`（page cache） | 0.03s，约 12GB/s |
| 顺序写/读 128MB `/data`（9p hostfs） | 325MB/s / 534MB/s |
| 300 个小文件创建 `/root`（ext4，含 sync） | 0.10s，约 2892 files/s |
| 300 个小文件创建 `/data`（9p hostfs） | 0.26s，约 1134 files/s |
| CPU sha256 16MB（guest 解释执行，NoJIT） | 3.24s，约 4.93MB/s |
| CPU sha256 16MB（guest JIT 开启） | **0.68s，约 23.6MB/s（4.8x）** |
| CPU sha256 16MB（手机原生 Android shell） | 0.147s，约 109MB/s（含 adb 开销） |
| `apk add --no-cache go`（含下载 113MB 包） | 80.9s |
| `apk fix --no-cache go`（重装 go 61MB 包） | 39.4s |
| `apk add --no-cache tree`（含索引下载） | 21.7s |
| `go build` hello world（NoJIT，首次） | 2 分钟未完成：runtime 包 compile 单进程 90s+ CPU |
| `go build` hello world（JIT，清空 GOCACHE 首次） | 约 5 分钟完成，产物运行正常 |
| `go build` hello world（JIT，缓存后重编） | 4.34s |

结论：**磁盘路径（ext4 loop → 9p → 手机闪存）性能足够，装包、小文件、顺序 IO 都不慢**；瓶颈是模拟 CPU。开启 JIT 后 CPU 约快 4.8 倍，但首次编译 Go 标准库仍需约 5 分钟，缓存后重编 4 秒左右。日常建议电脑上 `GOOS=linux GOARCH=arm64 go build` 交叉编译好二进制再放进 `/data` 或 rootfs 运行；小项目可在 guest 内用 JIT 直接 `go build`，大型项目编译仍不划算。

## 与 Podroid（QEMU TCG）同口径性能对比

仓库根目录 `bench.sh` 是同一套负载脚本（dd 32MB、sha256 32MB、seq+sort 20 万行，3 次重复），在两个 guest 里分别跑：

```bash
# GoLinux（本 App，JIT，单 vCPU）
adb forward tcp:2222 tcp:2222
ssh -p 2222 root@127.0.0.1    # 密码 golinux
sh bench.sh

# Podroid（QEMU TCG 后端；默认 SSH 端口 9922）
ssh -p 9922 root@<手机IP>      # 密码 podroid
sh bench.sh
```

GoLinux 当前基线（真机 2602BRT18C，JIT，2GB 内存）：

| 项目 | GoLinux（go-linux JIT） |
|---|---:|
| dd 写 32MB | 40 ms |
| dd 读 32MB | 10 ms |
| sha256 32MB | 0.9–1.3 s（约 25–36 MB/s） |
| seq + sort 20 万行 | 约 10.4 s |
| sort 20 万行 | 约 4.5–6.9 s |

Podroid 那边请用同一脚本跑一遍，把输出贴回来即可对比；注意两边都记录 `cpus`、`free -m`、磁盘与后端（Podroid 设置里显示的 QEMU TCG/AVF）。

## 已知限制

- 首次启动需要网络：临时 VM 要 `apk add e2fsprogs` 才能 `mkfs.ext4`；没网首次建盘会失败（之后 `rootfs.img` 已存在就不再需要）。
- 磁盘根模式不支持快照恢复（`vm.Snapshot` 与 loop/外挂 base 盘冲突，fork 里直接拒绝带 `RootDiskImage` 的 Restore）；需要保存运行中进程/内存时不能用这种模式。
- loop 镜像套在 9p 文件上（ext4 → loop → 9p → 手机文件），多一层开销；实测 `apk add go` 80.9s、`tree` 21.7s（含网络），装包和运行都正常。
- `rootfs.img` 是手机 App 私有数据，卸载 App 会一起删除。
- 只编 `arm64-v8a`；APK 约 99MB（Compose + `libgojni.so`）。
- `Config.CPU.JIT = true` 已在真机验证可用（sha256 约 4.8x）；若改回 `false` 则纯解释执行（sha256 慢约 22 倍）。JIT 下首次 `go build` 标准库仍约 5 分钟、缓存后 4.34s。
- ext4 `commit=1` + 前台服务每 3 秒 `sync`，强杀仍可能丢最近约 1–3 秒的写入；重要数据写完可手动 `sync` 或等 3 秒再退出。
- go-linux 上游 v0.1.1 没有可写块设备/virtio-blk/virtiofs；本项目通过 fork 的 loop+ext4 方案实现磁盘根盘。
