# GoLinuxAndroid

在 Android App 进程里跑一个真实 Linux 内核（[goccy/go-linux](https://github.com/goccy/go-linux)），
用 `gomobile bind` 打成 AAR，Kotlin 通过 `com.dosgo.golinux.mobile.Mobile` 调用。

只做 Android / arm64。

## 当前架构（ext4 整盘 overlay）

- **rootfs 直接落手机磁盘**：Alpine 只读镜像（`alpine.img`）作 overlay lower；upper/work 是 `/data/rootfs.img`（2/4/8/16GB 稀疏 ext4 镜像），在 guest 里通过 `/dev/loop0` 挂载。
  - 硬链接、root 属主、权限位、apk 数据库都是 guest ext4 原生语义。
  - ext4 以 `rw,commit=1` 挂载，前台服务每 3 秒在 guest 里执行一次 `sync`；强杀 App 最多丢最近约 1–3 秒的写入。
- **进程不保留**：重启后进程和 `/tmp` 不保留，`/etc`、`/var`、`/usr`、`/root` 等磁盘内容保留。
- **前台服务保活**：VM、sshd 在 `LinuxService` 前台服务里运行；切微信、按 Home、Activity 销毁都不会停 VM，SSH 不会断。
- **Podroid 风格界面（Compose Material 3）**：首次引导 → 首页（启动/停止、状态、根盘/内存/CPU 卡片、SSH 信息一键复制、日志）→ 设置；手动点「启动虚拟机」，启动后**自动**安装/拉起 `sshd` 并发布到手机 `0.0.0.0:2222`。主题跟随系统。
- **可配置内存与磁盘**：内存 1 / 2 / 3 GB（设置页，重启生效）；根盘 2 / 4 / 8 / 16 GB（首次引导或设置页选择；已创建的盘只能扩容，不能缩小）。扩容时宿主 `truncate` 镜像，再用临时内存 VM 离线 `e2fsck -f + resize2fs`（首次需联网装 `e2fsprogs-extra`）；失败写 `rootfs.img.needresize` 标记，下次启动自动重试。
- **首次建盘**：`rootfs.img` 不存在时，先临时启动一次内存 overlay 的 Alpine，联网 `apk add e2fsprogs`，按所选大小 `truncate` + `mkfs.ext4` 生成镜像；随后用 ext4 整盘 overlay 启动。
- **CPU JIT 已开启**：facade 设置 `Config.CPU.JIT = true`，fork 把 `internal/jit` 的平台约束扩展到 `android/arm64`；不支持的设备自动退回解释执行。
- `/data` 仍单独挂载到 App 私有目录 `filesDir/golinux/data`（`rootfs.img` 也在这个目录里）。

## 目录

```
GoLinuxAndroid/
├─ go/                              Go module：gomobile facade
│  ├─ go.mod                        replace go-linux => ./third_party/go-linux
│  ├─ mobile/mobile.go              Start / StartWithOptions / Exec / EnsureSSH / TakeNotice / Close
│  ├─ mobile/mobile_test.go         宿主机单测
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
2. `internal/hostfs/dir.go`（9p HostDir，用于 `/data` 挂载）：
   - 宿主拒绝硬链接时退化为复制文件；
   - `Create` 后补 `chmod`，修正 Android umask 077 把 755 压成 700。
3. `internal/jit/{exec_arm64.go,exec_arm64.s,map_unix_arm64.go,race_off.go,race_on.go,exec_other.go}`：
   - 平台约束从 `darwin || linux` 扩展为 `darwin || linux || android`，使 Android/arm64 也能编译原生 JIT；
   - 不支持的设备会自动退回解释器。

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

> 建议用 `clean assembleDebug`，产物约 99MB。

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
| 运行中的进程 / 内存 | guest 内存 | 重启不保留 |

- `rootfs.img` 名义大小由磁盘设置决定（默认 2GB，可选 2/4/8/16GB），稀疏文件，按实际写入占用。
- 备份/迁移 rootfs 只需拷贝 `filesDir/golinux/data/rootfs.img`；删掉它下次启动会重新建空盘。

## Go facade API

```go
func Start(dataDir, imagePath string, allowNetwork bool) error
func StartWithOptions(dataDir, imagePath string, allowNetwork bool, memoryMB, diskGB int64) error
func TakeNotice() string                // 最近一次 Start 的磁盘扩容结果/失败原因
func Exec(command string) (string, error)
func DiskPersistent() bool
func EnsureSSH(listenAddr string) (string, error)
func IsRunning() bool
func Close() error
```

- `Start` / `StartWithOptions`：有 OCI 镜像时自动检查/创建 `dataDir/rootfs.img`，用 ext4 根盘 overlay 启动。无镜像时仍走 base busybox + `/data`。`memoryMB` 默认 1024，范围 512–3072；`diskGB` 默认 2，范围 2–16，已有盘只增不减。
- `DiskPersistent`：当前是否 ext4 持久根盘。
- `EnsureSSH`：幂等，检查/安装 `openssh-server`、补 `sshd` 用户与 `/var/empty`、写 sshd 配置、设置 root 密码、启动 `sshd`、发布端口。

## 性能实测（真机 2602BRT18C，ext4 根盘，JIT，2GB 内存）

| 项目 | 结果 |
|---|---:|
| 顺序写 128MB `/root`（`dd conv=fsync + sync`） | 0.52s，约 257MB/s |
| 顺序读 128MB `/root`（page cache） | 0.03s，约 12GB/s |
| 顺序写/读 128MB `/data`（9p hostfs） | 325MB/s / 534MB/s |
| 300 个小文件创建 `/root`（ext4，含 sync） | 0.10s，约 2892 files/s |
| 300 个小文件创建 `/data`（9p hostfs） | 0.26s，约 1134 files/s |
| CPU sha256 16MB | 0.68s，约 23.6MB/s |
| `apk add --no-cache go`（含下载 113MB 包） | 80.9s |
| `apk add --no-cache tree`（含索引下载） | 21.7s |
| `go build` hello world（清空 GOCACHE 首次） | 约 5 分钟完成 |
| `go build` hello world（缓存后重编） | 4.34s |

结论：磁盘路径性能足够，装包、小文件、顺序 IO 都不慢；瓶颈是模拟 CPU。大项目建议电脑上 `GOOS=linux GOARCH=arm64 go build` 交叉编译后放进 `/data` 或 rootfs 运行，小工具可以直接在 guest 内用 JIT 编译。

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

- 首次启动或扩容需要网络：临时 VM 要联网装 `e2fsprogs` / `e2fsprogs-extra`；没网时会失败，下次启动自动重试扩容。
- loop 镜像套在 9p 文件上（ext4 → loop → 9p → 手机文件），多一层开销。
- `rootfs.img` 是手机 App 私有数据，卸载 App 会一起删除。
- 只编 `arm64-v8a`；APK 约 99MB（Compose + `libgojni.so`）。
- 单 vCPU（go-linux 不支持 SMP）；guest 内核缺 netfilter 与大部分 cgroup 控制器，Docker/Podman 原生容器网络不可用。
- ext4 `commit=1` + 前台服务每 3 秒 `sync`，强杀仍可能丢最近约 1–3 秒的写入；重要数据写完可手动 `sync`。
