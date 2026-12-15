# GoLinuxAndroid

在 Android 上运行的 Alpine Linux 虚拟机，基于 [goccy/go-linux](https://github.com/goccy/go-linux)，无需 root。只做 Android / arm64。

## 功能

- Alpine Linux 3.22.8，真实内核，ext4 持久磁盘（2 / 4 / 8 / 16 GB，只能扩容）
- 内存可选 1 / 2 / 3 GB
- 双后端可切换：**GoLinux**（go-linux + BasicBlockJIT，单 vCPU，启动约 0.2 秒）或 **QEMU TCG**（1 / 2 / 4 vCPU，兼容性好）
- 启动后自动开启 SSH（`root` / `golinux`，端口 2222），两个后端共用同一个 `rootfs.img`
- 前台服务保活，切后台 SSH 不断
- 首次引导、首页状态、设置页；主题跟随系统

## 使用

1. 安装并打开 App，完成首次引导
2. 点击「启动虚拟机」
3. 用 SSH 连接手机 2222 端口，用户 `root`，密码 `golinux`

## 数据

- 系统盘、已装软件：保存在 `rootfs.img`，重启保留
- `/data`：共享目录，重启保留
- `/tmp` 和运行中的进程：重启不保留
- 卸载 App 会删除全部数据

## 构建

```bash
bash scripts/build-aar.sh
./gradlew clean assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## go-linux 改动

基于上游 [goccy/go-linux](https://github.com/goccy/go-linux) 最新 `main`（`3d98a3e`，启用 `BasicBlockJIT`），补丁在正式 fork [dosgo/go-linux](https://github.com/dosgo/go-linux)（`main` `5d9041b`，tag `v0.1.2-dosgo.1`），本仓库 `go/go.mod` 通过 `replace` 引用：

- `linux.go`：新增 `Config.BaseMounts`、`Config.RootDiskImage`
- `container.go`：`enterRoot` 支持用 `/data/rootfs.img` 的 ext4 loop（`commit=5`）作 overlay upper/work
- `mount.go`：每台机器共享一个 9p 服务（base mount 与 `/data` 共用 vsock 端口）
- `internal/hostfs/dir.go`：宿主拒绝硬链接时退化为复制文件；创建后补 `chmod`（Android umask）
- `internal/jit`、`internal/translate`、`internal/hostfs`、`internal/hostprog/guest`：构建约束增加 `android/arm64`

## 性能对比

同一台手机（2602BRT18C），用仓库根目录的 `bench.sh` 在各自 guest 内运行。
GoLinux：1 vCPU / 2GB / BasicBlockJIT；GoLinux QEMU TCG：4 vCPU / 2GB / `cache=writeback`；Podroid：4 vCPU / 4GB。

| 项目 | GoLinux BasicBlockJIT | GoLinux QEMU TCG | Podroid QEMU TCG | Podroid AVF (KVM) |
|---|---:|---:|---:|---:|
| dd 写 32MB | **40 ms** | 190 ms | 150 ms | 50 ms |
| dd 读 32MB | **20 ms** | 90 ms | 60 ms | 10 ms |
| sha256 32MB | **370–380 ms** | 750 ms | 730–800 ms | 310–350 ms |
| seq + sort 20 万行 | **1270 ms** | 4380 ms | 5150 ms | 500 ms |
| sort 20 万行 | **870–970 ms** | 3090–3180 ms | 3000–3780 ms | 370–380 ms |

## 说明

- 首次启动和磁盘扩容需要联网
- GoLinux 后端单 vCPU，不支持多核；需要多核时切 QEMU TCG 后端（1 / 2 / 4 vCPU）
- `root/golinux` 仅演示用，长期使用请改密码或密钥登录
